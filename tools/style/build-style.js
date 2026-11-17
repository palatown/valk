// Generates app/src/main/assets/style.json from the Protomaps basemap layers.
// The app swaps {PMTILES_URL} for the local file path at runtime.
import { writeFileSync } from "node:fs";
import { layers, namedFlavor } from "@protomaps/basemaps";

const style = {
  version: 8,
  // Online for now; bundle these into the app for full offline use later.
  glyphs: "https://protomaps.github.io/basemaps-assets/fonts/{fontstack}/{range}.pbf",
  sprite: "https://protomaps.github.io/basemaps-assets/sprites/v4/light",
  sources: {
    protomaps: {
      type: "vector",
      url: "{PMTILES_URL}",
      attribution: "© OpenStreetMap contributors, Protomaps",
    },
  },
  layers: layers("protomaps", namedFlavor("light"), { lang: "en" }),
};

const out = new URL("../../app/src/main/assets/style.json", import.meta.url);
writeFileSync(out, JSON.stringify(style));
console.log(`wrote ${style.layers.length} layers to ${out.pathname}`);
