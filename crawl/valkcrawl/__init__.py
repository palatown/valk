"""Polite crawlers for open trail and route data.

The parts: a [Source] says where to start, what it may fetch and how to read each page, and
carries the [Policy] its data comes under. The [Fetcher] fetches politely and keeps every
response; the [Crawler] runs a source; the [Store] keeps the queue, the responses and the
records. See README.md.
"""

__version__ = "0.1.0"

USER_AGENT = f"valk-crawler/{__version__} (+https://github.com/palatown/valk/tree/main/crawl)"
