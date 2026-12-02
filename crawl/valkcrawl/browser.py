from __future__ import annotations

import logging
import time

from . import USER_AGENT
from .source import Page

log = logging.getLogger("valkcrawl")

# Not needed to read a page, and the bulk of what it would download.
SKIP = {"image", "media", "font"}


class Browser:
    """A headless Chromium, for pages that are drawn by JavaScript. One page at a time.

    Besides the drawn HTML, it keeps the JSON the page fetched while loading (in
    page.extra["xhr"]), which is often the cleaner thing to read. The [Gate] paces only the
    page itself; the requests the page makes on its own are what any visitor's browser would
    make, less images, media and fonts.

    Needs the `browser` extra: `uv sync --extra browser && uv run playwright install chromium`.
    """

    def __init__(self) -> None:
        from playwright.sync_api import sync_playwright

        self._pw = sync_playwright().start()
        self._browser = self._pw.chromium.launch(headless=True)
        self._context = self._browser.new_context(user_agent=f"Mozilla/5.0 (compatible; {USER_AGENT})")
        self._context.route("**/*", lambda route: route.abort() if route.request.resource_type in SKIP
                            else route.continue_())

    def render(self, url: str, timeout_s: float = 45.0) -> Page:
        page = self._context.new_page()
        xhr: list[dict] = []

        def on_response(resp) -> None:
            if resp.request.resource_type in ("xhr", "fetch") and "json" in resp.headers.get("content-type", ""):
                try:
                    xhr.append({"url": resp.url, "status": resp.status, "body": resp.text()})
                except Exception as e:  # the body can be gone by the time we ask
                    log.debug("xhr body for %s: %s", resp.url, e)

        page.on("response", on_response)
        try:
            resp = page.goto(url, wait_until="networkidle", timeout=timeout_s * 1000)
            html = page.content()
            return Page(url, page.url, resp.status if resp else 0, "text/html; charset=utf-8",
                        html.encode("utf-8"), time.time(), extra={"xhr": xhr} if xhr else {})
        finally:
            page.close()

    def close(self) -> None:
        self._context.close()
        self._browser.close()
        self._pw.stop()
