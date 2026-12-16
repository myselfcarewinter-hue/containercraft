"""Developer tool: packs the PNGs from MakeIcon.java into packaging/containercraft.ico (Windows icon).

usage: python packaging/make-icon.py PNG_DIR
"""
import sys
from pathlib import Path
from PIL import Image

src = Path(sys.argv[1])
sizes = [16, 24, 32, 48, 64, 128, 256]
images = [Image.open(src / f"app-icon-{s}.png").convert("RGBA") for s in sizes]
out = Path(__file__).resolve().parent / "containercraft.ico"
images[-1].save(out, format="ICO", sizes=[(s, s) for s in sizes], append_images=images[:-1])
print(f"written {out}")
