/**
 * Promise-based HTTP client with interceptors, retry logic,
 * request/response transformation, caching, and timeout support.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [LRUCache.set eviction | ~line 55-56]:
 *   When the cache is at capacity, the oldest key is deleted from `#cache` but
 *   is NOT removed from the insertion-order tracking in Map itself (Map already
 *   handles iteration order, but the `get` method re-inserts on access to
 *   promote recency). On eviction, the code deletes without re-checking
 *   expiry first — an expired-but-not-yet-evicted entry can prevent a live
 *   entry from being cached.
 *   INTER-CONNECTED → data_validator.js BUG #1: null numeric values coerce to
 *   0; a 0-valued timeout config bypasses the AbortController setup (timeout>0
 *   guard), so requests hang indefinitely AND stale cache entries accumulate.
 *
 * BUG #2 [HttpClient.request response-interceptor loop | ~line 204]:
 *   `fulfilled(response)` is awaited but the return value is discarded — the
 *   variable `response` is never updated. Response interceptors that transform
 *   the response object (e.g. unwrapping `.data`, normalising headers) silently
 *   have no effect; the raw response is always returned unchanged.
 */

// -----------------------------------------------------------------------
// Utilities
// -----------------------------------------------------------------------

class TimeoutError extends Error {
  constructor(ms) {
    super(`Request timed out after ${ms}ms`);
    this.name = 'TimeoutError';
    this.timeout = ms;
  }
}

class HttpError extends Error {
  constructor(status, statusText, url, body) {
    super(`HTTP ${status} ${statusText} for ${url}`);
    this.name = 'HttpError';
    this.status = status;
    this.statusText = statusText;
    this.url = url;
    this.body = body;
  }
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

// -----------------------------------------------------------------------
// LRU Cache
// -----------------------------------------------------------------------

class LRUCache {
  #capacity;
  #cache = new Map();

  constructor(capacity = 100) {
    this.#capacity = capacity;
  }

  get(key) {
    if (!this.#cache.has(key)) return undefined;
    const value = this.#cache.get(key);
    this.#cache.delete(key);
    this.#cache.set(key, value);
    return value;
  }

  set(key, value, ttlMs) {
    if (this.#cache.size >= this.#capacity) {
      const oldest = this.#cache.keys().next().value;
      this.#cache.delete(oldest); // BUG #1: deletes from #cache but expired-entry check in `has()` is bypassed here; a still-referenced expired entry can block caching new items
    }
    const entry = { value, expiresAt: ttlMs ? Date.now() + ttlMs : Infinity };
    this.#cache.set(key, entry);
    return this;
  }

  has(key) {
    const entry = this.#cache.get(key);
    if (!entry) return false;
    if (Date.now() > entry.expiresAt) {
      this.#cache.delete(key);
      return false;
    }
    return true;
  }

  invalidate(predicate) {
    for (const key of [...this.#cache.keys()]) {
      if (predicate(key)) this.#cache.delete(key);
    }
  }

  clear() { this.#cache.clear(); }
  get size() { return this.#cache.size; }
}

// -----------------------------------------------------------------------
// Interceptor manager
// -----------------------------------------------------------------------

class InterceptorManager {
  #handlers = [];

  use(fulfilled, rejected) {
    this.#handlers.push({ fulfilled, rejected });
    return this.#handlers.length - 1;
  }

  eject(id) {
    this.#handlers[id] = null;
  }

  [Symbol.iterator]() {
    return this.#handlers.filter(Boolean)[Symbol.iterator]();
  }
}

// -----------------------------------------------------------------------
// Request config
// -----------------------------------------------------------------------

function mergeConfig(defaults, config) {
  const merged = { ...defaults, ...config };
  merged.headers = { ...(defaults.headers || {}), ...(config.headers || {}) };
  merged.params = { ...(defaults.params || {}), ...(config.params || {}) };
  return merged;
}

function buildUrl(baseURL, url, params) {
  let fullUrl = url.startsWith('http') ? url : `${(baseURL || '').replace(/\/$/, '')}/${url.replace(/^\//, '')}`;
  const qs = new URLSearchParams(params).toString();
  return qs ? `${fullUrl}?${qs}` : fullUrl;
}

// -----------------------------------------------------------------------
// HttpClient
// -----------------------------------------------------------------------

class HttpClient {
  #defaults;
  #interceptors = {
    request: new InterceptorManager(),
    response: new InterceptorManager(),
  };
  #cache;

  constructor(config = {}) {
    this.#defaults = {
      baseURL: '',
      timeout: 10_000,
      headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
      params: {},
      retries: 0,
      retryDelay: 300,
      retryOn: [429, 500, 502, 503, 504],
      cacheTTL: 0,
      cacheCapacity: 128,
      ...config,
    };
    this.#cache = new LRUCache(this.#defaults.cacheCapacity);
    this.interceptors = this.#interceptors;
  }

  // -- Interceptors ---------------------------------------------------------

  useRequest(fulfilled, rejected) {
    return this.#interceptors.request.use(fulfilled, rejected);
  }

  useResponse(fulfilled, rejected) {
    return this.#interceptors.response.use(fulfilled, rejected);
  }

  // -- Core request ---------------------------------------------------------

  async request(config) {
    let merged = mergeConfig(this.#defaults, config);

    for (const { fulfilled } of this.#interceptors.request) {
      merged = await fulfilled(merged);
    }

    const cacheKey = `${merged.method?.toUpperCase() ?? 'GET'}:${buildUrl(merged.baseURL, merged.url ?? '', merged.params)}`;

    if ((merged.method ?? 'GET').toUpperCase() === 'GET' && merged.cacheTTL > 0) {
      if (this.#cache.has(cacheKey)) {
        const cached = this.#cache.get(cacheKey).value;
        return cached;
      }
    }

    let lastError;
    const maxAttempts = (merged.retries ?? 0) + 1;

    for (let attempt = 1; attempt <= maxAttempts; attempt++) {
      try {
        let response = await this.#executeRequest(merged);

        for (const { fulfilled } of this.#interceptors.response) {
          await fulfilled(response); // BUG #2: result not assigned back to `response`; response interceptor transformations are silently discarded
        }

        if ((merged.method ?? 'GET').toUpperCase() === 'GET' && merged.cacheTTL > 0) {
          this.#cache.set(cacheKey, response, merged.cacheTTL);
        }

        return response;
      } catch (err) {
        lastError = err;
        const status = err?.status;
        const shouldRetry = attempt < maxAttempts && (
          err instanceof TimeoutError ||
          (merged.retryOn ?? []).includes(status)
        );

        if (!shouldRetry) {
          for (const { rejected } of this.#interceptors.response) {
            if (rejected) await rejected(err);
          }
          throw err;
        }

        const delay = (merged.retryDelay ?? 300) * Math.pow(2, attempt - 1);
        console.warn(`[HttpClient] Attempt ${attempt}/${maxAttempts} failed (${err.message}), retrying in ${delay}ms...`);
        await sleep(delay);
      }
    }
    throw lastError;
  }

  async #executeRequest(config) {
    const url = buildUrl(config.baseURL, config.url ?? '', config.params);
    const method = (config.method ?? 'GET').toUpperCase();

    const fetchOptions = {
      method,
      headers: config.headers,
      body: config.data ? JSON.stringify(config.data) : undefined,
      signal: config.signal,
    };

    const controller = new AbortController();
    const timeoutId = config.timeout > 0
      ? setTimeout(() => controller.abort(), config.timeout)
      : null;

    if (!fetchOptions.signal) fetchOptions.signal = controller.signal;

    try {
      const raw = await fetch(url, fetchOptions);
      clearTimeout(timeoutId);

      const contentType = raw.headers.get('content-type') ?? '';
      let data;
      if (contentType.includes('application/json')) {
        data = await raw.json();
      } else if (contentType.includes('text/')) {
        data = await raw.text();
      } else {
        data = await raw.arrayBuffer();
      }

      if (!raw.ok) {
        throw new HttpError(raw.status, raw.statusText, url, data);
      }

      return {
        data,
        status: raw.status,
        statusText: raw.statusText,
        headers: Object.fromEntries(raw.headers.entries()),
        url,
        config,
      };
    } catch (err) {
      clearTimeout(timeoutId);
      if (err.name === 'AbortError') throw new TimeoutError(config.timeout);
      throw err;
    }
  }

  // -- Convenience methods --------------------------------------------------

  get(url, config = {}) { return this.request({ ...config, url, method: 'GET' }); }
  post(url, data, config = {}) { return this.request({ ...config, url, method: 'POST', data }); }
  put(url, data, config = {}) { return this.request({ ...config, url, method: 'PUT', data }); }
  patch(url, data, config = {}) { return this.request({ ...config, url, method: 'PATCH', data }); }
  delete(url, config = {}) { return this.request({ ...config, url, method: 'DELETE' }); }

  // -- Factory --------------------------------------------------------------

  create(config) {
    return new HttpClient(mergeConfig(this.#defaults, config));
  }

  clearCache() { this.#cache.clear(); }
  invalidateCache(predicate) { this.#cache.invalidate(predicate); }
}

// -----------------------------------------------------------------------
// Default instance + plugin system
// -----------------------------------------------------------------------

const defaultClient = new HttpClient();

defaultClient.useRequest((config) => {
  config.headers = {
    ...config.headers,
    'X-Request-ID': Math.random().toString(36).slice(2),
    'X-Request-Time': new Date().toISOString(),
  };
  return config;
});

defaultClient.useResponse(
  (response) => {
    console.log(`[Response] ${response.status} ${response.url} (${response.config.method?.toUpperCase()})`);
    return response;
  },
  (error) => {
    console.error(`[Error] ${error.message}`);
    return Promise.reject(error);
  }
);

// -----------------------------------------------------------------------
// Demo (Node.js / browser compatible)
// -----------------------------------------------------------------------

async function demo() {
  const api = defaultClient.create({
    baseURL: 'https://jsonplaceholder.typicode.com',
    cacheTTL: 30_000,
    retries: 2,
    timeout: 8_000,
  });

  try {
    const post = await api.get('/posts/1');
    console.log('Post:', post.data);

    const cachedPost = await api.get('/posts/1');
    console.log('Cached post id:', cachedPost.data.id);

    const newPost = await api.post('/posts', { title: 'Hello', body: 'World', userId: 1 });
    console.log('Created:', newPost.status, newPost.data);
  } catch (err) {
    console.error('Demo error:', err.message);
  }
}

if (typeof globalThis.fetch !== 'undefined') {
  demo();
} else {
  console.log('fetch not available in this environment — skipping demo');
}

module.exports = { HttpClient, HttpError, TimeoutError, defaultClient };
