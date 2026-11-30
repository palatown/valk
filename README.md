# <img src="docs/icon.svg" width="36" align="top" alt=""> valk

An open, self-hostable outdoor GPS app in the spirit of Gaia GPS. Android first (Kotlin + Compose + MapLibre Native),
web later. The map is drawn on the phone from OpenStreetMap vector tiles, so it stays sharp and quick at any zoom, and
your tracks, routes and waypoints are plain GPX files in folders you can read without valk.

<p align="center"><img src="docs/demo.png" width="300" alt="The map over North Bend with hiking routes, a route's details, zooming to it, the elevation at a spot on Mount Si, switching to the USGS topo, then the NOAA precipitation forecast for today and the next three days"></p>

<sub>The demo runs on an emulator with a small library of public trails drawn from OpenStreetMap, streaming tiles from
a self-hosted tile server. Long pauses are trimmed; nothing else is sped up.</sub>

## What it does

- **Map:** OpenStreetMap from [Protomaps](https://protomaps.com), with shaded relief and contour lines that the phone
  works out from elevation data. The whole world is built in down to zoom 6; closer in, tiles stream from your own
  tile server (see `server/tiles`) or come from areas you've downloaded. USGS Topo and OpenTopoMap are there too.
- **Offline maps:** paint the areas you want on the map and pick what to keep (OpenStreetMap, USGS Topo,
  elevation). The phone cuts just those tiles out of the newest Protomaps build, with a size estimate up front.
- **Your library:** tracks, routes and waypoints as GPX files in a folder tree. Show or hide folders, tap anything for
  distance, elevation gain and loss, high and low points and notes, then rename it or move it to another folder (the
  last folder you used is offered first). Open or share a GPX file from another app and it lands in
  `Unfiled/imported`, with the map zoomed to it.
- **What's here:** tap open ground for coordinates, elevation and the precipitation there.
- **Precipitation:** NOAA's forecast by day or as totals over the next few days, and past totals.
- **Earthquakes:** USGS's real-time feed, by age and magnitude.
- **Sync out:** copy the library to a folder of your choosing, such as one a sync app watches.
- **Leaving Gaia GPS:** `tools/gaia-export` exports a Gaia account into valk's folder tree.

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
