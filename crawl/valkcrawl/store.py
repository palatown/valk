from __future__ import annotations

import hashlib
import json
import os
import sqlite3
import time
from dataclasses import dataclass
from io import BytesIO
from pathlib import Path
from typing import Any, BinaryIO, Iterator

from warcio.archiveiterator import ArchiveIterator
from warcio.statusandheaders import StatusAndHeaders
from warcio.warcwriter import WARCWriter

from . import USER_AGENT, __version__
from .source import Page, Record, Request

SCHEMA = """
create table if not exists fetches (
    url text primary key,
    final_url text not null,
    status integer not null,
    content_type text not null,
    sha256 text not null,
    warc text not null,
    warc_offset integer not null,
    warc_length integer not null,
    fetched_at real not null,
    etag text,
    last_modified text,
    rendered integer not null default 0,
    extra text
);
create table if not exists frontier (
    source text not null,
    url text not null,
    kind text not null,
    render integer not null default 0,
    priority integer not null default 0,
    meta text not null default '{}',
    state text not null default 'todo',  -- todo, done, failed, skipped
    tries integer not null default 0,
    error text,
    added_at real not null,
    primary key (source, url)
);
create index if not exists frontier_todo on frontier (source, state, priority desc, added_at);
create table if not exists records (
    source text not null,
    kind text not null,
    key text not null,
    url text not null,
    fetched_at real not null,
    data text not null,
    primary key (source, kind, key)
);
create table if not exists robots (
    host text primary key,
    status integer not null,
    body text not null,
    fetched_at real not null
);
"""

WARC_MAX_BYTES = 1 << 30
"""A WARC file is closed and a new one started once it passes this size."""
DROPPED_HEADERS = {"content-encoding", "transfer-encoding", "content-length", "connection", "keep-alive"}
"""httpx has already undone any compression, so the headers that described it no longer apply."""
SYNC_S = 30.0


@dataclass
class Fetched:
    url: str
    final_url: str
    status: int
    content_type: str
    sha256: str
    warc: str
    warc_offset: int
    warc_length: int
    fetched_at: float
    etag: str | None
    last_modified: str | None
    rendered: bool
    extra: dict[str, Any]


class Store:
    """Everything a crawl keeps, under one folder:

    - `warc/`: every response as it came, in WARC files (ISO 28500, the web archive format,
      readable by any WARC tool), gzipped a record at a time. This is the archive to keep;
      everything else can be rebuilt from it.
    - `crawl.sqlite`: the queue, what was fetched when and where in the WARC files it is, the
      records read from it, and robots.txt files. Keep it on a local disk: SQLite's locking
      doesn't hold up on network shares.

    Keeping every response means a parser can be changed and run again over the store
    (`valkcrawl reparse`) without fetching anything.
    """

    def __init__(self, root: Path) -> None:
        self.root = root
        root.mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(root / "crawl.sqlite", isolation_level=None)
        self.db.execute("pragma journal_mode=wal")
        self.db.executescript(SCHEMA)
        self._warc: BinaryIO | None = None
        self._warc_name = ""
        self._last_sync = 0.0

    def close(self) -> None:
        self._close_warc()
        self.db.close()

    # The archive

    def _close_warc(self) -> None:
        if self._warc:
            self._warc.flush()
            os.fsync(self._warc.fileno())
            self._warc.close()
            self._warc = None

    def _writer(self) -> WARCWriter:
        if self._warc and self._warc.tell() > WARC_MAX_BYTES:
            self._close_warc()
        if self._warc is None:
            d = self.root / "warc"
            d.mkdir(exist_ok=True)
            stamp = time.strftime("%Y%m%d%H%M%S", time.gmtime())
            n = 1
            while (d / f"valkcrawl-{stamp}-{n:03d}.warc.gz").exists():
                n += 1
            self._warc_name = f"valkcrawl-{stamp}-{n:03d}.warc.gz"
            self._warc = open(d / self._warc_name, "ab")
            w = WARCWriter(self._warc, gzip=True)
            w.write_record(w.create_warcinfo_record(self._warc_name, {
                "software": f"valkcrawl/{__version__}", "http-header-user-agent": USER_AGENT,
                "format": "WARC File Format 1.1"}))
        return WARCWriter(self._warc, gzip=True)

    def _write(self, w: WARCWriter, record) -> tuple[str, int, int]:
        at = self._warc.tell()
        w.write_record(record)
        self._warc.flush()
        if time.time() - self._last_sync > SYNC_S:
            os.fsync(self._warc.fileno())
            self._last_sync = time.time()
        return self._warc_name, at, self._warc.tell() - at

    def archive(self, page: Page, reason: str = "", headers: list[tuple[str, str]] | None = None,
                rendered: bool = False) -> tuple[str, int, int]:
        """Writes a response to the archive and says where it went: file, offset, length."""
        w = self._writer()
        date = time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(page.fetched_at))
        if rendered:
            # The page as the browser drew it: not what the server sent, so a resource, not a response.
            rec = w.create_warc_record(page.final_url, "resource", payload=BytesIO(page.body),
                                       length=len(page.body), warc_content_type=page.content_type,
                                       warc_headers_dict={"WARC-Date": date})
        else:
            hs = [(k, v) for k, v in (headers or []) if k.lower() not in DROPPED_HEADERS]
            hs.append(("Content-Length", str(len(page.body))))
            http = StatusAndHeaders(f"{page.status} {reason}".strip(), hs, protocol="HTTP/1.1")
            rec = w.create_warc_record(page.final_url, "response", payload=BytesIO(page.body),
                                       length=len(page.body), http_headers=http,
                                       warc_headers_dict={"WARC-Date": date})
        where = self._write(w, rec)
        if rendered:
            # The JSON the page loaded while drawing.
            page_id = rec.rec_headers.get_header("WARC-Record-ID")
            for x in page.extra.get("xhr", []):
                body = x["body"].encode("utf-8")
                self._write(w, w.create_warc_record(
                    x["url"], "resource", payload=BytesIO(body), length=len(body),
                    warc_content_type="application/json",
                    warc_headers_dict={"WARC-Date": date, "WARC-Concurrent-To": page_id}))
        return where

    def body(self, f: Fetched) -> bytes:
        if self._warc and f.warc == self._warc_name:
            self._warc.flush()
        with open(self.root / "warc" / f.warc, "rb") as fh:
            fh.seek(f.warc_offset)
            for rec in ArchiveIterator(fh):
                return rec.content_stream().read()
        return b""

    # Fetches

    def fetched(self, url: str) -> Fetched | None:
        row = self.db.execute(
            "select url, final_url, status, content_type, sha256, warc, warc_offset, warc_length, fetched_at,"
            " etag, last_modified, rendered, extra from fetches where url = ?", (url,)).fetchone()
        if not row:
            return None
        return Fetched(*row[:11], bool(row[11]), json.loads(row[12] or "{}"))

    def save_fetch(self, page: Page, etag: str | None, last_modified: str | None, rendered: bool,
                   reason: str = "", headers: list[tuple[str, str]] | None = None) -> None:
        sha = hashlib.sha256(page.body).hexdigest()
        prev = self.fetched(page.url)
        if prev and prev.sha256 == sha and prev.status == page.status:
            where = (prev.warc, prev.warc_offset, prev.warc_length)  # unchanged: no second copy
        else:
            where = self.archive(page, reason, headers, rendered)
        self.db.execute(
            "insert or replace into fetches (url, final_url, status, content_type, sha256, warc, warc_offset,"
            " warc_length, fetched_at, etag, last_modified, rendered, extra) values (?,?,?,?,?,?,?,?,?,?,?,?,?)",
            (page.url, page.final_url, page.status, page.content_type, sha, *where, page.fetched_at, etag,
             last_modified, int(rendered), json.dumps(page.extra) if page.extra else None))

    def touch_fetch(self, url: str, at: float) -> None:
        self.db.execute("update fetches set fetched_at = ? where url = ?", (at, url))

    def page(self, f: Fetched, req: Request | None = None) -> Page:
        return Page(f.url, f.final_url, f.status, f.content_type, self.body(f), f.fetched_at,
                    kind=req.kind if req else "page", meta=req.meta if req else {}, from_store=True,
                    extra=f.extra)

    # Frontier

    def enqueue(self, source: str, req: Request) -> bool:
        cur = self.db.execute(
            "insert or ignore into frontier (source, url, kind, render, priority, meta, added_at)"
            " values (?,?,?,?,?,?,?)",
            (source, req.url, req.kind, int(req.render), req.priority, json.dumps(req.meta), time.time()))
        return cur.rowcount > 0

    def next_todo(self, source: str) -> Request | None:
        row = self.db.execute(
            "select url, kind, render, priority, meta from frontier where source = ? and state = 'todo'"
            " order by priority desc, added_at limit 1", (source,)).fetchone()
        if not row:
            return None
        return Request(row[0], row[1], bool(row[2]), row[3], json.loads(row[4]))

    def mark(self, source: str, url: str, state: str, error: str | None = None) -> None:
        self.db.execute(
            "update frontier set state = ?, error = ?, tries = tries + 1 where source = ? and url = ?",
            (state, error, source, url))

    def reset(self, source: str, states: tuple[str, ...] = ("done", "failed")) -> int:
        q = ",".join("?" * len(states))
        return self.db.execute(
            f"update frontier set state = 'todo' where source = ? and state in ({q})", (source, *states)).rowcount

    def done(self, source: str) -> Iterator[Request]:
        rows = self.db.execute(
            "select url, kind, render, priority, meta from frontier where source = ? and state = 'done'"
            " order by added_at", (source,)).fetchall()
        for r in rows:
            yield Request(r[0], r[1], bool(r[2]), r[3], json.loads(r[4]))

    def counts(self, source: str) -> dict[str, int]:
        return dict(self.db.execute(
            "select state, count(*) from frontier where source = ? group by state", (source,)).fetchall())

    def failures(self, source: str, limit: int = 20) -> list[tuple[str, str]]:
        return self.db.execute(
            "select url, error from frontier where source = ? and state = 'failed' limit ?", (source, limit)).fetchall()

    # Records

    def put_record(self, source: str, page: Page, rec: Record) -> None:
        self.db.execute(
            "insert or replace into records values (?,?,?,?,?,?)",
            (source, rec.kind, rec.key, page.final_url, page.fetched_at, json.dumps(rec.data, ensure_ascii=False)))

    def records(self, source: str, kind: str | None = None) -> Iterator[dict[str, Any]]:
        q = "select kind, key, url, fetched_at, data from records where source = ?"
        args: list[Any] = [source]
        if kind:
            q += " and kind = ?"
            args.append(kind)
        for k, key, url, at, data in self.db.execute(q + " order by kind, key", args):
            yield {"source": source, "kind": k, "key": key, "url": url, "fetched_at": at, "data": json.loads(data)}

    def record_counts(self, source: str) -> dict[str, int]:
        return dict(self.db.execute(
            "select kind, count(*) from records where source = ? group by kind", (source,)).fetchall())

    # robots.txt

    def robots(self, host: str) -> tuple[int, str, float] | None:
        return self.db.execute("select status, body, fetched_at from robots where host = ?", (host,)).fetchone()

    def save_robots(self, host: str, status: int, body: str, at: float) -> None:
        self.db.execute("insert or replace into robots values (?,?,?,?)", (host, status, body, at))
