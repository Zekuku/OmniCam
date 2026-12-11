#!/usr/bin/env python3
"""放宽 25MP（普通照片 + 超清优先）成片限制：生成决策配置副本（第 214 轮）。

本机（RMX5200 / lafa，相机 7.006.120）的 25MP 不是独立模式：普通照片 + 相机设置里开
「超清优先」时，App 把 `paramsHolder->full_bining_qbc_open` 置 true，底层再按
/odm/etc/camera/config/oplus_camera_preview_decision_config.json 里 mode 为
`ALGO_HR_REAR_50M` 的那个节点（multiAlgo 里按 mode 名找，不写死下标）逐条判定：
任一条不过就退回 4096x3072（12.5MP），全过才走 APS_BRACKET_HR_PSL_QBC 出 5888x4416。

本脚本按 Zeku 拍板的自由度改这一条节点：
  · 保留：captureMode == APS_CAPMODE_REAR_NORMAL、full_bining_qbc_open == true、
    sizeMode == 0、currentPipeline != 0、mLimitedQBC == 0、under_water_status == false；
  · 阈值放宽：ISO（lt4）、曝光时间（lt5）、动态范围增益（lt1/lt3 = 100）、
    温度等级（lt2 = 100）、连续张数（lt = 999）；
  · 直接删掉：实况 / 滤镜 / 美颜 / 柔光 / 微距 / 闪光 / 运动抓拍 / 连拍、以及焦段窗口（or）；
  · 默认保留、--force 才删：运动检测（motion_detected）与 HDR 检测（hdr_detected）。

App 侧（Unlock25mp.java）用同一套规则把副本写进 files/jiege/unlock25mp/，由原生 open()
重定向顶替 ODM 文件。本脚本只用来看「改了什么、剩什么」，以及做 review 对照。

坑：该节点的条件都塞在同一个 `and` 对象里，键名是 eq / eq1 / … / eq111114 这样的序列化
结果。删条件只删整个键值对，**不重新编号**其它键；改完要求把 JSON 解析回来对比键集合。

用法：
  python3 tools/patch_25mp_decision.py <决策配置明文.json> [--iso 12800] [--shutter-ms 1000]
                                      [--force] [-o 输出.json]
不给 -o 时只打印对照表，不写文件。
"""
from __future__ import annotations

import argparse
import hashlib
import json
import sys

NODE_MODE = "ALGO_HR_REAR_50M"

# (键, 字段名, 新值)；字段名必须和节点里的一致，否则拒绝改（防止换机型/换版本后改错节点）。
RELAX = (
    ("lt4", "currentIso", None),              # --iso
    ("lt5", "currentexposuretime", None),     # --shutter-ms / 1000
    ("lt1", "currentdrcGain", 100),
    ("lt3", "currentdrcGain", 100),
    ("lt2", "thermalLevel", 100),
    ("lt", "paramsHolder->common_50m_cap_num", 999),
)

# 整个键值对删掉：功能类限制，跟主开关一起放开。
# 实况（eq111）第 266 轮起**不再删**：删掉后「实况 + 真 50MP」会踩第 43 轮的黑片组合
# （2026-12-01 17:33 复现：1x 六张 4416x5888 全黑，fType 60 / hdrStat 2 / lightUp 0 / cvtm -1）。
# 保留这条门控 = 实况开着时退回原厂分箱+放大（fType 63，非黑），关掉实况才有 25MP。
BAN = {
    "eq6": "滤镜",
    "eq7": "美颜",
    "eq8": "柔光",
    "eq9": "微距开关",
    "eq10": "微距距离",
    "eq4": "闪光灯",
    "eq5": "运动抓拍",
    "not_eq": "连拍",
}
# 焦段窗口保留（第 214 轮上机结论）：整条删掉后 2x 也会命中 25M 节点，成片变成
# 8192x6144 的 50MP 放大、取景与成片对不上。改为只放宽两端：1x 允许 0.9999-1.05，
# 3x 允许 2.95-3.05；2x 不再命中，回到原厂 12.5MP。
# （0.9x / 2.7x 的窗口实验做过，两张都没拿到 25MP：12.5MP / 50MP，见 HANDOFF 第 214 轮。）
ZOOM_WINDOWS = ((0.9999, 1.05), (2.95, 3.05))
ZOOM_LABEL = "焦段窗口（1x 0.9999-1.05 / 3x 2.95-3.05）"
# 默认保留、--force 才删：场景自动检测。
FORCE_BAN = {
    "eq1112": "运动检测",
    "eq11113": "HDR 检测",
}
KEEP = {
    "eq": "普通照片",
    "eq1": "超清优先",
    "eq2": "非水下",
    "eq3": "4:3",
    "not_eq1": "currentPipeline != 0",
    "eq111114": "mLimitedQBC == 0",
    "or": "焦段窗口（放宽）",
}


def find_node(tree: dict) -> dict:
    """multiAlgo.algo 里按 mode 名找目标节点（不写死下标）。"""
    nodes = tree.get("multiAlgo", {}).get("algo")
    if not isinstance(nodes, list):
        raise SystemExit("决策配置结构变了：multiAlgo.algo 不是数组")
    hits = [n for n in nodes if isinstance(n, dict) and n.get("mode") == NODE_MODE]
    if len(hits) != 1:
        raise SystemExit(f"{NODE_MODE}: 命中 {len(hits)} 个节点，期望 1（该机型可能没有 25M 节点）")
    return hits[0]


def term_field(value) -> str | None:
    if isinstance(value, list) and value and isinstance(value[0], str):
        return value[0]
    return None


def patch(tree: dict, iso: int, shutter_ms: int, force: bool) -> dict:
    node = find_node(tree)
    group = node.get("condition", {}).get("and")
    if not isinstance(group, dict):
        raise SystemExit(f"{NODE_MODE}: condition.and 不存在")

    before = list(group.keys())
    removed = {}
    for key, label in {**BAN, **(FORCE_BAN if force else {})}.items():
        if key not in group:
            raise SystemExit(f"{NODE_MODE}: 找不到要删的条件 {key}（{label}）")
        del group[key]
        removed[key] = label

    zoom = group.get("or")
    if not isinstance(zoom, dict):
        raise SystemExit(f"{NODE_MODE}: 找不到焦段窗口 or")
    for branch in zoom.values():
        if not isinstance(branch, dict) or "gt" not in branch or "lt" not in branch:
            raise SystemExit(f"{NODE_MODE}: 焦段窗口结构变了：{branch}")
        low = branch["gt"][1]
        window = ZOOM_WINDOWS[0] if low < 2 else ZOOM_WINDOWS[1]
        branch["gt"][1], branch["lt"][1] = window[0], window[1]

    values = {
        "lt4": iso,
        "lt5": round(shutter_ms / 1000.0, 3),
        "lt1": 100,
        "lt3": 100,
        "lt2": 100,
        "lt": 999,
    }
    relaxed = {}
    for key, field, _ in RELAX:
        if key not in group:
            raise SystemExit(f"{NODE_MODE}: 找不到要放宽的条件 {key}")
        if term_field(group[key]) != field:
            raise SystemExit(f"{NODE_MODE}.{key}: 字段不是 {field}，拒绝改")
        old = group[key][1]
        group[key][1] = values[key]
        relaxed[key] = (field, old, values[key])

    relaxed_keys = {k for k, _, _ in RELAX}
    for key in group:
        if key not in KEEP and key not in relaxed_keys:
            print(f"警告：{key} 既不在保留清单也不在放宽/删除清单里，原样保留", file=sys.stderr)

    return {"before": before, "removed": removed, "relaxed": relaxed, "zoom": zoom,
            "after": list(group.keys()), "node_index": tree["multiAlgo"]["algo"].index(node)}


def report(result: dict) -> str:
    lines = [f"{NODE_MODE}（multiAlgo 第 {result['node_index']} 项）："
             f"{len(result['before'])} 条 → {len(result['after'])} 条", ""]
    lines.append("删掉：")
    for key, label in result["removed"].items():
        lines.append(f"  - {key:<8} {label}")
    lines.append("放宽：")
    for key, (field, old, new) in result["relaxed"].items():
        lines.append(f"  ~ {key:<8} {field}: {old} → {new}")
    relaxed_keys = {k for k, _, _ in RELAX}
    lines.append("保留：")
    for key in result["after"]:
        if key in relaxed_keys:
            continue
        lines.append(f"  = {key:<8} {KEEP.get(key, '')}")
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("source", help="决策配置明文 JSON（原厂解密后 / 当前生效的那份）")
    parser.add_argument("--iso", type=int, default=12800, help="ISO 上限（lt4），默认 12800")
    parser.add_argument("--shutter-ms", type=int, default=1000, help="快门上限毫秒（lt5），默认 1000")
    parser.add_argument("--force", action="store_true", help="同时删掉运动/HDR 场景检测")
    parser.add_argument("-o", "--output", help="写出的文件名（不给则只打印对照表）")
    args = parser.parse_args()

    with open(args.source, encoding="utf-8") as handle:
        tree = json.load(handle)
    original = json.dumps(tree, sort_keys=True)
    result = patch(tree, args.iso, args.shutter_ms, args.force)

    # 自检：解析回来、键集合与预期一致、节点数没变。
    text = json.dumps(tree, ensure_ascii=False, indent=2)
    check = json.loads(text)
    node = [n for n in check["multiAlgo"]["algo"] if n.get("mode") == NODE_MODE][0]
    assert sorted(node["condition"]["and"].keys()) == sorted(result["after"]), "键集合不一致"
    assert len(check["multiAlgo"]["algo"]) == len(json.loads(original)["multiAlgo"]["algo"])

    print(report(result))
    print()
    print(f"输出 {len(text.encode())} B（indent=2 重排后）")
    if args.output:
        with open(args.output, "w", encoding="utf-8") as handle:
            handle.write(text)
        digest = hashlib.md5(text.encode()).hexdigest()
        print(f"已写出 {args.output}（md5 {digest}）")
    return 0


if __name__ == "__main__":
    sys.exit(main())