#!/usr/bin/env bash
# 把 iOS .tendies 素材包一键转成可导入的样式包 zip
# 用法: make_style_from_tendies.sh <input.tendies> <style_id> <名称> [描述] [输出.zip]
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
IN="${1:?input .tendies}"
ID="${2:?style_id (a-z0-9_)}"
NAME="${3:?名称}"
DESC="${4:-}"
OUT="${5:-$HERE/../dist/stylepacks/$ID.zip}"
WORK="/tmp/swp-style-$ID"
rm -rf "$WORK"
python3 "$HERE/build_ios_scene.py" "$IN" "$WORK" --name "$NAME" --id "$ID"
python3 "$HERE/make_style_pack.py" "$WORK" "$ID" "$NAME" "$DESC" --out "$OUT"
