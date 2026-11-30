# valk

An open, self-hostable outdoor GPS app in the spirit of Gaia GPS. Android first (Kotlin + Compose + MapLibre Native), web later.

## Map data

The OpenStreetMap base map has two parts:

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

## License

valk is released under the [MIT License](LICENSE).

It bundles and uses work by others, under their own licenses:

- **Map data**: © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), under the Open Database License, through [Protomaps](https://protomaps.com) builds. This covers the world map, offline areas, streamed tiles and the test tiles in `app/src/test/resources`.
- **Map style** (`app/src/main/assets/style.json`): generated from [@protomaps/basemaps](https://github.com/protomaps/basemaps), BSD 3-Clause; see `app/src/main/assets/style.LICENSE.md`.
- **Fonts** (`app/src/main/assets/fonts`): Noto Sans, SIL Open Font License 1.1; see `fonts/OFL.txt`.
- **Icons** (`app/src/main/assets/sprites`): from [protomaps/basemaps-assets](https://github.com/protomaps/basemaps-assets), derived from Mapzen's MIT-licensed [tangrams/icons](https://github.com/tangrams/icons); see `sprites/LICENSE.md`.

Layers the app loads online (USGS, NOAA, OpenTopoMap, terrain tiles from the AWS Open Data registry) aren't part of this repository; the app credits each one on its About screen.
