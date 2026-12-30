#!/usr/bin/env python3
"""
把场景目录（scene.json + img/）打成可导入的样式包 zip：
    manifest.json + scene.json + preview.jpg + img/*
用法:
    make_style_pack.py <scene_dir> <id> <name> [desc] [--out out.zip] [--preview-only]
"""
import sys, os, json, math, zipfile, datetime
from PIL import Image, ImageDraw


def compose(scene_dir, state="Locked"):
    scene = json.load(open(os.path.join(scene_dir, "scene.json"), encoding="utf-8"))
    W, H = int(round(scene.get("width", 390))), int(round(scene.get("height", 844)))
    canvas = Image.new("RGBA", (W, H), (0, 0, 0, 255))
    for L in scene["layers"]:
        vals = {"x": L.get("x", 0), "y": L.get("y", 0), "rot": L.get("rot", 0),
                "w": L.get("w", 0), "h": L.get("h", 0), "opacity": L.get("opacity", 1)}
        vals.update(L.get("states", {}).get(state, {}))
        if vals["opacity"] <= 0.005:
            continue
        p = os.path.join(scene_dir, L["image"])
        if not os.path.exists(p):
            continue
        im = Image.open(p).convert("RGBA")
        w, h = int(round(vals["w"])), int(round(vals["h"]))
        if w <= 0 or h <= 0:
            continue
        im = im.resize((max(1, w), max(1, h)), Image.LANCZOS)
        ang = -math.degrees(vals["rot"])
        if abs(ang) > 0.01:
            im = im.rotate(ang, resample=Image.BICUBIC, expand=True)
        if vals["opacity"] < 1:
            a = im.split()[3].point(lambda v: int(v * vals["opacity"]))
            im.putalpha(a)
        px, py = int(round(vals["x"] - im.width / 2)), int(round(vals["y"] - im.height / 2))
        canvas.alpha_composite(im, (max(0, px), max(0, py))) if (
                px >= 0 and py >= 0 and px + im.width <= W and py + im.height <= H) \
            else canvas.paste(im, (px, py), im)
    return canvas.convert("RGB")


def make_preview(scene_dir, scale=1.5):
    im = compose(scene_dir, "Locked")
    w, h = int(im.width * scale), int(im.height * scale)
    im = im.resize((w, h), Image.LANCZOS)
    out = os.path.join(scene_dir, "preview.jpg")
    im.save(out, "JPEG", quality=88, optimize=True)
    return out


def main():
    args = sys.argv[1:]
    out_zip = None
    preview_only = False
    if "--out" in args:
        i = args.index("--out")
        out_zip = args[i + 1]
        del args[i:i + 2]
    if "--preview-only" in args:
        preview_only = True
        args.remove("--preview-only")
    if len(args) < 3:
        print(__doc__)
        sys.exit(1)
    scene_dir, sid, name = args[0], args[1], args[2]
    desc = args[3] if len(args) > 3 else ""
    if not (sid and all(c.islower() or c.isdigit() or c == "_" for c in sid) and 1 <= len(sid) <= 32):
        raise SystemExit("非法样式 id: " + sid)

    preview = make_preview(scene_dir)
    print("preview ->", preview, os.path.getsize(preview) // 1024, "KB")
    if preview_only:
        return

    scene = json.load(open(os.path.join(scene_dir, "scene.json"), encoding="utf-8"))
    manifest = {
        "id": sid,
        "format": 1,
        "name": name,
        "desc": desc,
        "preview": "preview.jpg",
        "version": 1,
        "created": datetime.date.today().isoformat(),
    }
    if not out_zip:
        out_zip = os.path.join(scene_dir, sid + ".zip")
    os.makedirs(os.path.dirname(os.path.abspath(out_zip)), exist_ok=True)

    images = set()
    for L in scene["layers"]:
        img = L.get("image")
        if img:
            images.add(img)

    with zipfile.ZipFile(out_zip, "w") as z:
        z.writestr("manifest.json", json.dumps(manifest, ensure_ascii=False, indent=1))
        z.write(os.path.join(scene_dir, "scene.json"), "scene.json", compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
        z.write(preview, "preview.jpg", compress_type=zipfile.ZIP_STORED)
        for rel in sorted(images):
            p = os.path.join(scene_dir, rel)
            if not os.path.exists(p):
                raise SystemExit("缺少图片: " + p)
            z.write(p, rel, compress_type=zipfile.ZIP_STORED)
    print("pack ->", out_zip, round(os.path.getsize(out_zip) / 1e6, 2), "MB", len(images), "images")


if __name__ == "__main__":
    main()
