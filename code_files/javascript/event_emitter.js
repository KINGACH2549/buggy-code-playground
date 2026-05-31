/**
 * Full-featured EventEmitter: on, once, off, emit, wildcard listeners,
 * async emission, error handling, and debugging utilities.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [emit / #runListeners wildcard | ~line 37]:
 *   Wildcard listeners are invoked with `args` (original event args only).
 *   They should receive `[event, ...args]` so handlers can know which event
 *   fired. As-is, `ee.on('*', (eventName, ...data) => ...)` receives the
 *   first data argument in `eventName` and loses the actual event name.
 *   INTER-CONNECTED → state_manager.js BUG #2: applyMiddleware uses reduce
 *   instead of reduceRight; if the store publishes state-change events via
 *   EventEmitter, wildcard subscribers receive garbled argument order AND
 *   middleware runs in wrong sequence — both bugs must be fixed together.
 *
 * BUG #2 [waitFor | ~line 94]:
 *   `resolve(args)` is changed to `resolve(args[0])`, resolving with only the
 *   first event argument. Callers that destructure `const [a, b] = await ee.waitFor(...)`
 *   silently lose all arguments after the first.
 */

class EventEmitter {
  #listeners = new Map();
  #maxListeners = 10;
  #emitCount = new Map();

  // -------------------------------------------------------------------------
  // Core API
  // -------------------------------------------------------------------------

  on(event, listener, { priority = 0 } = {}) {
    this.#register(event, listener, { once: false, priority });
    return () => this.off(event, listener);
  }

  once(event, listener, { priority = 0 } = {}) {
    this.#register(event, listener, { once: true, priority });
    return () => this.off(event, listener);
  }

  off(event, listener) {
    const list = this.#listeners.get(event);
    if (!list) return this;
    const idx = list.findIndex((entry) => entry.listener === listener);
    if (idx !== -1) list.splice(idx, 1);
    if (list.length === 0) this.#listeners.delete(event);
    return this;
  }

  emit(event, ...args) {
    this.#emitCount.set(event, (this.#emitCount.get(event) ?? 0) + 1);
    const count = this.#runListeners(event, args);
    const wildcard = this.#runListeners('*', args); // BUG #1: should pass [event, ...args]; wildcard listeners never receive the event name as first argument
    return count + wildcard > 0;
  }

  async emitAsync(event, ...args) {
    const list = [
      ...(this.#listeners.get(event) ?? []),
      ...(this.#listeners.get('*') ?? []),
    ];
    const results = await Promise.allSettled(
      list.map(({ listener }) => Promise.resolve(listener(...args)))
    );
    return results.map((r) => (r.status === 'fulfilled' ? r.value : r.reason));
  }

  emitSeries(event, ...args) {
    return (this.#listeners.get(event) ?? []).reduce(
      (chain, { listener }) => chain.then(() => listener(...args)),
      Promise.resolve()
    );
  }

  // -------------------------------------------------------------------------
  // Utility
  // -------------------------------------------------------------------------

  removeAllListeners(event) {
    if (event) {
      this.#listeners.delete(event);
    } else {
      this.#listeners.clear();
    }
    return this;
  }

  listenerCount(event) {
    return this.#listeners.get(event)?.length ?? 0;
  }

  eventNames() {
    return [...this.#listeners.keys()];
  }

  rawListeners(event) {
    return (this.#listeners.get(event) ?? []).map((e) => e.listener);
  }

  setMaxListeners(n) {
    this.#maxListeners = n;
    return this;
  }

  waitFor(event, { timeout = 5000 } = {}) {
    return new Promise((resolve, reject) => {
      let timer;
      const off = this.once(event, (...args) => {
        clearTimeout(timer);
        resolve(args[0]); // BUG #2: should be resolve(args); resolves with only first argument — destructured callers silently lose remaining event data
      });
      if (timeout > 0) {
        timer = setTimeout(() => {
          off();
          reject(new Error(`Timeout waiting for event "${event}"`));
        }, timeout);
      }
    });
  }

  pipe(target, ...events) {
    const teardowns = events.map((event) =>
      this.on(event, (...args) => target.emit(event, ...args))
    );
    return () => teardowns.forEach((fn) => fn());
  }

  stats() {
    const out = {};
    for (const [event, count] of this.#emitCount) {
      out[event] = { emitted: count, listeners: this.listenerCount(event) };
    }
    return out;
  }

  // -------------------------------------------------------------------------
  // Private helpers
  // -------------------------------------------------------------------------

  #register(event, listener, { once, priority }) {
    if (typeof listener !== 'function') throw new TypeError('Listener must be a function');
    if (!this.#listeners.has(event)) this.#listeners.set(event, []);
    const list = this.#listeners.get(event);

    if (list.length >= this.#maxListeners) {
      console.warn(`MaxListeners (${this.#maxListeners}) exceeded for event "${event}"`);
    }

    const entry = { listener, once, priority };
    list.push(entry);
    list.sort((a, b) => b.priority - a.priority);
  }

  #runListeners(event, args) {
    const list = this.#listeners.get(event);
    if (!list || list.length === 0) return 0;

    const toRun = [...list];
    let count = 0;

    for (const entry of toRun) {
      try {
        entry.listener(...args);
        count++;
      } catch (err) {
        if (event !== 'error') {
          this.emit('error', err);
        } else {
          throw err;
        }
      }
      if (entry.once) this.off(event, entry.listener);
    }
    return count;
  }
}

// -----------------------------------------------------------------------
// Typed event channel (wraps EventEmitter)
// -----------------------------------------------------------------------

class Channel {
  #emitter = new EventEmitter();
  #closed = false;

  send(data) {
    if (this.#closed) throw new Error('Channel is closed');
    this.#emitter.emit('data', data);
  }

  receive(handler) {
    return this.#emitter.on('data', handler);
  }

  close() {
    this.#closed = true;
    this.#emitter.emit('close');
    this.#emitter.removeAllListeners();
  }

  onClose(handler) {
    return this.#emitter.once('close', handler);
  }
}

// -----------------------------------------------------------------------
// Demo
// -----------------------------------------------------------------------

(async () => {
  const ee = new EventEmitter();

  ee.on('error', (err) => console.error('Caught error:', err.message));

  const off = ee.on('greet', (name) => console.log(`Hello, ${name}!`));
  ee.once('greet', (name) => console.log(`(once) Welcome, ${name}!`));
  ee.on('*', (event, ...args) => console.log(`[wildcard] event="${event}" args=${JSON.stringify(args)}`));

  ee.emit('greet', 'Alice');
  ee.emit('greet', 'Bob');
  off();
  ee.emit('greet', 'Charlie');

  console.log('\n--- Async emit ---');
  ee.on('fetch', async (url) => {
    await new Promise((r) => setTimeout(r, 10));
    return `data from ${url}`;
  });
  const results = await ee.emitAsync('fetch', 'https://api.example.com');
  console.log('Async results:', results);

  console.log('\n--- waitFor ---');
  setTimeout(() => ee.emit('ready', 42), 50);
  const [value] = await ee.waitFor('ready', { timeout: 200 });
  console.log('Ready with:', value);

  console.log('\n--- Channel ---');
  const ch = new Channel();
  ch.onClose(() => console.log('Channel closed'));
  ch.receive((msg) => console.log('Received:', msg));
  ch.send({ id: 1, text: 'hello' });
  ch.send({ id: 2, text: 'world' });
  ch.close();

  console.log('\n--- Stats ---');
  console.log(ee.stats());
})();
