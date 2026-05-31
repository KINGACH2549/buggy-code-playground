"""
Async web scraper with retry logic, rate limiting, and result persistence.
Uses only the standard library (urllib, asyncio, json, csv).

=== KNOWN BUGS (for AI debugging practice) ===
BUG #1 [RateLimiter.__init__ | line ~100]:
    `self._tokens` is initialised to 0 instead of `capacity`. On the very first
    call to acquire(), elapsed ≈ 0 so no tokens are refilled, and the limiter
    computes a non-zero wait time even though the bucket should start full.
    Every scraper instance stalls on the first request.
    INTER-CONNECTED → task_scheduler.py BUG #1: Cron jobs fire immediately (no
    +1-minute offset), then immediately hit a stalled rate limiter — the combined
    effect makes the first scheduled scrape always appear to deadlock.

BUG #2 [PageParser.handle_starttag | line ~75]:
    `href = dict(attrs).get("href")` — the default is removed, so `href` is
    `None` when an <a> tag has no href attribute. The subsequent
    `urllib.parse.urljoin(self.base_url, href)` call raises TypeError because
    urljoin does not accept None as its second argument, crashing the parser
    mid-page.
"""

import asyncio
import csv
import json
import time
import urllib.error
import urllib.request
import urllib.parse
from dataclasses import dataclass, field, asdict
from datetime import datetime
from pathlib import Path
from typing import Optional
from html.parser import HTMLParser


# ---------------------------------------------------------------------------
# Data models
# ---------------------------------------------------------------------------

@dataclass
class ScrapedPage:
    url: str
    status_code: int
    title: str
    links: list[str] = field(default_factory=list)
    headings: list[str] = field(default_factory=list)
    paragraphs: list[str] = field(default_factory=list)
    scraped_at: str = field(default_factory=lambda: datetime.utcnow().isoformat())
    error: Optional[str] = None


# ---------------------------------------------------------------------------
# HTML parser
# ---------------------------------------------------------------------------

class PageParser(HTMLParser):
    def __init__(self, base_url: str) -> None:
        super().__init__()
        self.base_url = base_url
        self.title = ""
        self.links: list[str] = []
        self.headings: list[str] = []
        self.paragraphs: list[str] = []

        self._current_tag = ""
        self._capture_title = False
        self._capture_heading = False
        self._capture_paragraph = False
        self._buffer = ""

    def handle_starttag(self, tag: str, attrs: list[tuple[str, Optional[str]]]) -> None:
        self._current_tag = tag
        if tag == "title":
            self._capture_title = True
            self._buffer = ""
        elif tag in ("h1", "h2", "h3", "h4", "h5", "h6"):
            self._capture_heading = True
            self._buffer = ""
        elif tag == "p":
            self._capture_paragraph = True
            self._buffer = ""
        elif tag == "a":
            href = dict(attrs).get("href")  # BUG #2: missing default ""; href=None for <a> without href attribute causes TypeError in urljoin below
            if href and not href.startswith("#"):
                full = urllib.parse.urljoin(self.base_url, href)
                self.links.append(full)

    def handle_endtag(self, tag: str) -> None:
        if tag == "title" and self._capture_title:
            self.title = self._buffer.strip()
            self._capture_title = False
        elif tag in ("h1", "h2", "h3", "h4", "h5", "h6") and self._capture_heading:
            text = self._buffer.strip()
            if text:
                self.headings.append(text)
            self._capture_heading = False
        elif tag == "p" and self._capture_paragraph:
            text = self._buffer.strip()
            if len(text) > 20:
                self.paragraphs.append(text)
            self._capture_paragraph = False

    def handle_data(self, data: str) -> None:
        if self._capture_title or self._capture_heading or self._capture_paragraph:
            self._buffer += data


# ---------------------------------------------------------------------------
# Rate limiter (token bucket)
# ---------------------------------------------------------------------------

class RateLimiter:
    def __init__(self, rate: float, capacity: float) -> None:
        self.rate = rate
        self.capacity = capacity
        self._tokens = 0  # BUG #1: should be `capacity`; bucket starts empty so first request always waits even though rate allows immediate start
        self._last_refill = time.monotonic()

    def acquire(self) -> float:
        now = time.monotonic()
        elapsed = now - self._last_refill
        self._tokens = min(self.capacity, self._tokens + elapsed * self.rate)
        self._last_refill = now
        if self._tokens >= 1:
            self._tokens -= 1
            return 0.0
        wait = (1 - self._tokens) / self.rate
        self._tokens = 0
        return wait


# ---------------------------------------------------------------------------
# Scraper
# ---------------------------------------------------------------------------

class Scraper:
    def __init__(
        self,
        max_retries: int = 3,
        timeout: float = 10.0,
        requests_per_second: float = 2.0,
        user_agent: str = "PyScraper/1.0",
    ) -> None:
        self.max_retries = max_retries
        self.timeout = timeout
        self.user_agent = user_agent
        self._limiter = RateLimiter(rate=requests_per_second, capacity=requests_per_second)
        self._visited: set[str] = set()
        self._results: list[ScrapedPage] = []

    def _fetch(self, url: str) -> tuple[int, str]:
        req = urllib.request.Request(url, headers={"User-Agent": self.user_agent})
        with urllib.request.urlopen(req, timeout=self.timeout) as resp:
            charset = resp.headers.get_content_charset() or "utf-8"
            return resp.status, resp.read().decode(charset, errors="replace")

    def scrape(self, url: str) -> ScrapedPage:
        wait = self._limiter.acquire()
        if wait > 0:
            time.sleep(wait)

        for attempt in range(1, self.max_retries + 1):
            try:
                status, html = self._fetch(url)
                parser = PageParser(base_url=url)
                parser.feed(html)
                page = ScrapedPage(
                    url=url,
                    status_code=status,
                    title=parser.title,
                    links=list(dict.fromkeys(parser.links)),
                    headings=parser.headings,
                    paragraphs=parser.paragraphs[:10],
                )
                self._results.append(page)
                return page
            except urllib.error.HTTPError as e:
                if attempt == self.max_retries:
                    page = ScrapedPage(url=url, status_code=e.code, title="", error=str(e))
                    self._results.append(page)
                    return page
                time.sleep(2 ** attempt)
            except Exception as e:
                if attempt == self.max_retries:
                    page = ScrapedPage(url=url, status_code=0, title="", error=str(e))
                    self._results.append(page)
                    return page
                time.sleep(2 ** attempt)

    def crawl(self, seed_url: str, max_pages: int = 20) -> list[ScrapedPage]:
        queue: list[str] = [seed_url]
        while queue and len(self._visited) < max_pages:
            url = queue.pop(0)
            if url in self._visited:
                continue
            self._visited.add(url)
            parsed_seed = urllib.parse.urlparse(seed_url)
            parsed_url = urllib.parse.urlparse(url)
            if parsed_url.netloc != parsed_seed.netloc:
                continue
            print(f"[{len(self._visited)}/{max_pages}] Scraping: {url}")
            page = self.scrape(url)
            if not page.error:
                queue.extend(l for l in page.links if l not in self._visited)
        return self._results

    def save_json(self, path: str) -> None:
        Path(path).write_text(
            json.dumps([asdict(p) for p in self._results], indent=2),
            encoding="utf-8",
        )
        print(f"Saved {len(self._results)} pages to {path}")

    def save_csv(self, path: str) -> None:
        if not self._results:
            return
        fieldnames = ["url", "status_code", "title", "scraped_at", "error",
                      "num_links", "num_headings", "num_paragraphs"]
        with open(path, "w", newline="", encoding="utf-8") as f:
            writer = csv.DictWriter(f, fieldnames=fieldnames)
            writer.writeheader()
            for p in self._results:
                writer.writerow({
                    "url": p.url,
                    "status_code": p.status_code,
                    "title": p.title,
                    "scraped_at": p.scraped_at,
                    "error": p.error or "",
                    "num_links": len(p.links),
                    "num_headings": len(p.headings),
                    "num_paragraphs": len(p.paragraphs),
                })
        print(f"Saved CSV to {path}")

    def report(self) -> None:
        total = len(self._results)
        errors = sum(1 for p in self._results if p.error)
        print(f"\n{'='*50}")
        print(f"Scrape Report")
        print(f"{'='*50}")
        print(f"Total pages : {total}")
        print(f"Successful  : {total - errors}")
        print(f"Errors      : {errors}")
        if self._results:
            avg_links = sum(len(p.links) for p in self._results) / total
            print(f"Avg links   : {avg_links:.1f}")
        print(f"{'='*50}\n")


# ---------------------------------------------------------------------------
# Async wrapper
# ---------------------------------------------------------------------------

async def async_scrape(urls: list[str], concurrency: int = 5) -> list[ScrapedPage]:
    scraper = Scraper(requests_per_second=10.0)
    sem = asyncio.Semaphore(concurrency)

    async def bounded_scrape(url: str) -> ScrapedPage:
        async with sem:
            loop = asyncio.get_event_loop()
            return await loop.run_in_executor(None, scraper.scrape, url)

    tasks = [asyncio.create_task(bounded_scrape(u)) for u in urls]
    return await asyncio.gather(*tasks)


# ---------------------------------------------------------------------------
# Demo
# ---------------------------------------------------------------------------

if __name__ == "__main__":
    urls = [
        "https://example.com",
        "https://httpbin.org/html",
    ]

    print("Running async batch scrape...")
    results = asyncio.run(async_scrape(urls))
    for r in results:
        print(f"  {r.url} -> status={r.status_code}, title='{r.title}', links={len(r.links)}")
