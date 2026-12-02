from __future__ import annotations

import json
from dataclasses import dataclass, field
from typing import Any, ClassVar, Iterable, Iterator
from urllib.parse import urlsplit

from .policy import Policy


@dataclass(frozen=True)
class Request:
    """A page to fetch. [kind] tells the source's parser what to expect there."""

    url: str
    kind: str = "page"
    render: bool = False
    """Draw it in a headless browser first, for pages that are built by JavaScript."""
    priority: int = 0
    """Higher goes first."""
    meta: dict[str, Any] = field(default_factory=dict)


@dataclass
class Page:
    url: str
    final_url: str
    status: int
    content_type: str
    body: bytes
    fetched_at: float
    kind: str = "page"
    meta: dict[str, Any] = field(default_factory=dict)
    from_store: bool = False
    extra: dict[str, Any] = field(default_factory=dict)
    """From the browser: "xhr" is a list of {url, status, body} for the JSON the page loaded."""

    @property
    def ok(self) -> bool:
        return 200 <= self.status < 300

    @property
    def text(self) -> str:
        return self.body.decode("utf-8", errors="replace")

    def json(self) -> Any:
        return json.loads(self.body)


@dataclass
class Record:
    """One thing a page says, e.g. a trail. [key] is unique within the source and kind, so a
    record found again replaces the old one. The store adds the source, page URL and time."""

    kind: str
    key: str
    data: dict[str, Any]


class Source:
    """One place we take data from.

    Subclasses set [name], [policy] and [hosts], list where to start in [seeds], and read each
    fetched page in [parse], yielding [Record]s for what it says and [Request]s for pages to
    fetch next. Requests for hosts outside [hosts] are dropped.
    """

    name: ClassVar[str]
    policy: ClassVar[Policy]
    hosts: ClassVar[frozenset[str]]

    def __init__(self, **options: str) -> None:
        self.options = options

    def seeds(self) -> Iterable[Request]:
        raise NotImplementedError

    def parse(self, page: Page) -> Iterator[Record | Request]:
        raise NotImplementedError

    def allows(self, url: str) -> bool:
        u = urlsplit(url)
        return u.scheme in ("http", "https") and (u.hostname or "") in self.hosts
