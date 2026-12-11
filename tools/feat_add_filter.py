#!/usr/bin/env python3
"""实验：给 professional_mode 的指定 camera_type 补上 photo_mode 里那条 filter 特性。

背景（第 60 轮）：大师模式（professional）里点右上角入口按钮能打开原厂新版效果栏，
但「滤镜」这一格用不了——swipe 手势的日志是 `open: presenter unknown`，
即相机进程里根本没有 FilterPresenter（gg.p）实例。查 camera_unit_feature_config.protobuf：
professional_mode 只有 camera_type 49 带 `com.oplus.camera.feature.filter`，
而 professional_case.preview = var_camera（= camera_type 0），ct 0 的特性表里没有 filter。

所以把 photo_mode/ct49 的那条 filter Feature 二进制原样追加到 professional_mode/ct0（以及可选的
86/40/48/87），看 FilterPresenter 会不会被建出来。

用法：
  tools/feat_add_filter.py <输入.protobuf> <输出.protobuf> [camera_type ...]
默认 camera types = 0
"""
import sys
import os

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import feature_config as fc

FILTER = 'com.oplus.camera.feature.filter'


def feature_name(entry, pool):
    idx = {}
    for e in fc.parse(entry['val']):
        idx[e['fn']] = fc.varint_value(e)
    return pool.get(idx.get(1), '?')


def find_filter_feature(pool):
    """从任意 mode/ct 里取一条 filter Feature 的原始字节（索引指向共享 str_pool，可直接复用）。"""
    return None, None


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    src, dst = sys.argv[1], sys.argv[2]
    types = [int(x) for x in sys.argv[3:]] or [0]

    data = open(src, 'rb').read()
    top = fc.parse(data)
    pool = {i: e['val'].decode('utf-8', 'replace')
            for i, e in enumerate([e for e in top if e['fn'] == 1])}
    f2_idx = next(i for i, e in enumerate(top) if e['fn'] == 2)
    f2 = top[f2_idx]['val']

    modes = fc.map_entries(f2)
    mode_map = dict(modes)

    # 1) 找到 filter Feature 的原始字节
    photo = mode_map[b'photo_mode']
    photo_cts = dict(fc.map_entries(photo))
    template = None
    for ct, blob in photo_cts.items():
        for e in fc.parse(blob):
            if e['fn'] != 1:
                continue
            if feature_name(e, pool) == FILTER:
                template = e['val']
                break
        if template:
            print('template filter Feature from photo_mode ct=%s: %d bytes' % (ct, len(template)))
            break
    if template is None:
        print('photo_mode 里找不到 filter 特性', file=sys.stderr)
        return 1

    # 2) 给 professional_mode 的目标 camera_type 追加
    prof = mode_map[b'professional_mode']
    prof_cts = fc.map_entries(prof)
    changed = 0
    new_cts = []
    for ct, blob in prof_cts:
        if ct in types:
            feats = [e for e in fc.parse(blob) if e['fn'] == 1]
            names = [feature_name(e, pool) for e in feats]
            if FILTER in names:
                print('professional_mode ct=%s 已有 filter，跳过' % ct)
            else:
                blob = blob + fc.ser([{'fn': 1, 'wt': 2, 'val': template}])
                print('professional_mode ct=%s: %d -> %d 条特性' % (ct, len(feats), len(feats) + 1))
                changed += 1
        new_cts.append((ct, blob))

    def map_bytes(pairs):
        out = b''
        for k, v in pairs:
            if isinstance(k, int):
                key = fc.ser([{'fn': 1, 'wt': 0, 'val': fc.enc(k)}])
            else:
                key = fc.ser([{'fn': 1, 'wt': 2, 'val': k}])
            val = fc.ser([{'fn': 2, 'wt': 2, 'val': v}])
            out += fc.ser([{'fn': 1, 'wt': 2, 'val': key + val}])
        return out

    new_prof = map_bytes(new_cts)
    new_modes = [(k, new_prof if k == b'professional_mode' else v) for k, v in modes]
    new_f2 = map_bytes(new_modes)

    top[f2_idx] = dict(top[f2_idx], val=new_f2)
    out = fc.ser(top)
    open(dst, 'wb').write(out)
    print('%s -> %s  (%d -> %d bytes, 改了 %d 个 camera_type)'
          % (src, dst, len(data), len(out), changed))
    return 0


if __name__ == '__main__':
    sys.exit(main())
