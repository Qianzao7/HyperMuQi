#!/usr/bin/env python3
"""把 iOS .tendies（LayeredAnimation / CAPlayground CAML）解析为超级壁纸场景包。

输出目录结构：
  <out>/scene.json
  <out>/img/<layer>.<ext>

scene.json 使用 390x844 逻辑点坐标系（y 向下），播放器按屏幕宽度等比缩放。
"""
import argparse
import json
import math
import os
import plistlib
import re
import shutil
import zipfile
import xml.etree.ElementTree as ET


def fnum(a, key, default=0.0):
    v = a.get(key)
    if v is None:
        return default
    return float(v)


def parse_floats(s, n=4):
    vals = [float(x) for x in re.findall(r'-?\d+(?:\.\d+)?(?:e-?\d+)?', s or '')]
    while len(vals) < n:
        vals.append(0.0)
    return vals[:n]


def parse_transform(tf):
    """解析 CAPlayground 的 'rotate(14deg) rotate(0deg, 0, 1, 0) ...' 字符串。"""
    rot = 0.0
    scale = 1.0
    if not tf:
        return rot, scale
    for m in re.finditer(r'(rotate|scale)\(([^)]*)\)', tf):
        kind, body = m.group(1), m.group(2)
        parts = [x.strip() for x in body.split(',')]
        try:
            if kind == 'rotate' and len(parts) == 1 and parts[0].endswith('deg'):
                rot = math.radians(float(parts[0][:-3]))
            elif kind == 'scale' and len(parts) == 1:
                scale = float(parts[0])
        except ValueError:
            pass
    return rot, scale


def read_state_values(root, state_blocks):
    """返回 {state: {layerId: {prop: value}}}"""
    out = {}
    st = root.find('states')
    if st is None:
        return out
    for lk in st.findall('LKState'):
        name = lk.get('name')
        d = {}
        for el in lk.iter('LKStateSetValue'):
            tid = el.get('targetId')
            kp = el.get('keyPath')
            val = el.find('value')
            if tid is None or kp is None or val is None:
                continue
            v = val.get('value')
            try:
                v = float(v)
            except (TypeError, ValueError):
                continue
            d.setdefault(tid, {})[kp] = v
        out[name] = d
    return out


def kp_to_prop(kp):
    return {
        'position.x': 'x',
        'position.y': 'y',
        'transform.rotation.z': 'rot',
        'opacity': 'opacity',
        'bounds.size.width': 'w',
        'bounds.size.height': 'h',
    }.get(kp)


def parse_animations(layer_el):
    anims = []
    container = layer_el.find('animations')
    if container is None:
        return anims
    for am in list(container):
        if am.tag not in ('animation', 'p'):
            continue
        typ = am.get('type', '')
        if typ != 'CAKeyframeAnimation':
            continue
        kp = am.get('keyPath', '')
        try:
            duration = float(am.get('duration', '1'))
        except ValueError:
            duration = 1.0
        try:
            speed = float(am.get('speed', '1'))
        except ValueError:
            speed = 1.0
        if speed <= 0:
            speed = 1.0
        cycle = duration / speed
        autoreverses = am.get('autoreverses', '0') in ('1', 'true', 'YES')
        timing = am.get('timingFunction', 'linear')
        vals = []
        vnode = am.find('values')
        if vnode is not None:
            for ch in vnode:
                v = ch.get('value')
                if v is None:
                    continue
                if ch.tag == 'CGPoint':
                    xy = parse_floats(v, 2)
                    vals.append(xy)
                else:
                    try:
                        vals.append(float(v))
                    except ValueError:
                        pass
        if not vals:
            continue
        anims.append({
            'keyPath': kp,
            'values': vals,
            'duration': cycle,
            'autoreverse': autoreverses,
            'timing': timing,
        })
    return anims


def extract_ca_zip(z, ca_dir, prefix, out_img_dir):
    """解析一个 .ca 包（Background/Floating/Foreground），返回轻量图层列表。"""
    prefix = prefix.rstrip('/')
    caml_name = None
    for n in z.namelist():
        if n.startswith(prefix + '/') and n.endswith('main.caml') and n.count('/') == prefix.count('/') + 1:
            caml_name = n
            break
    if caml_name is None:
        return [], {}, []
    data = z.read(caml_name)
    try:
        text = data.decode('utf-8', 'replace')
        text = re.sub(r'\s+xmlns="[^"]+"', '', text)
        root = ET.fromstring(text)
    except ET.ParseError as e:
        print('  ! XML 解析失败', caml_name, e)
        return [], {}, []
    ca_root = root.find('CALayer')
    if ca_root is None:
        return [], {}, []

    states = read_state_values(ca_root, root)
    layers = []
    idx = 0
    # 深度优先，保持 sublayers 的先后顺序（先出现 = 先绘制 = 在底层）
    def walk(el):
        nonlocal idx
        for child in el.findall('sublayers/CALayer'):
            attrs = child.attrib
            lname = attrs.get('name', '')
            contents = child.find('contents/CGImage')
            img_src = contents.get('src') if contents is not None else None
            if img_src:
                idx += 1
                src_path = img_src
                if not src_path.startswith(prefix + '/'):
                    src_path = prefix + '/' + src_path.lstrip('/')
                if src_path not in z.namelist():
                    # 兼容 assets/ 相对路径
                    alt = prefix + '/assets/' + os.path.basename(img_src)
                    if alt in z.namelist():
                        src_path = alt
                    else:
                        print('  ! 缺少图片', img_src)
                        src_path = None
                if src_path:
                    ext = os.path.splitext(src_path)[1].lower() or '.png'
                    if ext == '.jpeg':
                        ext = '.jpg'
                    out_name = f'{prefix_tag}_{idx:02d}{ext}'
                    dst = os.path.join(out_img_dir, out_name)
                    with open(dst, 'wb') as f:
                        f.write(z.read(src_path))
                    bounds = parse_floats(attrs.get('bounds', '0 0 0 0'), 4)
                    pos = parse_floats(attrs.get('position', '0 0'), 2)
                    rot, scale = parse_transform(attrs.get('transform', ''))
                    layer = {
                        '_id': attrs.get('id', ''),
                        '_name': lname,
                        'image': 'img/' + out_name,
                        'w': bounds[2] if bounds[2] > 0 else bounds[0],
                        'h': bounds[3] if bounds[3] > 0 else bounds[1],
                        'x': pos[0],
                        'y': pos[1],
                        'rot': rot,
                        'scale': scale,
                        'opacity': fnum(attrs, 'opacity', 1.0),
                        '_anims': parse_animations(child),
                    }
                    layers.append(layer)
            walk(child)

    walk(ca_root)
    return layers, states, []


def build(tendies, out_dir, name, scene_id):
    SCENE_H = 844.0  # 场景逻辑坐标（y 向下）；CAML 是 Core Animation 坐标（原点左下、y 向上）
    z = zipfile.ZipFile(tendies)
    names = z.namelist()
    wp_dir = None
    for n in names:
        if n.endswith('.wallpaper/'):
            wp_dir = n
            break
    if wp_dir is None:
        raise SystemExit('未找到 .wallpaper 目录')
    plist_name = wp_dir + 'Wallpaper.plist'
    info = plistlib.loads(z.read(plist_name))
    assets = info.get('assets', {}).get('lockAndHome', {}).get('default', {})
    if not assets:
        raise SystemExit('Wallpaper.plist 中没有 lockAndHome 配置')
    bg_dir = assets.get('backgroundAnimationFileName')
    fl_dir = assets.get('floatingAnimationFileNameKey') or assets.get('floatingAnimationFileName')
    fg_dir = assets.get('foregroundAnimationFileName')
    print('type:', assets.get('type'), '| bg:', bg_dir, '| floating:', fl_dir, '| fg:', fg_dir)

    os.makedirs(os.path.join(out_dir, 'img'), exist_ok=True)
    global prefix_tag
    all_layers = []
    all_states = {}
    for tag, sub in [('bg', bg_dir), ('fl', fl_dir), ('fg', fg_dir)]:
        if not sub:
            continue
        prefix = wp_dir + sub
        prefix_tag = tag
        layers, states, _ = extract_ca_zip(z, wp_dir, prefix, os.path.join(out_dir, 'img'))
        print(f'  {tag}: {len(layers)} layers, states={list(states.keys())}')
        for sname, m in states.items():
            tgt = all_states.setdefault(sname, {})
            for lid, props in m.items():
                tgt.setdefault(lid, {}).update(props)
        all_layers.extend(layers)

    # 组装 scene.json
    out_layers = []
    for layer in all_layers:
        lid = layer['_id']
        state_props = {}
        overridden_props = set()
        for sname in ('Locked', 'Unlock', 'Sleep'):
            m = all_states.get(sname, {}).get(lid, {})
            sp = {}
            for kp, v in m.items():
                prop = kp_to_prop(kp)
                if prop:
                    # CAML y 轴向上 → 场景 y 轴向下：纵坐标镜像、旋转角取反
                    if prop == 'y':
                        v = SCENE_H - v
                    elif prop == 'rot':
                        v = -v
                    sp[prop] = round(v, 5)
                    overridden_props.add(prop)
            if sp:
                state_props[sname] = sp
        loops = []
        for anim in layer.get('_anims', []):
            kp = anim['keyPath']
            prop = kp_to_prop(kp)
            if kp == 'position':
                # 向量 position 动画拆成 x/y；若被 state 覆盖则丢弃
                continue
            if prop is None:
                continue
            if prop in overridden_props:
                continue  # iOS 行为：state 显式覆盖的属性不使用图层循环动画
            vals = anim['values']
            if prop == 'rot':
                loops.append({
                    'prop': 'rot',
                    # CA 正角为逆时针、播放器/画布正角为顺时针 → 取反
                    'values': [round(-v, 6) for v in vals],
                    'duration': round(anim['duration'], 3),
                    'autoreverse': bool(anim['autoreverse']),
                    'timing': anim['timing'],
                })
            elif prop in ('x', 'y', 'opacity', 'w', 'h'):
                base = {'x': layer['x'], 'y': layer['y'], 'opacity': layer['opacity'],
                        'w': layer['w'], 'h': layer['h']}[prop]
                # 以最接近设计基准值的帧作为基准，其余帧作为相对偏移
                baseline = min(vals, key=lambda v: abs(v - base))
                if abs(baseline - base) > 4:
                    baseline = None
                delta = [round(v - (baseline if baseline is not None else 0.0), 3) for v in vals]
                if prop == 'y':
                    delta = [-d for d in delta]  # y 轴镜像：向上偏移在场景坐标里是 y 减小
                if max(abs(d) for d in delta) < 0.01:
                    continue
                loops.append({
                    'prop': prop,
                    'values': delta,
                    'duration': round(anim['duration'], 3),
                    'autoreverse': bool(anim['autoreverse']),
                    'timing': anim['timing'],
                })
        out_layers.append({
            'id': lid,
            'name': layer['_name'],
            'image': layer['image'],
            'w': round(layer['w'], 3),
            'h': round(layer['h'], 3),
            'x': round(layer['x'], 4),
            'y': round(SCENE_H - layer['y'], 4),
            'rot': round(-layer['rot'], 6),
            'opacity': round(layer['opacity'], 4),
            'states': state_props,
            'loops': loops,
        })

    scene = {
        'id': scene_id,
        'name': name,
        'width': 390.0,
        'height': 844.0,
        'layers': out_layers,
    }
    with open(os.path.join(out_dir, 'scene.json'), 'w', encoding='utf-8') as f:
        json.dump(scene, f, ensure_ascii=False, indent=1)
    print('written', out_dir, 'layers=', len(out_layers))
    return scene


if __name__ == '__main__':
    ap = argparse.ArgumentParser()
    ap.add_argument('tendies')
    ap.add_argument('out_dir')
    ap.add_argument('--name', default='Scene')
    ap.add_argument('--id', default='scene')
    a = ap.parse_args()
    if os.path.isdir(a.out_dir):
        shutil.rmtree(os.path.join(a.out_dir, 'img'), ignore_errors=True)
    build(a.tendies, a.out_dir, a.name, a.id)
