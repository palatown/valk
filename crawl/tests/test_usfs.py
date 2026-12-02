from pathlib import Path

from valkcrawl.source import Page, Record, Request
from valkcrawl.sources.usfs import UsfsTrails

FIXTURES = Path(__file__).parent / "fixtures"
URL = "https://www.fs.usda.gov/r06/mbs/recreation/trails/green-mountain-trail-782"


def page(kind, body, url=URL, meta=None):
    return Page(url, url, 200, "text/html", body, 0.0, kind=kind, meta=meta or {"forest": "r06/mbs"})


def test_sitemap_queues_the_forests_trails():
    xml = b"""<?xml version="1.0" encoding="UTF-8"?>
<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
  <url><loc>http://www.fs.usda.gov/r06/mbs/alerts</loc></url>
  <url><loc>http://www.fs.usda.gov/r06/mbs/recreation/trails/green-mountain-trail-782</loc></url>
  <url><loc>http://www.fs.usda.gov/r06/okawen/recreation/trails/other</loc></url>
</urlset>"""
    out = list(UsfsTrails().parse(page("sitemap", xml, "https://www.fs.usda.gov/r06/mbs/sitemap.xml")))
    assert out == [Request(URL, kind="trail", meta={"forest": "r06/mbs"})]


def test_reads_a_trail_page():
    out = list(UsfsTrails().parse(page("trail", (FIXTURES / "usfs-green-mountain-trail-782.html").read_bytes())))
    rec = next(o for o in out if isinstance(o, Record))
    d = rec.data
    assert rec.key == "r06/mbs/green-mountain-trail-782"
    assert d["name"] == "Green Mountain Trail 782"
    assert d["district"] == "Darrington Ranger District"
    assert d["trail_number"] == "782"
    assert d["trail_type"] == "Standard/Terra Trail"
    assert d["starts"] == [{"name": "Green Mountain Trailhead", "lat": 48.26804, "lon": -121.2387}]
    assert d["activities"] == ["Day Hikes", "Backpacking"]
    assert d["updated"] == "2026-09-02"
    assert d["fields"]["description"].startswith("Climb through old-growth timber")
    assert "Green Mountain Lookout" in d["fields"]["description"]  # words inside links are kept
    assert {"text": "Green Mountain Trail Recreation Opportunity Guide",
            "url": "https://www.fs.usda.gov/media/264205"} in d["links"]
    # Nearby sites in the same forest are queued, other trails aren't.
    queued = [o.url for o in out if isinstance(o, Request)]
    assert "https://www.fs.usda.gov/r06/mbs/recreation/green-mountain-lookout" in queued
    assert all(o.kind == "site" for o in out if isinstance(o, Request))
