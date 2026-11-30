# Tile server

Self-hosted OpenStreetMap vector tiles for valk: the [Protomaps](https://protomaps.com) planet build as
a single PMTiles file, served with [go-pmtiles](https://github.com/protomaps/go-pmtiles) behind nginx.
It runs in rootless Docker on a small always-on Linux box (a Raspberry Pi 5 with a USB disk works),
reachable only over Tailscale.

## What it serves

| Path | What | Used by |
|---|---|---|
| `/planet/{z}/{x}/{y}.mvt` | Vector tiles, zoom 0-15 (`Cache-Control: public, max-age=86400`) | Map streaming |
| `/planet.json` | TileJSON | Map style / clients |
| `/files/planet.pmtiles` | The raw archive, single `Range: bytes=a-b` requests only | Offline-area downloads |

Only GET and HEAD are allowed. Nothing else under `/files/` is served.

The app reads `<server>/planet/{z}/{x}/{y}.mvt`. The server base URL goes in valk's gitignored
`local.properties`:

```
valk.tileServer=https://<host>.<tailnet>.ts.net:8444
```

## Layout

- `pmtiles`: `go-pmtiles serve` over the data folder. Not published.
- `web`: unprivileged nginx. It serves the raw file and proxies everything else to `pmtiles`. It's the
  only published port, on `127.0.0.1` only.
- `tailscale serve` provides HTTPS on the tailnet name and forwards to that localhost port. Nothing
  listens on the LAN or the internet.
- Both containers: read-only root filesystem, read-only data mount, all capabilities dropped,
  `no-new-privileges`, images pinned by digest.
- `tiles.service` is a systemd user unit that starts the stack at boot, once the data is present.

## Setup from scratch

Needs: rootless Docker with Compose, `curl`, `openssl`, Tailscale, about 150 GB free.

1. Copy `.env.example` to `.env` and fill it in (`PUBLIC_URL`, `TILES_DIR`, optional `DATA_MOUNT`, `PORT`).
2. Download and verify the planet: `./fetch.sh`. It downloads to `planet.pmtiles.part` in a single
   resumable stream (run it again to resume), checks size and MD5, then makes the file read-only and
   renames it to `planet.pmtiles`. To change builds, update `BUILD`, `SIZE` and `MD5` (in `.env` or the
   script) from <https://build-metadata.protomaps.dev/builds.json>. Daily builds are deleted after about
   a week, so download soon after picking one. Please keep it to one stream.
3. Start it: copy `tiles.service` to `~/.config/systemd/user/`, set its two paths, then
   `systemctl --user daemon-reload && systemctl --user enable --now tiles`. For it to start at boot,
   enable lingering once: `sudo loginctl enable-linger <user>`.
   The web container listens on all interfaces at `PORT`, so clients can use the bare host name
   (`http://<host>:8090`): it resolves on the home network through the router's DNS and away from
   home through Tailscale MagicDNS, so the same address works with or without Tailscale running.
4. Optionally, also give it HTTPS on the tailnet (root, once; persists across reboots):
   `sudo tailscale serve --bg --https=8444 http://127.0.0.1:8090`.
   To undo: `sudo tailscale serve --https=8444 off`.

Serve the raw file through nginx, not `tailscale serve`'s own file option: `tailscaled` usually runs as
root, so it shouldn't open files that the unprivileged user can replace.

## Checks

```
B=https://<host>.<tailnet>.ts.net:8444
curl -sI $B/planet/10/163/357.mvt                        # 200, Cache-Control set
curl -s  $B/planet.json                                  # tiles template, zooms 0-15
curl -s -r 0-126 -o /dev/null -w '%{http_code} %{size_download}\n' $B/files/planet.pmtiles   # 206 127
curl -s -r 0-6 $B/files/planet.pmtiles                   # PMTiles
```

## Notes

- Data lives outside the repo. No map data, `.env`, keys or certs in git.
- Container users map to subordinate UIDs on the host. The data is mounted read-only, so ownership of
  `planet.pmtiles` stays with the host user.
- Don't refresh to newer builds automatically; update deliberately.
