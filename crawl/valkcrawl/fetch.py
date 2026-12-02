from __future__ import annotations

import email.utils
import logging
import time
from dataclasses import dataclass, field
from typing import Callable
from urllib.parse import urlsplit

import httpx
from protego import Protego

from . import USER_AGENT
from .policy import Policy
from .source import Page, Request
from .store import Store

log = logging.getLogger("valkcrawl")

ROBOTS_AGENT = "valk-crawler"
ROBOTS_MAX_AGE_S = 24 * 3600
RETRY_STATUSES = {429, 500, 502, 503, 504}
MAX_RETRIES = 3
MAX_WAIT_S = 3600
"""A host that asks us to wait longer than this is left alone for the rest of the run."""
MAX_FAILURES_IN_A_ROW = 5


class Disallowed(Exception):
    """robots.txt doesn't let us fetch this URL."""


class HostGaveUp(Exception):
    """The host is failing or asking us to back off for a long time: stop crawling it this run."""


@dataclass
class HostState:
    next_at: float = 0.0
    slowdown: float = 1.0
    """Multiplies the delay; doubled each time the host says it's busy, up to 10."""
    failures: int = 0
    robots: Protego | None = None
    robots_until: float = 0.0
    robots_allow_all: bool = False
    robots_deny_all: bool = False


@dataclass
class Gate:
    """robots.txt and pacing, per host.

    robots.txt is read as RFC 9309 says: a 4xx means no rules, a 5xx or no answer means stay
    out. It's kept for a day. Requests to one host are spaced by the largest of the source's
    own delay, robots.txt's Crawl-delay or Request-rate, times however much the host has asked
    us to slow down.
    """

    store: Store
    client: httpx.Client
    clock: Callable[[], float] = time.time
    sleep: Callable[[float], None] = time.sleep
    hosts: dict[str, HostState] = field(default_factory=dict)

    def host(self, url: str) -> tuple[str, HostState]:
        u = urlsplit(url)
        key = f"{u.scheme}://{u.netloc}"
        return key, self.hosts.setdefault(key, HostState())

    def _load_robots(self, key: str, h: HostState) -> None:
        now = self.clock()
        if h.robots_until > now:
            return
        saved = self.store.robots(key)
        if saved and now - saved[2] < ROBOTS_MAX_AGE_S:
            status, body, at = saved
        else:
            self._pace(h, 0)
            try:
                r = self.client.get(key + "/robots.txt", follow_redirects=True)
                status, body = r.status_code, r.text if r.status_code < 300 else ""
            except httpx.HTTPError as e:
                log.warning("robots.txt for %s: %s", key, e)
                status, body = 599, ""
            at = now
            h.next_at = self.clock()
            # Don't keep a server error for a day: try again within the hour.
            self.store.save_robots(key, status, body, at if status < 500 else at - ROBOTS_MAX_AGE_S + 3600)
        h.robots_allow_all = 400 <= status < 500
        h.robots_deny_all = status >= 500
        h.robots = Protego.parse(body) if status < 300 else None
        h.robots_until = at + ROBOTS_MAX_AGE_S if status < 500 else now + 3600

    def check(self, url: str) -> None:
        key, h = self.host(url)
        self._load_robots(key, h)
        if h.robots_deny_all:
            raise Disallowed(f"{key}/robots.txt is unavailable, so staying out")
        if h.robots and not h.robots.can_fetch(url, ROBOTS_AGENT):
            raise Disallowed(f"robots.txt disallows {url}")

    def delay(self, url: str, policy: Policy) -> float:
        _, h = self.host(url)
        d = policy.min_delay_s
        if h.robots:
            cd = h.robots.crawl_delay(ROBOTS_AGENT)
            if cd:
                d = max(d, float(cd))
            rr = h.robots.request_rate(ROBOTS_AGENT)
            if rr and rr.requests:
                d = max(d, rr.seconds / rr.requests)
        return d * h.slowdown

    def _pace(self, h: HostState, delay: float) -> None:
        wait = h.next_at + delay - self.clock()
        if wait > 0:
            self.sleep(wait)

    def wait(self, url: str, policy: Policy) -> None:
        """Blocks until this URL may be fetched; raises [Disallowed] if it may not be at all."""
        self.check(url)
        _, h = self.host(url)
        self._pace(h, self.delay(url, policy))

    def sent(self, url: str) -> None:
        self.host(url)[1].next_at = self.clock()

    def busy(self, url: str) -> None:
        h = self.host(url)[1]
        h.slowdown = min(h.slowdown * 2, 10.0)

    def failed(self, url: str) -> None:
        h = self.host(url)[1]
        h.failures += 1
        if h.failures >= MAX_FAILURES_IN_A_ROW:
            raise HostGaveUp(f"{h.failures} failures in a row from {self.host(url)[0]}")

    def succeeded(self, url: str) -> None:
        self.host(url)[1].failures = 0


def retry_after(value: str | None, now: float) -> float | None:
    if not value:
        return None
    if value.strip().isdigit():
        return float(value.strip())
    try:
        return max(0.0, email.utils.parsedate_to_datetime(value).timestamp() - now)
    except (TypeError, ValueError):
        return None


class Fetcher:
    """Fetches pages politely and keeps them. A page fetched within the source's max age comes
    from the store; an older one is asked for again with If-None-Match / If-Modified-Since."""

    def __init__(self, store: Store, client: httpx.Client | None = None,
                 clock: Callable[[], float] = time.time, sleep: Callable[[float], None] = time.sleep) -> None:
        self.store = store
        self.client = client or httpx.Client(
            headers={"User-Agent": USER_AGENT, "Accept-Encoding": "gzip, deflate"},
            timeout=httpx.Timeout(60.0, connect=20.0), follow_redirects=True)
        self.clock = clock
        self.sleep = sleep
        self.gate = Gate(store, self.client, clock, sleep)
        self._browser = None

    def close(self) -> None:
        if self._browser:
            self._browser.close()
        self.client.close()

    def get(self, req: Request, policy: Policy, refresh: bool = False) -> Page:
        prev = self.store.fetched(req.url)
        if prev and not refresh and self.clock() - prev.fetched_at < policy.max_age_days * 86400:
            return self.store.page(prev, req)
        if req.render:
            return self._render(req, policy)

        headers = {}
        if prev and prev.status == 200:
            if prev.etag:
                headers["If-None-Match"] = prev.etag
            if prev.last_modified:
                headers["If-Modified-Since"] = prev.last_modified

        for attempt in range(MAX_RETRIES + 1):
            self.gate.wait(req.url, policy)
            try:
                r = self.client.get(req.url, headers=headers)
            except httpx.HTTPError as e:
                self.gate.sent(req.url)
                self.gate.failed(req.url)
                if attempt == MAX_RETRIES:
                    raise
                log.warning("%s: %s; trying again", req.url, e)
                self.sleep(30 * 4 ** attempt)
                continue
            self.gate.sent(req.url)
            if r.status_code in RETRY_STATUSES:
                self.gate.busy(req.url)
                self.gate.failed(req.url)
                wait = retry_after(r.headers.get("Retry-After"), self.clock())
                if wait is not None and wait > MAX_WAIT_S:
                    raise HostGaveUp(f"{req.url}: asked to wait {wait:.0f} s")
                if attempt == MAX_RETRIES:
                    break
                wait = wait if wait is not None else 30 * 4 ** attempt
                log.warning("%s: %s; waiting %.0f s", req.url, r.status_code, wait)
                self.sleep(wait)
                continue
            self.gate.succeeded(req.url)
            now = self.clock()
            if r.status_code == 304 and prev:
                self.store.touch_fetch(req.url, now)
                prev.fetched_at = now
                return self.store.page(prev, req)
            page = Page(req.url, str(r.url), r.status_code, r.headers.get("Content-Type", ""), r.content, now,
                        kind=req.kind, meta=req.meta)
            self.store.save_fetch(page, r.headers.get("ETag"), r.headers.get("Last-Modified"), rendered=False,
                                  reason=r.reason_phrase, headers=r.headers.multi_items())
            return page
        page = Page(req.url, str(r.url), r.status_code, r.headers.get("Content-Type", ""), b"", self.clock(),
                    kind=req.kind, meta=req.meta)
        return page

    def _render(self, req: Request, policy: Policy) -> Page:
        if self._browser is None:
            from .browser import Browser
            self._browser = Browser()
        self.gate.wait(req.url, policy)
        try:
            page = self._browser.render(req.url)
        except Exception:
            self.gate.sent(req.url)
            self.gate.failed(req.url)
            raise
        self.gate.sent(req.url)
        self.gate.succeeded(req.url)
        page.kind, page.meta, page.fetched_at = req.kind, req.meta, self.clock()
        self.store.save_fetch(page, None, None, rendered=True)
        return page
