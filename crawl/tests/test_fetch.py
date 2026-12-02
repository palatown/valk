import httpx
import pytest

from valkcrawl.crawler import Crawler
from valkcrawl.fetch import Fetcher, HostGaveUp, retry_after
from valkcrawl.policy import Policy
from valkcrawl.source import Page, Record, Request, Source
from valkcrawl.store import Store

POLICY = Policy(license="test", credit="test", terms_url="", min_delay_s=5.0)


class Clock:
    """Fake time: sleeping moves it on, and every sleep is noted."""

    def __init__(self) -> None:
        self.now = 1_000_000.0
        self.slept: list[float] = []

    def __call__(self) -> float:
        return self.now

    def sleep(self, s: float) -> None:
        self.slept.append(s)
        self.now += s


def make(tmp_path, handler, clock=None):
    clock = clock or Clock()
    seen: list[httpx.Request] = []

    def h(req: httpx.Request) -> httpx.Response:
        seen.append(req)
        return handler(req)

    store = Store(tmp_path)
    client = httpx.Client(transport=httpx.MockTransport(h), follow_redirects=True)
    return Fetcher(store, client, clock=clock, sleep=clock.sleep), store, clock, seen


def site(robots: str | None = "", pages: dict | None = None, robots_status: int = 200):
    def handler(req: httpx.Request) -> httpx.Response:
        if req.url.path == "/robots.txt":
            return httpx.Response(robots_status, text=robots or "")
        if pages and req.url.path in pages:
            v = pages[req.url.path]
            return v(req) if callable(v) else httpx.Response(200, text=v)
        return httpx.Response(404)
    return handler


def test_paces_requests_to_one_host(tmp_path):
    f, _, clock, _ = make(tmp_path, site("", {"/a": "a", "/b": "b"}))
    f.get(Request("https://x.test/a"), POLICY)
    t = clock.now
    f.get(Request("https://x.test/b"), POLICY)
    assert clock.now - t >= 5.0


def test_crawl_delay_wins_when_longer(tmp_path):
    f, _, clock, _ = make(tmp_path, site("User-agent: *\nCrawl-delay: 20\n", {"/a": "a", "/b": "b"}))
    f.get(Request("https://x.test/a"), POLICY)
    t = clock.now
    f.get(Request("https://x.test/b"), POLICY)
    assert clock.now - t >= 20.0


def test_robots_disallow_is_skipped(tmp_path):
    f, store, _, seen = make(tmp_path, site("User-agent: *\nDisallow: /private\n", {"/private/x": "no", "/ok": "ok"}))

    class S(Source):
        name, policy, hosts = "s", POLICY, frozenset({"x.test"})
        def seeds(self):
            return [Request("https://x.test/private/x"), Request("https://x.test/ok")]
        def parse(self, page):
            yield Record("page", page.url, {"text": page.text})

    st = Crawler(store, f).run(S())
    assert st.skipped == 1 and st.records == 1
    assert "/private/x" not in [r.url.path for r in seen]


def test_robots_for_our_agent(tmp_path):
    f, _, _, _ = make(tmp_path, site("User-agent: valk-crawler\nDisallow: /\n\nUser-agent: *\nAllow: /\n"))
    with pytest.raises(Exception, match="disallows"):
        f.gate.check("https://x.test/a")


def test_robots_server_error_means_stay_out(tmp_path):
    f, _, _, _ = make(tmp_path, site(robots_status=503))
    with pytest.raises(Exception, match="unavailable"):
        f.gate.check("https://x.test/a")


def test_robots_missing_means_no_rules(tmp_path):
    f, _, _, _ = make(tmp_path, site(robots_status=404))
    f.gate.check("https://x.test/anything")


def test_robots_kept_for_a_day(tmp_path):
    f, _, clock, seen = make(tmp_path, site("", {"/a": "a"}))
    f.gate.check("https://x.test/a")
    f.gate.hosts.clear()  # as on a new run
    f.gate.check("https://x.test/a")
    assert [r.url.path for r in seen].count("/robots.txt") == 1
    clock.now += 86400 + 1
    f.gate.hosts.clear()
    f.gate.check("https://x.test/a")
    assert [r.url.path for r in seen].count("/robots.txt") == 2


def test_fresh_page_comes_from_the_store(tmp_path):
    f, _, clock, seen = make(tmp_path, site("", {"/a": "a"}))
    f.get(Request("https://x.test/a"), POLICY)
    clock.now += 3600
    p = f.get(Request("https://x.test/a"), POLICY)
    assert p.from_store and p.text == "a"
    assert [r.url.path for r in seen].count("/a") == 1


def test_stale_page_is_asked_for_with_its_etag(tmp_path):
    def a(req):
        if req.headers.get("If-None-Match") == '"v1"':
            return httpx.Response(304)
        return httpx.Response(200, text="a", headers={"ETag": '"v1"'})

    f, store, clock, seen = make(tmp_path, site("", {"/a": a}))
    f.get(Request("https://x.test/a"), POLICY)
    clock.now += 31 * 86400
    p = f.get(Request("https://x.test/a"), POLICY)
    assert p.text == "a" and p.fetched_at == clock.now
    assert seen[-1].headers["If-None-Match"] == '"v1"'


def test_busy_host_is_waited_for_and_slowed(tmp_path):
    calls = {"n": 0}

    def a(req):
        calls["n"] += 1
        return httpx.Response(429, headers={"Retry-After": "120"}) if calls["n"] == 1 else httpx.Response(200, text="a")

    f, _, clock, _ = make(tmp_path, site("", {"/a": a, "/b": "b"}))
    assert f.get(Request("https://x.test/a"), POLICY).text == "a"
    assert 120 in clock.slept
    t = clock.now
    f.get(Request("https://x.test/b"), POLICY)
    assert clock.now - t >= 10.0  # twice the usual 5 s now


def test_long_retry_after_stops_the_host(tmp_path):
    f, _, _, _ = make(tmp_path, site("", {"/a": lambda r: httpx.Response(503, headers={"Retry-After": "7200"})}))
    with pytest.raises(HostGaveUp):
        f.get(Request("https://x.test/a"), POLICY)


def test_retry_after_forms():
    assert retry_after("30", 0) == 30
    assert retry_after("Wed, 21 Oct 2015 07:28:00 GMT", 1445412480 - 60) == 60
    assert retry_after("soon", 0) is None


def test_failed_pages_are_marked_and_the_run_goes_on(tmp_path):
    f, store, _, _ = make(tmp_path, site("", {"/ok": "ok"}))

    class S(Source):
        name, policy, hosts = "s", POLICY, frozenset({"x.test"})
        def seeds(self):
            return [Request("https://x.test/missing"), Request("https://x.test/ok")]
        def parse(self, page):
            yield Record("page", page.url, {})

    st = Crawler(store, f).run(S())
    assert st.failed == 1 and st.records == 1
    assert store.counts("s") == {"failed": 1, "done": 1}


def test_requests_off_the_source_hosts_are_dropped(tmp_path):
    f, store, _, _ = make(tmp_path, site("", {"/a": "a"}))

    class S(Source):
        name, policy, hosts = "s", POLICY, frozenset({"x.test"})
        def seeds(self):
            return [Request("https://x.test/a")]
        def parse(self, page):
            yield Request("https://elsewhere.test/b")
            yield Request("https://x.test/c")

    Crawler(store, f).run(S(), max_pages=1)
    assert store.counts("s") == {"done": 1, "todo": 1}


def test_reparse_reads_the_store_only(tmp_path):
    f, store, _, seen = make(tmp_path, site("", {"/a": "hello"}))

    class S(Source):
        name, policy, hosts = "s", POLICY, frozenset({"x.test"})
        upper = False
        def seeds(self):
            return [Request("https://x.test/a")]
        def parse(self, page):
            yield Record("page", "a", {"text": page.text.upper() if self.upper else page.text})

    c = Crawler(store, f)
    c.run(S())
    n = len(seen)
    s2 = S()
    s2.upper = True
    c.reparse(s2)
    assert len(seen) == n
    assert next(store.records("s"))["data"]["text"] == "HELLO"


def test_archive_is_plain_warc(tmp_path):
    from warcio.archiveiterator import ArchiveIterator

    f, store, clock, _ = make(tmp_path, site("", {"/a": lambda r: httpx.Response(
        200, text="hello", headers={"Content-Type": "text/plain", "ETag": '"1"'})}))
    f.get(Request("https://x.test/a"), POLICY)
    clock.now += 31 * 86400
    f.get(Request("https://x.test/a"), POLICY)  # same body again: not stored twice
    store.close()
    recs = []
    for p in (tmp_path / "warc").iterdir():
        with open(p, "rb") as fh:
            for rec in ArchiveIterator(fh):
                recs.append((rec.rec_type, rec.rec_headers.get_header("WARC-Target-URI"),
                             rec.http_headers.get_header("ETag") if rec.http_headers else None,
                             rec.content_stream().read()))
    assert [r[0] for r in recs] == ["warcinfo", "response"]
    assert recs[1][1:] == ("https://x.test/a", '"1"', b"hello")
