#!/usr/bin/env python3
"""哈苏超清 200MP 的人脸条件：生成去掉该条件的决策文件副本（第 182 轮）。

本机（RMX5200 / 相机 7.006.120）的 200MP 分支是 multiAlgo 里的
  ALGO_HYBRIDRAW_MASTER_HQRAW_200M
条件（AND）：logicCameraId == 4；paramsHolder->high_pixel_200mp_enable；captureMode ==
APS_CAPMODE_AI_HIGH_PIXEL 且 zoomRatio < 1.01；**oplusMeta->com.qti.stats_control.aec_face_num <= 0**；
fwkLuxIdx / currentdrcGain / currentdarkBoostGain 三个阈值。

参考机（PMA110）的门是 isBigFaceScene == true（有大人脸才走真 200M），本机这条是
aec_face_num <= 0（要求零人脸）。两边方向相反，所以脚本按「算子 + 字段名」找那一条并删掉，
不假设方向；找不到就报错，不静默产出半成品。

用法：
  tools/patch_200m_face.py <stock决策文件.json> <输出目录>
  → <输出目录>/oplus_camera_preview_decision_config.json
默认节点 ALGO_HYBRIDRAW_MASTER_HQRAW_200M，字段 aec_face_num；可用 --node / --field 覆盖。
"""
import argparse
import json
import os
import sys

DEFAULT_NODE = 'ALGO_HYBRIDRAW_MASTER_HQRAW_200M'
DEFAULT_FIELD = 'aec_face_num'
OUT_NAME = 'oplus_camera_preview_decision_config.json'


def term_field(value):
    """条件项的字段名：condition 项是 [字段, 值] 的数组。"""
    if isinstance(value, list) and value and isinstance(value[0], str):
        return value[0]
    return None


def drop_term(group, field, removed):
    """在条件树里删掉字段名含 field 的那一项；返回是否删到。"""
    for key, value in list(group.items()):
        if term_field(value) and field in term_field(value):
            base = key.rstrip('0123456789')
            index = int(key[len(base):] or 0)
            if f'{base}{index + 1}' in group:
                raise RuntimeError(f'{field}: 条件项 {key} 不是这一组算子的最后一个，拒绝删')
            del group[key]
            removed.append(field)
            return True
        if isinstance(value, dict) and drop_term(value, field, removed):
            return True
    return False


def patch(tree, node, field):
    removed = []
    nodes = tree.get('multiAlgo', {}).get('algo', [])
    targets = [n for n in nodes if n.get('mode') == node]
    if len(targets) != 1:
        raise RuntimeError(f'{node}: 命中 {len(targets)} 个节点，期望 1')
    condition = targets[0].get('condition')
    if not isinstance(condition, dict):
        raise RuntimeError(f'{node}: 没有 condition')
    if not drop_term(condition, field, removed):
        raise RuntimeError(f'{node}: 条件里找不到 {field}')
    return removed


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('source', help='原厂（或当前生效）决策文件，明文 JSON')
    parser.add_argument('outdir', help='输出目录')
    parser.add_argument('--node', default=DEFAULT_NODE)
    parser.add_argument('--field', default=DEFAULT_FIELD)
    args = parser.parse_args()

    with open(args.source, encoding='utf-8') as handle:
        tree = json.load(handle)
    removed = patch(tree, args.node, args.field)
    os.makedirs(args.outdir, exist_ok=True)
    out = os.path.join(args.outdir, OUT_NAME)
    with open(out, 'w', encoding='utf-8') as handle:
        json.dump(tree, handle, ensure_ascii=False, indent=2)
        handle.write('\n')
    print(f'{args.node}: removed {len(removed)} term(s) {removed} -> {out} ({os.path.getsize(out)} B)')
    return 0


if __name__ == '__main__':
    sys.exit(main())
