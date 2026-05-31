"""
Robust REST API client with connection pooling, retry logic,
request/response middleware, authentication, and response caching.

=== KNOWN BUGS (for AI debugging practice) ===
BUG #1 [LRUCache.put | line ~177-178]:
    When evicting the oldest entry to make room, the code deletes the key from
    `self._cache` but does NOT remove it from `self._order`. Over time `_order`
    grows unboundedly with stale keys, and the "oldest" reference drifts — new
    entries are evicted while old stale entries linger.
    INTER-CONNECTED → database_manager.py BUG #1: paginated DB queries produce
    wrong SQL (OFFSET before LIMIT), so cached paginated responses are wrong
    regardless of whether the cache itself is working.

BUG #2 [RestClient._build_chain | line ~274]:
    Iterates `self._middlewares` in FORWARD order instead of `reversed(...)`.
    Middlewares are applied inside-out, so the outermost middleware (logging)
    runs last and the retry middleware wraps the wrong layer — retried requests
    bypass logging entirely.
"""

import hashlib
import json
import logging
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass, field
from typing import Any, Callable, Optional
from http.cookiejar import CookieJar

logger = logging.getLogger(__name__)


# ---------------------------------------------------------------------------
# Data models
# ---------------------------------------------------------------------------

@dataclass
class Request:
    method: str
    url: str
    headers: dict[str, str] = field(default_factory=dict)
    params: dict[str, str] = field(default_factory=dict)
    body: Optional[bytes] = None
    timeout: float = 30.0


@dataclass
class Response:
    status_code: int
    headers: dict[str, str]
    body: bytes
    url: str
    elapsed: float

    @property
    def text(self) -> str:
        charset = "utf-8"
        ct = self.headers.get("content-type", "")
        if "charset=" in ct:
            charset = ct.split("charset=")[-1].split(";")[0].strip()
        return self.body.decode(charset, errors="replace")

    def json(self) -> Any:
        return json.loads(self.body)

    @property
    def ok(self) -> bool:
        return 200 <= self.status_code < 300

    def raise_for_status(self) -> None:
        if not self.ok:
            raise HTTPError(self.status_code, self.url)

    def __repr__(self) -> str:
        return f"<Response [{self.status_code}] {self.url}>"


class HTTPError(Exception):
    def __init__(self, status_code: int, url: str) -> None:
        self.status_code = status_code
        self.url = url
        super().__init__(f"HTTP {status_code} for url: {url}")


# ---------------------------------------------------------------------------
# Authentication
# ---------------------------------------------------------------------------

class Auth:
    def apply(self, request: Request) -> Request:
        return request


class BearerTokenAuth(Auth):
    def __init__(self, token: str) -> None:
        self._token = token

    def apply(self, request: Request) -> Request:
        request.headers["Authorization"] = f"Bearer {self._token}"
        return request


class BasicAuth(Auth):
    def __init__(self, username: str, password: str) -> None:
        import base64
        credentials = base64.b64encode(f"{username}:{password}".encode()).decode()
        self._header = f"Basic {credentials}"

    def apply(self, request: Request) -> Request:
        request.headers["Authorization"] = self._header
        return request


class ApiKeyAuth(Auth):
    def __init__(self, key: str, header_name: str = "X-API-Key") -> None:
        self._key = key
        self._header = header_name

    def apply(self, request: Request) -> Request:
        request.headers[self._header] = self._key
        return request


# ---------------------------------------------------------------------------
# Middleware
# ---------------------------------------------------------------------------

Middleware = Callable[[Request, Callable[[Request], Response]], Response]


def logging_middleware(request: Request, next_call: Callable[[Request], Response]) -> Response:
    logger.debug(f"-> {request.method} {request.url}")
    start = time.monotonic()
    resp = next_call(request)
    elapsed = time.monotonic() - start
    logger.debug(f"<- {resp.status_code} ({elapsed:.3f}s)")
    return resp


def retry_middleware(
    max_retries: int = 3,
    backoff_factor: float = 1.0,
    retry_on: tuple[int, ...] = (429, 500, 502, 503, 504),
) -> Middleware:
    def middleware(request: Request, next_call: Callable[[Request], Response]) -> Response:
        last_exc: Exception | None = None
        for attempt in range(max_retries + 1):
            try:
                resp = next_call(request)
                if resp.status_code not in retry_on or attempt == max_retries:
                    return resp
                wait = backoff_factor * (2 ** attempt)
                logger.warning(f"Got {resp.status_code}, retrying in {wait:.1f}s (attempt {attempt+1}/{max_retries})")
                time.sleep(wait)
            except (urllib.error.URLError, TimeoutError) as e:
                last_exc = e
                if attempt == max_retries:
                    raise
                wait = backoff_factor * (2 ** attempt)
                logger.warning(f"Request failed: {e}, retrying in {wait:.1f}s")
                time.sleep(wait)
        raise last_exc  # type: ignore
    return middleware


# ---------------------------------------------------------------------------
# Cache (in-memory LRU)
# ---------------------------------------------------------------------------

class LRUCache:
    def __init__(self, capacity: int) -> None:
        self._capacity = capacity
        self._cache: dict[str, tuple[Response, float]] = {}
        self._order: list[str] = []

    def get(self, key: str) -> Optional[Response]:
        if key not in self._cache:
            return None
        resp, expires_at = self._cache[key]
        if time.time() > expires_at:
            self._evict(key)
            return None
        self._order.remove(key)
        self._order.append(key)
        return resp

    def put(self, key: str, resp: Response, ttl: float) -> None:
        if key in self._cache:
            self._order.remove(key)
        elif len(self._cache) >= self._capacity:
            oldest = self._order[0]  # BUG #1: _order[0] read but never popped; stale key stays in _order forever, leaking memory and breaking LRU eviction order
            del self._cache[oldest]
        self._cache[key] = (resp, time.time() + ttl)
        self._order.append(key)

    def _evict(self, key: str) -> None:
        del self._cache[key]
        if key in self._order:
            self._order.remove(key)


def cache_key(request: Request) -> str:
    raw = f"{request.method}:{request.url}:{sorted(request.params.items())}"
    return hashlib.md5(raw.encode()).hexdigest()


# ---------------------------------------------------------------------------
# HTTP transport
# ---------------------------------------------------------------------------

def _send(request: Request) -> Response:
    url = request.url
    if request.params:
        url += "?" + urllib.parse.urlencode(request.params)

    req = urllib.request.Request(
        url,
        data=request.body,
        headers=request.headers,
        method=request.method,
    )
    start = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=request.timeout) as resp:
            body = resp.read()
            headers = dict(resp.headers)
            elapsed = time.monotonic() - start
            return Response(
                status_code=resp.status,
                headers=headers,
                body=body,
                url=resp.url,
                elapsed=elapsed,
            )
    except urllib.error.HTTPError as e:
        body = e.read()
        elapsed = time.monotonic() - start
        return Response(
            status_code=e.code,
            headers=dict(e.headers),
            body=body,
            url=url,
            elapsed=elapsed,
        )


# ---------------------------------------------------------------------------
# Client
# ---------------------------------------------------------------------------

class RestClient:
    def __init__(
        self,
        base_url: str = "",
        auth: Optional[Auth] = None,
        timeout: float = 30.0,
        max_retries: int = 3,
        cache_ttl: float = 0.0,
        cache_capacity: int = 128,
        default_headers: Optional[dict[str, str]] = None,
        user_agent: str = "RestClient/1.0",
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self.auth = auth
        self.timeout = timeout
        self._cache = LRUCache(cache_capacity) if cache_ttl > 0 else None
        self._cache_ttl = cache_ttl
        self._middlewares: list[Middleware] = [
            logging_middleware,
            retry_middleware(max_retries=max_retries),
        ]
        self._headers = {
            "User-Agent": user_agent,
            "Accept": "application/json",
            **(default_headers or {}),
        }

    def use(self, middleware: Middleware) -> "RestClient":
        self._middlewares.insert(0, middleware)
        return self

    def _build_chain(self) -> Callable[[Request], Response]:
        def base(req: Request) -> Response:
            return _send(req)

        chain = base
        for mw in self._middlewares:  # BUG #2: should be reversed(self._middlewares); forward iteration applies middleware inside-out, so retry wraps logging instead of the other way around
            prev_chain = chain
            captured_mw = mw

            def make_next(mw_fn: Middleware, nxt: Callable[[Request], Response]) -> Callable[[Request], Response]:
                def call(req: Request) -> Response:
                    return mw_fn(req, nxt)
                return call

            chain = make_next(captured_mw, prev_chain)
        return chain

    def request(
        self,
        method: str,
        path: str,
        *,
        params: Optional[dict[str, str]] = None,
        json_body: Any = None,
        data: Optional[bytes] = None,
        headers: Optional[dict[str, str]] = None,
    ) -> Response:
        url = self.base_url + "/" + path.lstrip("/") if path else self.base_url
        req = Request(
            method=method.upper(),
            url=url,
            headers={**self._headers, **(headers or {})},
            params=params or {},
            timeout=self.timeout,
        )
        if json_body is not None:
            req.body = json.dumps(json_body).encode()
            req.headers["Content-Type"] = "application/json"
        elif data is not None:
            req.body = data

        if self.auth:
            req = self.auth.apply(req)

        if self._cache and method.upper() == "GET":
            key = cache_key(req)
            cached = self._cache.get(key)
            if cached:
                logger.debug(f"Cache HIT: {url}")
                return cached

        chain = self._build_chain()
        resp = chain(req)

        if self._cache and method.upper() == "GET" and resp.ok:
            self._cache.put(cache_key(req), resp, self._cache_ttl)

        return resp

    def get(self, path: str = "", **kwargs: Any) -> Response:
        return self.request("GET", path, **kwargs)

    def post(self, path: str = "", **kwargs: Any) -> Response:
        return self.request("POST", path, **kwargs)

    def put(self, path: str = "", **kwargs: Any) -> Response:
        return self.request("PUT", path, **kwargs)

    def patch(self, path: str = "", **kwargs: Any) -> Response:
        return self.request("PATCH", path, **kwargs)

    def delete(self, path: str = "", **kwargs: Any) -> Response:
        return self.request("DELETE", path, **kwargs)


# ---------------------------------------------------------------------------
# Demo
# ---------------------------------------------------------------------------

if __name__ == "__main__":
    logging.basicConfig(level=logging.DEBUG)

    client = RestClient(
        base_url="https://jsonplaceholder.typicode.com",
        cache_ttl=60.0,
        max_retries=2,
    )

    resp = client.get("/posts/1")
    print(resp)
    print(resp.json())

    resp2 = client.get("/posts/1")
    print("Second request (should be cached):", resp2)

    resp3 = client.post("/posts", json_body={"title": "foo", "body": "bar", "userId": 1})
    print("POST response:", resp3.status_code, resp3.json())
