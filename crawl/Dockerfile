# valkcrawl in a container. The crawl lives in /data (mount a volume there).
#
#   docker build -t valkcrawl .                         # plain HTTP sources
#   docker build -t valkcrawl --build-arg BROWSER=1 .   # with headless Chromium too
#   docker run --rm -v /some/dir:/data valkcrawl run usfs -o forests=r06/mbs
FROM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016

COPY --from=ghcr.io/astral-sh/uv:0.13@sha256:9a080616fc96583cc7014041433121eec66b0e00d255a25b4d9ba81397716fbb /uv /usr/local/bin/uv
ENV UV_COMPILE_BYTECODE=1 UV_LINK_MODE=copy UV_PROJECT_ENVIRONMENT=/opt/venv \
    PATH=/opt/venv/bin:$PATH VALKCRAWL_DATA=/data PLAYWRIGHT_BROWSERS_PATH=/opt/browsers

WORKDIR /app
COPY pyproject.toml uv.lock README.md ./
COPY valkcrawl ./valkcrawl

ARG BROWSER=0
RUN if [ "$BROWSER" = "1" ]; then \
      uv sync --frozen --no-dev --extra browser && playwright install --with-deps chromium; \
    else \
      uv sync --frozen --no-dev; \
    fi

RUN useradd --uid 1000 --create-home crawl
USER crawl
VOLUME /data
ENTRYPOINT ["valkcrawl"]
CMD ["--help"]
