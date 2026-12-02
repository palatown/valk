from __future__ import annotations

import argparse
import json
import logging
import os
import sys
from pathlib import Path

from .crawler import Crawler
from .fetch import Fetcher
from .sources import SOURCES
from .store import Store

DEFAULT_DATA = Path(os.environ.get("VALKCRAWL_DATA") or Path(__file__).resolve().parents[2] / "data" / "crawl")


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(prog="valkcrawl", description="Polite crawlers for open trail and route data")
    ap.add_argument("--data", type=Path, default=DEFAULT_DATA, help=f"where the crawl is kept (default {DEFAULT_DATA})")
    ap.add_argument("-v", "--verbose", action="store_true")
    sub = ap.add_subparsers(dest="cmd", required=True)

    sub.add_parser("sources", help="list the sources and their terms")

    p = sub.add_parser("run", help="crawl a source, picking up where the last run stopped")
    p.add_argument("source", choices=SOURCES)
    p.add_argument("--max", type=int, help="stop after this many pages")
    p.add_argument("--refresh", action="store_true", help="ask again for pages younger than the source's max age")
    p.add_argument("--again", action="store_true", help="queue every page already done or failed again first")
    p.add_argument("-o", "--option", action="append", default=[], metavar="KEY=VALUE", help="a source option")

    p = sub.add_parser("reparse", help="read every fetched page again with the current parser; fetches nothing")
    p.add_argument("source", choices=SOURCES)
    p.add_argument("-o", "--option", action="append", default=[], metavar="KEY=VALUE")

    p = sub.add_parser("status", help="what's queued, done and failed")
    p.add_argument("source", choices=SOURCES)

    p = sub.add_parser("records", help="print records as JSON lines")
    p.add_argument("source", choices=SOURCES)
    p.add_argument("--kind")

    a = ap.parse_args(argv)
    logging.basicConfig(level=logging.INFO if a.verbose else logging.WARNING, format="%(asctime)s %(message)s")

    if a.cmd == "sources":
        for name, cls in SOURCES.items():
            pol = cls.policy
            print(f"{name}: {pol.license}. Credit: {pol.credit}. Share-alike: {'yes' if pol.share_alike else 'no'}. "
                  f"{pol.terms_url}" + (f"\n  {pol.notes}" if pol.notes else ""))
        return 0

    store = Store(a.data)
    try:
        if a.cmd == "status":
            print(json.dumps({"queue": store.counts(a.source), "records": store.record_counts(a.source)}))
            for url, err in store.failures(a.source):
                print(f"failed {url}: {(err or '').strip().splitlines()[-1] if err else ''}")
            return 0
        if a.cmd == "records":
            for r in store.records(a.source, a.kind):
                print(json.dumps(r, ensure_ascii=False))
            return 0

        source = SOURCES[a.source](**dict(o.split("=", 1) for o in a.option))
        fetcher = Fetcher(store)
        try:
            crawler = Crawler(store, fetcher)
            if a.cmd == "reparse":
                st = crawler.reparse(source)
            else:
                if a.again:
                    store.reset(source.name)
                st = crawler.run(source, a.max, a.refresh)
        finally:
            fetcher.close()
        print(json.dumps(st.__dict__))
        return 1 if st.stopped else 0
    except KeyboardInterrupt:
        print("stopped; run again to carry on", file=sys.stderr)
        return 130
    finally:
        store.close()


if __name__ == "__main__":
    sys.exit(main())
