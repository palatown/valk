# valkcrawl

Polite crawlers for open trail and route data: the groundwork for valk's own database of hikes.

We only take data that its owners let anyone reuse: public domain, or open licences whose terms we
keep. Where a source offers a ready-made export or dataset, we download that and don't crawl.
Every record keeps the source it came from, and each source carries a `Policy` with its licence,
the credit to show and whether what we build from it must be shared alike.

## Being a good guest

- **robots.txt**, read as [RFC 9309](https://www.rfc-editor.org/rfc/rfc9309) says, under the agent
  name `valk-crawler`: a 4xx means no rules, a 5xx or no answer means stay out. It's kept for a day.
- **One request at a time per host**, spaced by the larger of the source's own delay (5 s unless
  the source says otherwise) and robots.txt's `Crawl-delay` / `Request-rate`.
- **Backing off:** a 429 or 5xx is retried after `Retry-After`, or 30 s, 2 min and 8 min, and the
  host's delay doubles each time, up to tenfold. A host that asks for more than an hour, or fails
  five times in a row, is left alone for the rest of the run.
- **Fetch once:** every response is kept. A page younger than the source's max age (30 days
  unless the source says otherwise) is read from the store; an older one is asked for with
  `If-None-Match` / `If-Modified-Since`, so an unchanged page costs the host almost nothing.
- **An honest User-Agent:** `valk-crawler/<version> (+https://github.com/palatown/valk/tree/main/crawl)`.
- **A headless browser only when a page needs one**, and without images, media or fonts.

## Use

Needs [uv](https://docs.astral.sh/uv/).

```sh
cd crawl
uv sync
uv run valkcrawl sources                     # the sources and their terms
uv run valkcrawl run usfs --max 50 -v        # crawl, picking up where the last run stopped
uv run valkcrawl run usfs -o forests=r06/mbs,r06/okanogan-wenatchee
uv run valkcrawl status usfs                 # queued, done, failed
uv run valkcrawl records usfs --kind trail   # JSON lines
uv run valkcrawl reparse usfs                # read every kept page again with the current parser
uv run pytest
```

For sources whose pages are drawn by JavaScript:

```sh
uv sync --extra browser
uv run playwright install chromium
```

The crawl is kept in `data/crawl` at the top of the repo (not checked in), or wherever `--data` or
`VALKCRAWL_DATA` says. `warc/` holds every response as it came, in standard WARC files (1 GiB
each; an unchanged page isn't written twice), so any WARC tool can read them. `crawl.sqlite`
holds the queue, what was fetched when and where it sits in the WARC files, the records and
robots.txt files. Keep it on a local disk: SQLite's write-ahead log doesn't work over a network
share.

## Parts

| | |
|---|---|
| `policy.py` | `Policy`: a source's licence, credit, share-alike, and how gently to fetch from it |
| `source.py` | `Source`: where to start (`seeds`), which hosts are its own, how to read a page (`parse`) into `Record`s and further `Request`s |
| `fetch.py` | `Gate` (robots.txt and pacing per host) and `Fetcher` (HTTP, retries, the store as a cache) |
| `browser.py` | Headless Chromium through Playwright; also keeps the JSON a page loads |
| `crawler.py` | Runs a source from its queue; `reparse` reads the store again without fetching |
| `store.py` | SQLite and the WARC files |
| `sources/` | One file per source |

To add a source: subclass `Source`, give it a `Policy` from its published terms (link them in
`terms_url`), and register it in `sources/__init__.py`. Write the parser against kept pages with
`reparse`, and add a test with a small saved page if its terms allow.

## Sources

- **`usfs`**: Forest Service trail pages, a forest at a time, found through each forest's
  sitemap (`/r06/mbs/sitemap.xml`); trailheads and other sites they link to come along. Trails
  give their number, type, starting points, directions, rules, permits and activities; sites
  add a location, elevation, amenities, open or closed, alerts and the trails nearby, which is
  where most trails get a place on the map. Public domain; the site asks for credit. Photos can
  carry their own terms, so only text and facts are kept.
- **`ridb`**: lists what Recreation.gov's download page offers (it's drawn by JavaScript). The
  files themselves are ready-made datasets, downloaded as they are, not crawled. Its robots.txt
  keeps crawlers out of `/api`, which is for use with a key.
