from ..source import Source
from .ridb import RidbDownloads
from .usfs import UsfsTrails

SOURCES: dict[str, type[Source]] = {s.name: s for s in (RidbDownloads, UsfsTrails)}
