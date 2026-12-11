#!/usr/bin/env python3
"""哈苏超清（high_pixel_mode）补 photo_mode 的滤镜/美颜特性（第 182 轮 · 滤镜与调色盘）。

背景：本机原厂 high_pixel_mode 的特性表比 photo_mode 少三样东西，缺了它们，取景框右侧原厂入口
按钮根本建不出来（mode 的 Li() 答 true 也没用），也就没有滤镜条、调色盘入口和柔光：

  1. 每个 camera_type 里的 com.oplus.camera.feature.filter（feature_filter_index）；
  2. com.oplus.camera.feature.beauty（以及 beauty_change_by_ai_scene）：入口按钮和效果面板来自
     美颜/效果这条链，缺了它按钮不建；
  3. photo_mode 有、high_pixel_mode 没有的 camera_type（本机是 18 和 49）：补一张只含上述特性的表。

做法：把 photo_mode 里这些 Feature 的**原始字节**拷过去（索引都指向共享 str_pool，不插新串），
只在目标 camera_type 缺这条特性时追加；已存在就跳过（幂等）。脚本先做整文件 round-trip 校验，
不一致就不写。

用法：
  tools/feat_add_highpixel_effects.py <payload.protobuf> [更多 payload...] [--apply]
  默认 dry-run（只打印会加什么）。
"""
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import feature_config as fc

MODE = 'high_pixel_mode'
SOURCE = 'photo_mode'
# 入口按钮/效果面板必需的这几条；顺序无关。
WANT = ('com.oplus.camera.feature.filter',
        'com.oplus.camera.feature.beauty',
        'beauty_change_by_ai_scene')


def split_map_entry(blob):
    key = None
    value = None
    for e in fc.parse(blob):
        if e['fn'] == 1:
            key = fc.varint_value(e) if e['wt'] == 0 else e['val']
        elif e['fn'] == 2 and e['wt'] == 2:
            value = e['val']
    return key, value


def join_map_entry(key, value):
    if isinstance(key, int):
        head = fc.ser([{'fn': 1, 'wt': 0, 'val': fc.enc(key)}])
    else:
        head = fc.ser([{'fn': 1, 'wt': 2, 'val': key}])
    return head + fc.ser([{'fn': 2, 'wt': 2, 'val': value}])


def feature_name(blob, pool):
    for e in fc.parse(blob):
        if e['fn'] == 1 and e['wt'] == 0:
            idx = fc.varint_value(e)
            return pool[idx] if 0 <= idx < len(pool) else '?'
    return '?'


def source_features(f2, pool):
    """photo_mode: [{ct: [Feature 原始字节]}]"""
    out = {}
    for entry in fc.parse(f2):
        if entry['fn'] != 1 or entry['wt'] != 2:
            continue
        name, table = split_map_entry(entry['val'])
        if name.decode('utf-8') != SOURCE:
            continue
        for ce in fc.parse(table):
            if ce['fn'] != 1 or ce['wt'] != 2:
                continue
            ct, ctab = split_map_entry(ce['val'])
            out[ct] = [e['val'] for e in fc.parse(ctab) if e['fn'] == 1 and e['wt'] == 2]
    return out


def patch(path, apply_changes):
    data = open(path, 'rb').read()
    top = fc.parse(data)
    if fc.ser(top) != data:
        raise RuntimeError(path + ': round-trip 不一致，停止')
    pool = [e['val'].decode('utf-8', 'replace') for e in top if e['fn'] == 1]
    f2_idx = next(i for i, e in enumerate(top) if e['fn'] == 2)
    f2 = top[f2_idx]['val']
    src = source_features(f2, pool)
    wanted = {ct: [f for f in feats if feature_name(f, pool) in WANT] for ct, feats in src.items()}

    print('##', path)
    added = 0
    new_f2 = b''
    for entry in fc.parse(f2):
        if entry['fn'] != 1 or entry['wt'] != 2:
            new_f2 += fc.ser([entry])
            continue
        name, table = split_map_entry(entry['val'])
        if name.decode('utf-8') != MODE:
            new_f2 += fc.ser([entry])
            continue
        out_table = b''
        seen = set()
        for ce in fc.parse(table):
            if ce['fn'] != 1 or ce['wt'] != 2:
                out_table += fc.ser([ce])
                continue
            ct, ctab = split_map_entry(ce['val'])
            have = {feature_name(e['val'], pool) for e in fc.parse(ctab) if e['fn'] == 1 and e['wt'] == 2}
            extra = [f for f in wanted.get(ct, []) if feature_name(f, pool) not in have]
            for f in extra:
                ctab += fc.ser([{'fn': 1, 'wt': 2, 'val': f}])
                added += 1
                print('   ct%-3d + %s' % (ct, feature_name(f, pool)))
            seen.add(ct)
            out_table += fc.ser([{'fn': 1, 'wt': 2, 'val': join_map_entry(ct, ctab)}])
        for ct, feats in sorted(wanted.items()):
            if ct in seen or not feats:
                continue
            ctab = b''.join(fc.ser([{'fn': 1, 'wt': 2, 'val': f}]) for f in feats)
            out_table += fc.ser([{'fn': 1, 'wt': 2, 'val': join_map_entry(ct, ctab)}])
            for f in feats:
                added += 1
                print('   ct%-3d NEW + %s' % (ct, feature_name(f, pool)))
        new_f2 += fc.ser([{'fn': 1, 'wt': 2, 'val': join_map_entry(name, out_table)}])
    top[f2_idx]['val'] = new_f2
    out = fc.ser(top)
    print('   %d 处新增，%d B -> %d B' % (added, len(data), len(out)))
    if apply_changes and added:
        open(path, 'wb').write(out)
        print('   已写回')
    return added


def main():
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    apply_changes = '--apply' in sys.argv
    if not args:
        print(__doc__)
        return 2
    total = 0
    for path in args:
        total += patch(path, apply_changes)
    print('总计 %d 处%s' % (total, '' if apply_changes else '（dry-run，加 --apply 写回）'))
    return 0


if __name__ == '__main__':
    sys.exit(main())
