# valk

An open, self-hostable outdoor GPS app in the spirit of Gaia GPS. Android first (Kotlin + Compose + MapLibre Native), web later.

## Map data

The app reads one PMTiles file from its external files folder. To cut a Washington extract from the Protomaps daily planet build:

```sh
tools/bin/pmtiles.exe extract https://build.protomaps.com/YYYYMMDD.pmtiles washington.pmtiles \
  --bbox=-124.85,45.54,-116.91,49.01 --maxzoom=15
adb push washington.pmtiles /sdcard/Android/data/com.dirkraft.valk/files/maps/washington.pmtiles
```

`pmtiles.exe` comes from https://github.com/protomaps/go-pmtiles/releases (not checked in).

## Map style

`tools/style` generates `app/src/main/assets/style.json` from `@protomaps/basemaps`:

```sh
cd tools/style && npm install && npm run build
```

Glyphs and sprites still load from protomaps.github.io; they need bundling for full offline use.
