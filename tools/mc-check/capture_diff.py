"""Compare two screenshots for mc-check's captureDiff step (needs Pillow).

usage: capture_diff.py A B [--region X Y W H] [--threshold N]

A pixel counts as changed when any colour channel differs by more than THRESHOLD (default 16). The region is in
image pixels and is clipped to the image; without it the whole image is compared. Prints one JSON object:
{"width", "height", "region": [x, y, w, h], "changed", "total", "fraction"}. Exit 0 on success, 2 on bad input
(missing file, Pillow missing, different image sizes, empty region); the reason goes to stderr.
"""
import argparse
import json
import sys


def main(argv):
    ap = argparse.ArgumentParser()
    ap.add_argument("a")
    ap.add_argument("b")
    ap.add_argument("--region", nargs=4, type=int, metavar=("X", "Y", "W", "H"))
    ap.add_argument("--threshold", type=int, default=16)
    args = ap.parse_args(argv)
    try:
        from PIL import Image, ImageChops
    except ImportError:
        print("Pillow is not installed (pip install pillow)", file=sys.stderr)
        return 2
    try:
        with Image.open(args.a) as ia, Image.open(args.b) as ib:
            a, b = ia.convert("RGB"), ib.convert("RGB")
    except OSError as error:
        print(f"cannot read an image: {error}", file=sys.stderr)
        return 2
    if a.size != b.size:
        print(f"the images differ in size: {a.size[0]}x{a.size[1]} vs {b.size[0]}x{b.size[1]}", file=sys.stderr)
        return 2
    width, height = a.size
    x, y, w, h = args.region if args.region else (0, 0, width, height)
    x0, y0, x1, y1 = max(0, x), max(0, y), min(width, x + w), min(height, y + h)
    if x1 <= x0 or y1 <= y0:
        print(f"the region [{x}, {y}, {w}, {h}] is empty inside the {width}x{height} image", file=sys.stderr)
        return 2
    box = (x0, y0, x1, y1)
    diff = ImageChops.difference(a.crop(box), b.crop(box))
    r, g, bl = diff.split()
    peak = ImageChops.lighter(ImageChops.lighter(r, g), bl)
    mask = peak.point(lambda v: 255 if v > args.threshold else 0)
    changed = mask.histogram()[255]
    total = (x1 - x0) * (y1 - y0)
    print(json.dumps({"width": width, "height": height, "region": [x0, y0, x1 - x0, y1 - y0],
                      "changed": changed, "total": total, "fraction": changed / total}))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
