"""Stitches timestamped emulator screenshots into an animated PNG for the README.
Usage: python apng.py <framesDir> <out.png> [cuts.json]
cuts.json (written by drive.js) is {"start": ms, "end": ms, "cuts": [[fromMs, toMs, keepMs], ...]}, relative to
the first screenshot: frames outside start..end are dropped (the app launching, the driver tidying up after), and
each cut span plays back in keepMs.
Frames are reduced to 256 colors, which keeps a map-heavy animation to a few MB; GitHub plays APNG like a GIF.
"""
import json, os, sys
from PIL import Image

src, out = sys.argv[1], sys.argv[2]
spec = json.load(open(sys.argv[3])) if len(sys.argv) > 3 else {}
start, stop, cuts = spec.get("start", 0), spec.get("end", float("inf")), spec.get("cuts", [])
MAX_HOLD, MIN_FRAME = 2200, 60  # nothing holds longer than this; shorter frames merge into the next

def playback(t):
    shift = 0
    for a, b, keep in cuts:
        if t >= b: shift += b - a - keep
        elif t > a: return a - shift + (t - a) * keep / (b - a)
    return t - shift

files = sorted((f for f in os.listdir(src) if f[:-4].isdigit() and f.endswith(".png")), key=lambda f: int(f[:-4]))
t0 = int(files[0][:-4])
frames = []  # (playback ms, image), consecutive duplicates dropped
for f in files:
    t = int(f[:-4]) - t0
    if t < start or t > stop: continue
    im = Image.open(os.path.join(src, f)).convert("RGB")
    if frames and frames[-1][1].tobytes() == im.tobytes(): continue
    frames.append((playback(t) - playback(start), im))
end = frames[-1][0] + 1500
kept = [fr for i, fr in enumerate(frames) if i == 0 or (frames[i + 1][0] if i + 1 < len(frames) else end) - fr[0] >= MIN_FRAME]
durs = [min(MAX_HOLD, max(20, round((kept[i + 1][0] if i + 1 < len(kept) else end) - t))) for i, (t, _) in enumerate(kept)]
# One shared palette for all frames, so colors don't shimmer. Flat colors that cover a patch of some frame
# (legend swatches, buttons, water) get exact entries, picked for variety so small swatches aren't crowded out by
# near-identical map shades; median cut over every frame fills the rest.
FLAT, MIN_PX, MIN_DIST = 128, 80, 14
best = {}
for _, im in kept:
    for n, c in im.getcolors(im.width * im.height):
        if n >= MIN_PX and n > best.get(c, 0): best[c] = n
flat = []
for c in sorted(best, key=best.get, reverse=True):
    if all(sum((a - b) ** 2 for a, b in zip(c, f)) >= MIN_DIST ** 2 for f in flat): flat.append(c)
    if len(flat) == FLAT: break
w, h = kept[0][1].width // 4, kept[0][1].height // 4
sample = Image.new("RGB", (w, h * len(kept)))
for k, (_, im) in enumerate(kept): sample.paste(im.resize((w, h), Image.Resampling.NEAREST), (0, h * k))
rest = sample.quantize(256 - len(flat), method=Image.Quantize.MEDIANCUT).getpalette()[: 3 * (256 - len(flat))]
pal = Image.new("P", (1, 1))
pal.putpalette([v for c in flat for v in c] + rest + [0] * (768 - 3 * len(flat) - len(rest)))
ims = [im.quantize(palette=pal, dither=Image.Dither.NONE) for _, im in kept]
ims[0].save(out, save_all=True, append_images=ims[1:], duration=durs, loop=0, optimize=True)
print(f"{len(ims)} frames, {sum(durs) / 1000:.1f} s, {os.path.getsize(out) / 1e6:.2f} MB")
