from __future__ import annotations

import logging
import traceback
from dataclasses import dataclass

from .fetch import Disallowed, Fetcher, HostGaveUp
from .source import Page, Record, Request, Source
from .store import Store

log = logging.getLogger("valkcrawl")


@dataclass
class RunStats:
    pages: int = 0
    fetched: int = 0
    records: int = 0
    queued: int = 0
    failed: int = 0
    skipped: int = 0
    stopped: str | None = None


class Crawler:
    """Runs a source: seeds the queue, then takes pages off it one at a time, fetches each,
    keeps what the source reads from it and queues the pages it points to. Every step is saved
    as it goes, so a run can be stopped and picked up again at any point."""

    def __init__(self, store: Store, fetcher: Fetcher) -> None:
        self.store = store
        self.fetcher = fetcher

    def run(self, source: Source, max_pages: int | None = None, refresh: bool = False) -> RunStats:
        st = RunStats()
        for req in source.seeds():
            if self.store.enqueue(source.name, req):
                st.queued += 1
        while max_pages is None or st.pages < max_pages:
            req = self.store.next_todo(source.name)
            if req is None:
                break
            st.pages += 1
            try:
                page = self.fetcher.get(req, source.policy, refresh=refresh)
            except Disallowed as e:
                self.store.mark(source.name, req.url, "skipped", str(e))
                st.skipped += 1
                continue
            except HostGaveUp as e:
                self.store.mark(source.name, req.url, "todo", str(e))
                st.stopped = str(e)
                break
            except Exception as e:
                self.store.mark(source.name, req.url, "failed", f"{type(e).__name__}: {e}")
                st.failed += 1
                continue
            if not page.from_store:
                st.fetched += 1
            if not page.ok:
                self.store.mark(source.name, req.url, "failed", f"HTTP {page.status}")
                st.failed += 1
                continue
            try:
                self._take(source, page, st)
            except Exception:
                self.store.mark(source.name, req.url, "failed", traceback.format_exc(limit=3))
                st.failed += 1
                continue
            self.store.mark(source.name, req.url, "done")
            log.info("%s %s", "kept" if page.from_store else "fetched", req.url)
        return st

    def reparse(self, source: Source) -> RunStats:
        """Reads every page already fetched again, with the source's current parser. Fetches nothing."""
        st = RunStats()
        for req in list(self.store.done(source.name)):
            f = self.store.fetched(req.url)
            if not f:
                continue
            st.pages += 1
            self._take(source, self.store.page(f, req), st)
        return st

    def _take(self, source: Source, page: Page, st: RunStats) -> None:
        self.store.db.execute("begin")
        try:
            for item in source.parse(page):
                if isinstance(item, Record):
                    self.store.put_record(source.name, page, item)
                    st.records += 1
                elif isinstance(item, Request):
                    if source.allows(item.url) and self.store.enqueue(source.name, item):
                        st.queued += 1
            self.store.db.execute("commit")
        except BaseException:
            self.store.db.execute("rollback")
            raise
