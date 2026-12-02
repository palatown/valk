from dataclasses import dataclass


@dataclass(frozen=True)
class Policy:
    """What we may do with a source's data, and how we must fetch it.

    Every record keeps the name of the source it came from, so anything built from records can
    work out what credit to show and what terms it comes under.
    """

    license: str
    """In words, e.g. "Public domain (17 USC 105)"."""
    credit: str
    """The credit to show wherever the data is shown."""
    terms_url: str
    """Where the terms are written down."""
    may_show: bool = True
    may_change: bool = True
    may_combine: bool = True
    share_alike: bool = False
    """Whether whatever we make from it has to be shared under the same terms (ODbL, CC BY-SA)."""
    min_delay_s: float = 5.0
    """The least time between requests to one host, whatever robots.txt allows."""
    max_age_days: float = 30.0
    """A page fetched more recently than this is read from the store instead of fetched again."""
    notes: str = ""
