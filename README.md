# valk

An open, self-hostable outdoor GPS app in the spirit of Gaia GPS. Android first (Kotlin + Compose + MapLibre Native), web later.

## Map data

The Streets & trails base map has two parts:

- **The world at zooms 0-6**, built into the app as `app/src/main/assets/world.pmtiles` (45 MB, not checked in). Cut it from a Protomaps daily build:

  ```sh
  tools/bin/pmtiles.exe extract https://build.protomaps.com/YYYYMMDD.pmtiles app/src/main/assets/world.pmtiles --maxzoom=6
  ```

- **Offline areas at zooms 7-15**, which the user paints in the app (Map layers > Offline maps). The phone cuts just those tiles out of the newest Protomaps build with byte-range requests and keeps them in an MBTiles database.

`pmtiles.exe` comes from https://github.com/protomaps/go-pmtiles/releases (not checked in).

## Map style

`tools/style` generates `app/src/main/assets/style.json` from `@protomaps/basemaps`:

```sh
cd tools/style && npm install && npm run build
```

Fonts (Latin, Greek and Cyrillic ranges) and icons are bundled under `app/src/main/assets/fonts` and `sprites`, from https://github.com/protomaps/basemaps-assets; other scripts' glyphs load from there as needed.
