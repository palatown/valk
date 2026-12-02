from __future__ import annotations

import gzip
import hashlib
import json
import sqlite3
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Iterator

from .source import Page, Record, Request

SCHEMA = """
create table if not exists fetches (
    url text primary key,
    final_url text not null,
    status integer not null,
    content_type text not null,
    sha256 text,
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


@dataclass
class Fetched:
    url: str
    final_url: str
    status: int
    content_type: str
    sha256: str | None
    fetched_at: float
    etag: str | None
    last_modified: str | None
    rendered: bool
    extra: dict[str, Any]


class Store:
    """Everything a crawl keeps, under one folder: a SQLite database with the queue, what was
    fetched when and the records read from it, and the response bodies, gzipped, by hash.

    Keeping every body means a parser can be changed and run again over the store
    (`valkcrawl reparse`) without fetching anything.
    """

    def __init__(self, root: Path) -> None:
        self.root = root
        root.mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(root / "crawl.sqlite", isolation_level=None)
        self.db.execute("pragma journal_mode=wal")
        self.db.executescript(SCHEMA)

    def close(self) -> None:
        self.db.close()

    # Bodies

    def _blob(self, sha: str) -> Path:
        return self.root / "blobs" / sha[:2] / f"{sha}.gz"

    def put_body(self, body: bytes) -> str:
        sha = hashlib.sha256(body).hexdigest()
        p = self._blob(sha)
        if not p.exists():
            p.parent.mkdir(parents=True, exist_ok=True)
            tmp = p.with_suffix(".part")
            tmp.write_bytes(gzip.compress(body))
            tmp.replace(p)
        return sha

    def body(self, sha: str | None) -> bytes:
        return gzip.decompress(self._blob(sha).read_bytes()) if sha else b""

    # Fetches

    def fetched(self, url: str) -> Fetched | None:
        row = self.db.execute(
            "select url, final_url, status, content_type, sha256, fetched_at, etag, last_modified, rendered, extra"
            " from fetches where url = ?", (url,)).fetchone()
        if not row:
            return None
        return Fetched(*row[:8], bool(row[8]), json.loads(row[9] or "{}"))

    def save_fetch(self, page: Page, etag: str | None, last_modified: str | None, rendered: bool) -> None:
        sha = self.put_body(page.body) if page.body else None
        self.db.execute(
            "insert or replace into fetches values (?,?,?,?,?,?,?,?,?,?)",
            (page.url, page.final_url, page.status, page.content_type, sha, page.fetched_at, etag,
             last_modified, int(rendered), json.dumps(page.extra) if page.extra else None))

    def touch_fetch(self, url: str, at: float) -> None:
        self.db.execute("update fetches set fetched_at = ? where url = ?", (at, url))

    def page(self, f: Fetched, req: Request | None = None) -> Page:
        return Page(f.url, f.final_url, f.status, f.content_type, self.body(f.sha256), f.fetched_at,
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
