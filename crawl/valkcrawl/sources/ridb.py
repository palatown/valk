from __future__ import annotations

import re
from typing import Iterator
from urllib.parse import urljoin

from ..policy import Policy
from ..source import Page, Record, Request, Source


class RidbDownloads(Source):
    """What Recreation.gov's data download page offers: the RIDB exports and the historical
    reservation files, with the size and date shown for each. The page is drawn by JavaScript,
    so it goes through the browser. This only lists the files; it downloads none.

    robots.txt keeps crawlers out of /api; the API is for use with a key.
    """

    name = "ridb"
    policy = Policy(
        license="U.S. Government public domain; free to use without asking",
        credit="Data Source: Recreation.gov",
        terms_url="https://www.recreation.gov/use-our-data",
        min_delay_s=10.0,
        max_age_days=7.0,
    )
    hosts = frozenset({"ridb.recreation.gov"})

    def seeds(self):
        yield Request("https://ridb.recreation.gov/download", kind="downloads", render=True)

    def parse(self, page: Page) -> Iterator[Record | Request]:
        from selectolax.lexbor import LexborHTMLParser

        doc = LexborHTMLParser(page.text)
        n = 0
        for a in doc.css("a[href]"):
            href = urljoin(page.final_url, a.attributes["href"] or "")
            if not re.search(r"\.(zip|csv|json|gz)(\?|$)", href, re.I):
                continue
            # The nearest table row or list item holds the file's description, date and size.
            box = a
            for _ in range(4):
                if box.parent is None or box.tag in ("tr", "li"):
                    break
                box = box.parent
            yield Record("file", href, {
                "url": href,
                "label": a.text(strip=True),
                "context": re.sub(r"\s+", " ", box.text(separator=" ")).strip()[:500],
            })
            n += 1
        if not n:
            raise ValueError("no files listed; has the page changed, or did it not finish drawing?")
