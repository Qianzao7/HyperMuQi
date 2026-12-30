#!/bin/bash
# 构建「幕启·自定义超级壁纸容器」场景 APK（在官方「地球超级壁纸」容器基础上替换资产与播放器）。
#
# 用法: build_scene_apk.sh <scene_dir> <label> <versionName> <out_apk> [scene_key] [versionCode] [builtin_style_name]
#   scene_dir   内置样式目录（含 scene.json / preview.jpg / img/），可用 tools/make_style_from_tendies.sh 生成
#   label       应用名 & 超级壁纸列表名（写入所有 res/values*/strings.xml 的 app_name / earth_super_wallpaper_title）
#   versionName 版本名，例如 ALPHA-4.15-container
#   out_apk     输出 APK 路径
#   scene_key   构建工作目录后缀（默认 scene）
#   versionCode 版本号（默认 207000585）
#   builtin_style_name  内置样式显示名（默认同 label）
#
# 依赖（可用环境变量覆盖）：
#   BASE_PROJ       【必填】容器基础工程（apktool 反编译的小米官方「地球超级壁纸」容器工程目录）。
#                   该工程含小米版权资源与原生库，不随本仓库分发；构建过程会改写该工作副本，
#                   建议传入一份可丢弃的拷贝（脚本不会修改仓库文件）。
#   ANDROID_JAR     默认 /opt/android-sdk/android-35/android.jar
#   APKTOOL_JAR     默认 /opt/swp-tools/apktool.jar
#   SIGNER_JAR      默认 /opt/swp-tools/uber-apk-signer.jar
#   ZIPALIGN        默认 /opt/android-sdk/android-15/zipalign
#   KEYSTORE        默认 $ROOT/scene/keystore.jks；不存在时用 keytool 按 KS_ALIAS / KS_PASS 自动生成
#   KS_ALIAS        签名别名（默认 starfallscene）
#   KS_PASS         签名密码（自动生成 keystore 时必填；已存在 keystore 时未设置则不传密码参数）
# 前置：先运行 scene/player/build.sh 生成 scene/player/build/dex/classes.dex。
set -e
SCENE_DIR="${1:?scene_dir}"
LABEL="${2:?label}"
VERNAME="${3:?versionName}"
OUT_APK="${4:?out_apk}"
SCENE_KEY="${5:-scene}"
VERSIONCODE="${6:-207000585}"
BUILTIN_NAME="${7:-$LABEL}"

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TOOLS="${SWP_TOOLS:-/opt/swp-tools}"
ANDROID_JAR="${ANDROID_JAR:-/opt/android-sdk/android-35/android.jar}"
APKTOOL_JAR="${APKTOOL_JAR:-$TOOLS/apktool.jar}"
SIGNER_JAR="${SIGNER_JAR:-$TOOLS/uber-apk-signer.jar}"
KEYSTORE="${KEYSTORE:-$ROOT/scene/keystore.jks}"
KS_ALIAS="${KS_ALIAS:-starfallscene}"
KS_PASS="${KS_PASS:-}"
if [ -z "${ZIPALIGN:-}" ]; then
  for c in /opt/android-sdk/android-15/zipalign /opt/android-sdk/android-*/zipalign /opt/android-sdk/build-tools/*/zipalign "$(command -v zipalign || true)"; do
    [ -x "$c" ] && { ZIPALIGN="$c"; break; }
  done
fi

if [ -z "${BASE_PROJ:-}" ] || [ ! -d "$BASE_PROJ" ]; then
  echo "找不到容器基础工程 BASE_PROJ=${BASE_PROJ:-<未设置>}" >&2
  echo "  base_project（小米官方「地球超级壁纸」容器的 apktool 反编译工程）不随仓库分发，" >&2
  echo "  请从自己的设备/官方包自行反编译得到后，用 BASE_PROJ=<工程目录> 重新运行。" >&2
  exit 1
fi
PROJ="$BASE_PROJ"
WORK=/tmp/swp-build-$SCENE_KEY
rm -rf "$WORK" && mkdir -p "$WORK"

if [ ! -f "$KEYSTORE" ]; then
  if [ -z "$KS_PASS" ]; then
    echo "找不到签名 keystore: $KEYSTORE" >&2
    echo "  请设置 KEYSTORE=<已有keystore>，或同时设置 KS_PASS=<新密码> 让脚本自动生成。" >&2
    exit 1
  fi
  mkdir -p "$(dirname "$KEYSTORE")"
  echo "==> 生成签名 keystore: $KEYSTORE（别名 $KS_ALIAS）"
  keytool -genkeypair -keystore "$KEYSTORE" -alias "$KS_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=MuQi SuperWallpaper, OU=dev, O=MuQi, C=CN" >/dev/null 2>&1
fi

# 1) assets: 同步场景资源（图片按内容去重），并移除只被旧 EarthMrePlayer 引用的地球资源
rm -rf "$PROJ/assets/starfall"
mkdir -p "$PROJ/assets/starfall/img"
cp "$SCENE_DIR/scene.json" "$PROJ/assets/starfall/scene.json"
if [ -f "$SCENE_DIR/preview.jpg" ]; then
  cp "$SCENE_DIR/preview.jpg" "$PROJ/assets/starfall/preview.jpg"
fi
python3 - "$SCENE_DIR" "$PROJ/assets/starfall" <<'PY'
import sys, os, json, hashlib, shutil
src, dst = sys.argv[1], sys.argv[2]
scene = json.load(open(os.path.join(src, 'scene.json'), encoding='utf-8'))
seen = {}
def place(rel_img):
    if not rel_img: return rel_img
    p = os.path.join(src, rel_img)
    if not os.path.exists(p): return rel_img
    h = hashlib.sha1(open(p, 'rb').read()).hexdigest()
    ext = os.path.splitext(rel_img)[1]
    if h in seen:
        return seen[h]
    rel = 'img/' + h[:12] + ext
    shutil.copyfile(p, os.path.join(dst, rel))
    seen[h] = rel
    return rel
for layer in scene['layers']:
    if layer.get('image'):
        layer['image'] = place(layer['image'])
    fr = layer.get('frames')
    if isinstance(fr, dict) and fr.get('images'):
        fr['images'] = [place(im) for im in fr['images']]
for em in scene.get('emitters', []) or []:
    for cell in em.get('cells', []) or []:
        if cell.get('image'):
            cell['image'] = place(cell['image'])
layers = scene['layers']
n = max(1, len(layers) - 1)
for i, layer in enumerate(layers):
    f = i / float(n)
    layer.setdefault('px', round(2.5 + 7.5 * f, 2))
    layer.setdefault('py', round(3.5 + 9.0 * f, 2))
json.dump(scene, open(os.path.join(dst, 'scene.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
print('assets:', len(seen), 'unique images')
PY
if [ -d "$PROJ/assets/textures" ]; then
  mkdir -p /tmp/swp-earth/earth_assets_backup
  mv "$PROJ/assets/textures" "$PROJ/assets/models" "$PROJ/assets/materials" "$PROJ/assets/particle" /tmp/swp-earth/earth_assets_backup/ 2>/dev/null || true
fi
rm -rf "$PROJ/assets/dexopt" 2>/dev/null || true

# 2) 应用名称（所有语言的 app_name 与超级壁纸条目标题）+ 版本号
python3 - "$PROJ" "$LABEL" "$VERNAME" "$VERSIONCODE" "$BUILTIN_NAME" <<'PY'
import sys, re, glob
proj, label, vername, vcode, bname = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5]
pat = re.compile(r'(<string name="(?:app_name|earth_super_wallpaper_title)">)[^<]*(</string>)')
n = 0
for p in glob.glob(proj + '/res/values*/strings.xml'):
    s = open(p, encoding='utf-8').read()
    s2 = pat.sub(lambda m: m.group(1) + label + m.group(2), s)
    if s2 != s:
        open(p, 'w', encoding='utf-8').write(s2)
        n += 1
print('app label written to', n, 'resource files')
y = proj + '/apktool.yml'
s = open(y, encoding='utf-8').read()
s = re.sub(r'(versionName: ).*', lambda m: m.group(1) + vername, s, count=1)
s = re.sub(r'(versionCode: ).*', lambda m: m.group(1) + vcode, s, count=1)
open(y, 'w', encoding='utf-8').write(s)
import json, os
mf = os.path.join(proj, 'assets/starfall/manifest.json')
json.dump({
    "id": "builtin",
    "format": 1,
    "name": bname,
    "desc": "内置样式 · " + vername,
    "preview": "preview.jpg",
    "version": int(vcode)
}, open(mf, 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
print('builtin manifest written')
PY

# 2.2) 容器应用图标（幕启·自定义超级壁纸容器）
if [ -f "$ROOT/branding/icon_container_192.png" ]; then
  cp "$ROOT/branding/icon_container_192.png" "$PROJ/res/mipmap-xxhdpi/earth_icon.png"
  echo "container icon -> mipmap-xxhdpi/earth_icon.png"
fi

# 2.5) 注入样式管理 ContentProvider（供接入模块调用）
python3 - "$PROJ/AndroidManifest.xml" <<'PY'
import sys
p = sys.argv[1]
s = open(p, encoding='utf-8').read()
if 'com.swp.starfall.scene.styles' not in s:
    prov = '        <provider android:authorities="com.swp.starfall.scene.styles" android:exported="true" android:name="com.swp.starfall.scene.player.StyleProvider" />\n'
    idx = s.rfind('    </application>')
    assert idx > 0
    s = s[:idx] + prov + s[idx:]
    open(p, 'w', encoding='utf-8').write(s)
    print('provider injected into manifest')
else:
    print('provider already in manifest')
PY

# 3) 复制播放器 dex（classes3.dex）
cp "$ROOT/scene/player/build/dex/classes.dex" "$WORK/classes3.dex"

# 4) apktool 打包
java -jar "$APKTOOL_JAR" b "$PROJ" -o "$WORK/unsigned.apk" > "$WORK/apktool.log" 2>&1 || { tail -40 "$WORK/apktool.log"; exit 1; }

# 5) 追加 classes3.dex
python3 - "$WORK/unsigned.apk" "$WORK/classes3.dex" <<'PY'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'a', zipfile.ZIP_DEFLATED) as z:
    zi = zipfile.ZipInfo('classes3.dex')
    zi.compress_type = zipfile.ZIP_STORED
    zi.external_attr = 0o644 << 16
    z.writestr(zi, open(dex, 'rb').read())
PY

# 6) 对齐 + 签名
cp "$WORK/unsigned.apk" "$WORK/aligned.apk"
"$ZIPALIGN" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
if [ -n "$KS_PASS" ]; then
  SIGN_ARGS=(--ks "$KEYSTORE" --ksAlias "$KS_ALIAS" --ksPass "$KS_PASS" --ksKeyPass "$KS_PASS")
else
  echo "==> 未设置 KS_PASS：使用不带密码参数的签名方式（仅适用于无密码 keystore）" >&2
  SIGN_ARGS=(--ks "$KEYSTORE" --ksAlias "$KS_ALIAS")
fi
java -jar "$SIGNER_JAR" -a "$WORK/aligned.apk" "${SIGN_ARGS[@]}" --overwrite --allowResign > "$WORK/sign.log" 2>&1 || { tail -20 "$WORK/sign.log"; exit 1; }
mkdir -p "$(dirname "$OUT_APK")"
cp "$WORK/aligned.apk" "$OUT_APK"
ls -lh "$OUT_APK"
