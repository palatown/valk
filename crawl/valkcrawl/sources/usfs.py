from __future__ import annotations

import re
from typing import Iterator
from xml.etree import ElementTree

from ..policy import Policy
from ..source import Page, Record, Request, Source

SITE = "https://www.fs.usda.gov"
SM = "{http://www.sitemaps.org/schemas/sitemap/0.9}"


def https(url: str) -> str:
    return re.sub(r"^http://", "https://", url.strip())


class UsfsTrails(Source):
    """Forest Service trail pages, one forest at a time, found through each forest's sitemap.

    Option `forests`: comma-separated forest paths, e.g. `r06/mbs,r06/okanogan-wenatchee` (Mt. Baker-Snoqualmie,
    Okanogan-Wenatchee). Default r06/mbs.
    """

    name = "usfs"
    policy = Policy(
        license="Public domain (17 USC 105); the site asks for credit",
        credit="USDA Forest Service",
        terms_url="https://www.fs.usda.gov/about-agency/disclaimers-important-notices",
        min_delay_s=5.0,
        notes="Text and facts only: photos may carry their own terms.",
    )
    hosts = frozenset({"www.fs.usda.gov"})

    @property
    def forests(self) -> list[str]:
        return [f.strip().strip("/") for f in self.options.get("forests", "r06/mbs").split(",") if f.strip()]

    def seeds(self):
        for f in self.forests:
            yield Request(f"{SITE}/{f}/sitemap.xml", kind="sitemap", priority=10, meta={"forest": f})

    def parse(self, page: Page) -> Iterator[Record | Request]:
        if page.kind == "sitemap":
            yield from self._sitemap(page)
        elif page.kind in ("trail", "site"):
            yield from self._trail(page)

    def _sitemap(self, page: Page) -> Iterator[Request]:
        forest = page.meta["forest"]
        root = ElementTree.fromstring(page.body)
        for loc in root.iter(f"{SM}loc"):
            url = https(loc.text or "")
            if f"/{forest}/recreation/trails/" in url:
                yield Request(url, kind="trail", meta={"forest": forest})
        for loc in root.findall(f"{SM}sitemap/{SM}loc"):
            yield Request(https(loc.text or ""), kind="sitemap", priority=10, meta={"forest": forest})

    def _trail(self, page: Page) -> Iterator[Record | Request]:
        forest = page.meta["forest"]
        rec = read_rec_page(page.text, page.final_url)
        if not rec.get("name"):
            raise ValueError("no name on the page; has the layout changed?")
        slug = page.final_url.rstrip("/").rsplit("/", 1)[1]
        yield Record(page.kind, f"{forest}/{slug}", {"forest": forest, **rec})
        # Trailheads and the like: their pages say how busy a place is, in the agency's words.
        if page.kind == "trail":
            for n in rec.get("nearby", []):
                if f"/{forest}/recreation/" in n["url"] and "/recreation/trails/" not in n["url"]:
                    yield Request(n["url"], kind="site", meta={"forest": forest})


COORDS = re.compile(r"Latitude:?\s*(-?\d+(?:\.\d+)?)\s*[;,]?\s*Longitude:?\s*(-?\d+(?:\.\d+)?)", re.I)


def _next_el(node):
    n = node.next
    while n is not None and n.tag.startswith("-"):
        n = n.next
    return n


def _alert_level(a) -> str | None:
    m = re.search(r"alert_level--([\w-]+)", a.attributes.get("class") or "")
    return m.group(1) if m else None


def _after(h) -> str:
    """The words that follow a heading in its own container, a line per paragraph."""
    lines, n = [], h.next
    while n is not None and not (n.tag in ("h2", "h3")):
        if n.tag == "-text":
            lines.append(n.text())
        elif not n.tag.startswith("-"):
            lines.append(_text(n))
        n = n.next
    return "\n".join(t for t in (re.sub(r"[^\S\n]+", " ", x).strip() for l in lines for x in l.split("\n")) if t)


def _text(node) -> str:
    """A field's words, a paragraph or list item to a line, spaces tidied."""
    parts = [n.text(deep=True) for n in node.css("p, li, h3, h4")] or [node.text(deep=True)]
    return "\n".join(t for t in (re.sub(r"\s+", " ", p).strip() for p in parts) if t)


def read_rec_page(html: str, url: str) -> dict:
    """Reads a Forest Service recreation page (a trail, trailhead, campground...) into plain data.

    Keeps every Drupal field on the page under "fields", by name, so nothing is lost when a
    forest fills in fields this doesn't know about; the ones worth having on their own are
    lifted out too.
    """
    from urllib.parse import urljoin

    from selectolax.lexbor import LexborHTMLParser

    doc = LexborHTMLParser(html)
    art = doc.css_first("article") or doc.body
    out: dict = {"url": url}
    if h1 := art.css_first("h1"):
        out["name"] = h1.text(strip=True)
    if region := art.css_first(".rec-region a"):
        out["district"] = region.text(strip=True)
    if snap := art.css_first(".quick-snapshot div div"):
        out["conditions"] = re.sub(r"\s+", " ", snap.text()).strip()

    fields: dict[str, str] = {}
    for n in art.css('[class*="field--name-field-"]'):
        m = re.search(r"field--name-field-([\w-]+)", n.attributes.get("class") or "")
        if not m or m.group(1) in ("photo-gallery", "rec-office"):
            continue
        name = m.group(1).removeprefix("rec-").replace("-", "_")
        if name not in fields and (t := _text(n)):
            fields[name] = t
    out["fields"] = fields
    if "trail_number" in fields:
        out["trail_number"] = fields["trail_number"]
    if desc := art.css_first(".field--name-field-rec-description"):
        out["links"] = [{"text": re.sub(r"\s+", " ", a.text()).strip(), "url": urljoin(url, a.attributes["href"])}
                        for a in desc.css("a[href]")]

    # The trail type is a heading and a bold value in a bare div.
    for h in art.css("h3"):
        if h.text(strip=True) == "Trail Type" and (d := _next_el(h)) and (b := d.css_first("b")):
            out["trail_type"] = b.text(strip=True)

    starts = []
    if ts := art.css_first(".field--name-field-rec-trail-start"):
        for p in ts.css("p, li"):
            if p.tag == "li" and p.css_first("p"):
                continue  # its paragraphs come on their own
            t = re.sub(r"\s+", " ", p.text()).strip()
            if m := COORDS.search(t):
                if not starts:
                    starts.append({"name": None})
                starts[-1].update(lat=float(m.group(1)), lon=float(m.group(2)))
            elif t:
                starts.append({"name": t})
                if a := p.css_first("a[href]"):
                    starts[-1]["url"] = https(urljoin(url, a.attributes["href"]))
    if starts:
        out["starts"] = starts

    if st := art.css_first(".rec-status .status__heading"):
        out["status"] = st.text(strip=True)
    alerts = [{"title": a.text(strip=True), "url": https(urljoin(url, a.attributes["href"])),
               "level": _alert_level(a)}
              for a in art.css("a.wfs-alert__mini[href]")]
    if alerts:
        out["alerts"] = alerts

    # Sites put these in bare divs under a heading, outside any field.
    for h in art.css("h3"):
        head = h.text(strip=True)
        if head == "Latitude / Longitude" and (m := COORDS.search(re.sub(r"\s+", " ", h.parent.text()))):
            out["location"] = {"lat": float(m.group(1)), "lon": float(m.group(2))}
        elif head == "Elevation" and (t := _after(h)):
            out["elevation"] = t
            if m := re.match(r"([\d,]+(?:\.\d+)?)\s*(?:feet|ft)\b", t, re.I):
                out["elevation_ft"] = float(m.group(1).replace(",", ""))
    amenities = {}
    for d in art.css('div[id^="site"]'):
        if (h := d.css_first("h3")) and (t := _after(h)):
            amenities[h.text(strip=True)] = t
    if amenities:
        out["amenities"] = amenities
    if res := art.css_first("#siteReservations a[href]"):
        out["reservations"] = res.attributes["href"]
    # What the agency says about each activity here ("a popular snowshoeing destination").
    info = {}
    for h in art.css(".opportunities h3.text-primary-dark"):
        if (t := _after(h)):
            info[h.text(strip=True).removesuffix(" Info")] = t
    if info:
        out["activity_info"] = info

    for h in art.css("h2"):
        head = h.text(strip=True)
        if head in ("Nearby Recreation Sites", "Nearby Trails") and (ul := _next_el(h)) and ul.tag == "ul":
            out["nearby" if head == "Nearby Recreation Sites" else "nearby_trails"] = [
                {"name": a.text(strip=True), "url": https(urljoin(url, a.attributes["href"]))}
                for a in ul.css("a[href]")]
    out["activities"] = [a.text(strip=True) for a in art.css(".opportunity__child-items a")] or \
                        [a.text(strip=True) for a in art.css(".opportunity__parent-items a")]

    if lm := doc.css_first(".page__last-modified"):
        t = re.sub(r"\s+", " ", lm.text()).replace("Last updated", "").strip()
        try:
            from datetime import datetime
            out["updated"] = datetime.strptime(t, "%B %d, %Y").date().isoformat()
        except ValueError:
            out["updated"] = t
    return out
