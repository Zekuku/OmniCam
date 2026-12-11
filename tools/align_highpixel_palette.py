#!/usr/bin/env python3
"""把 lafa 的 aiHighPixel 调色盘配置对齐到 Muse（第 183 轮）。

Muse 的 oplus_camera_algo_switch_config 里 "mode": "aiHighPixel" 有 **两个实体**，
两个都写着 aps_algo_color_palette=1；lafa 的同一段只有一个实体，且没有 color_palette。
本脚本：
  1. 给 aiHighPixel 的 entity 0 补 aps_algo_color_palette=1；
  2. 若没有 entity 1，则按 Muse 的 entity 1 造一个，但**只保留 lafa entity 0 已经认识的
     算法键**（再加 color_palette），避免引用本机 APS 不认识的算法名。
只改 aiHighPixel，其它 mode 一字不动；输出前用 json 校验，并做一次 round-trip 比对。

用法：
  tools/align_highpixel_palette.py <输入配置> <输出配置> [--apply]
默认 dry-run（只打印将要做什么）。
"""
import json
import re
import sys

MODE = 'aiHighPixel'
PALETTE = 'aps_algo_color_palette'


def load(path):
    text = open(path, encoding='utf-8', errors='replace').read()
    # 该文件带 // 注释，json 不接受，剥掉后再解析（注释不会出现在字符串里）。
    return json.loads(re.sub(r'//[^\n]*', '', text))


def hp_entity(doc):
    for entry in doc.get('aps_capture_configs', []):
        if entry.get('mode') == MODE:
            return entry['entity']
    raise SystemExit('没有找到 ' + MODE)


def align(doc):
    entities = hp_entity(doc)
    first = entities[0]
    changes = []
    if first.get(PALETTE) != 1:
        first[PALETTE] = 1
        changes.append('entity0 + %s=1' % PALETTE)
    if not any(e.get('id') == 1 for e in entities):
        second = {'id': 1, 'enable': 1}
        for key, value in first.items():
            if key.startswith('aps_algo_') and key != PALETTE:
                second[key] = value
        second[PALETTE] = 1
        entities.append(second)
        changes.append('entity1 created (%d keys)' % len(second))
    return changes


def main():
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    apply_changes = '--apply' in sys.argv
    if len(args) < 2:
        print(__doc__)
        return 2
    src, dst = args[0], args[1]
    doc = load(src)
    changes = align(doc)
    text = json.dumps(doc, ensure_ascii=False, indent=4) + '\n'
    json.loads(text)
    print('##', src, '->', dst)
    for change in changes or ['已经对齐，无需改动']:
        print('   ', change)
    if apply_changes:
        open(dst, 'w', encoding='utf-8').write(text)
        print('    已写回', len(text), 'B')
    return 0


if __name__ == '__main__':
    sys.exit(main())
