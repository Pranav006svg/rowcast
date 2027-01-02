"""Puts the frames of pictures/make.ts together into the recording of the README.

Usage: python pictures/gif.py <folder with the frames> ../docs/rowcast.gif   (needs Pillow)
"""
import sys
from pathlib import Path

from PIL import Image

frames = [Image.open(path).convert("RGB") for path in sorted(Path(sys.argv[1]).glob("*.png"))]
# One palette for all of them, made from the first, a middle and the last frame, so that no colour flickers.
width, height = frames[0].size
sample = Image.new("RGB", (width, height * 3))
for place, frame in enumerate((frames[0], frames[len(frames) // 2], frames[-1])):
    sample.paste(frame, (0, height * place))
palette = sample.quantize(128, dither=Image.Dither.NONE)
frames = [frame.quantize(palette=palette, dither=Image.Dither.NONE) for frame in frames]
frames[0].save(sys.argv[2], save_all=True, append_images=frames[1:], duration=100, loop=0, optimize=True)
print(f"{len(frames)} frames, {Path(sys.argv[2]).stat().st_size:,} bytes")
