#!/usr/bin/env python3
"""Verifies the XPAN「放宽真 50MP」decision-config edit against the stock lafa decision table.

Checks, without a device:
  1. for both threshold sets only ALGO_HYBRIDRAW_MASTER_HQRAW's XPAN entry branch and plan[6]
     condition changed; every other node, plan, planResult and defaultResult is deep-equal;
  2. XPAN + relaxed values (6400/300/300/2.0) reaches plan[6] (60/35), while the default module
     config and the default slider values still fall to ALGO_HYBRIDRAW_NIGHT (63/28);
  3. 哈苏超清 (AI_HIGH_PIXEL) gets the same node/plan/result from the relaxed and stock configs.

Usage: verify.py <stock.json> <relaxed-6400.json> <relaxed-defaults.json>
"""
import copy
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, "tools"))
import xpan_tree  # noqa: E402

HQRAW = "ALGO_HYBRIDRAW_MASTER_HQRAW"
QUADBAYER = "APS_FEATURE_HYBRIDRAW_QUADBAYER"
HR_PSL_QBC = "APS_BRACKET_HR_PSL_QBC"
HDR_SR = "APS_FEATURE_HYBRIDRAW_HDR_SR_BINNING"
TR_PSL = "APS_BRACKET_TR_PSL_STATIC"


def load(path):
    with open(path, encoding="utf-8") as handle:
        return json.load(handle)


def nodes(cfg):
    for group in ("prerequisites", "algo"):
        for node in cfg["multiAlgo"].get(group) or []:
            yield group, node


def compact_text(path):
    with open(path, encoding="utf-8") as handle:
        return xpan_tree.compact(handle.read())


def check_bytes(stock_path, relaxed_path, label):
    """Everything before HQRAW and everything from its ,"nextMode" on must be byte-identical."""
    before = compact_text(stock_path)
    after = open(relaxed_path, encoding="utf-8").read()
    start = '"mode":"ALGO_HYBRIDRAW_MASTER_HQRAW"'
    stop = ',"nextMode"'
    bs, rs = before.find(start), after.find(start)
    if bs < 0 or rs < 0:
        print("FAIL %s: HQRAW node not found" % label)
        return 1
    be, re_ = before.find(stop, bs), after.find(stop, rs)
    if be < 0 or re_ < 0:
        print("FAIL %s: HQRAW nextMode anchor not found" % label)
        return 1
    bad = 0
    if before[:bs] != after[:rs]:
        bad += 1
        print("FAIL %s: bytes before HQRAW changed" % label)
    if before[be:] != after[re_:]:
        bad += 1
        print("FAIL %s: bytes after HQRAW changed" % label)
    if not bad:
        print("ok   %s: HQRAW 之外逐字节不变（前后缀逐字节相等）" % label)
    return bad


def check_structure(stock, relaxed, label):
    bad = 0
    stock_nodes = {node["mode"]: node for _, node in nodes(stock)}
    relaxed_nodes = {node["mode"]: node for _, node in nodes(relaxed)}
    if set(stock_nodes) != set(relaxed_nodes):
        print("FAIL %s: node set changed" % label)
        return 1
    for mode, node in stock_nodes.items():
        if mode == HQRAW:
            continue
        if node != relaxed_nodes[mode]:
            bad += 1
            print("FAIL %s: node changed: %s" % (label, mode))

    before = stock_nodes[HQRAW]
    after = relaxed_nodes[HQRAW]
    before_or = before["condition"]["and"]["or"]
    after_or = after["condition"]["and"]["or"]
    if "eq2" not in before_or or "and3" in before_or:
        print("FAIL %s: stock XPAN branch shape unexpected" % label)
        return bad + 1
    if "eq2" in after_or or "and3" not in after_or:
        print("FAIL %s: relaxed XPAN branch shape unexpected" % label)
        return bad + 1
    before_rest = {k: v for k, v in before_or.items() if k != "eq2"}
    after_rest = {k: v for k, v in after_or.items() if k != "and3"}
    if before_rest != after_rest:
        bad += 1
        print("FAIL %s: HQRAW condition changed outside the XPAN branch" % label)
    if "currentIso" not in json.dumps(after_or["and3"]):
        bad += 1
        print("FAIL %s: relaxed gate does not use currentIso" % label)

    before_slots = before["algoResult"]
    after_slots = after["algoResult"]
    if len(before_slots) != len(after_slots):
        print("FAIL %s: algoResult slot count changed" % label)
        return bad + 1
    for slot_before, slot_after in zip(before_slots, after_slots):
        if slot_before.get("defaultResult") != slot_after.get("defaultResult"):
            bad += 1
            print("FAIL %s: defaultResult changed" % label)
        plans_before = slot_before.get("plan") or []
        plans_after = slot_after.get("plan") or []
        if len(plans_before) != len(plans_after):
            print("FAIL %s: plan count changed" % label)
            return bad + 1
        for index, (plan_before, plan_after) in enumerate(zip(plans_before, plans_after)):
            if index != 6:
                if plan_before != plan_after:
                    bad += 1
                    print("FAIL %s: plan[%d] changed" % (label, index))
                continue
            if plan_before.get("planResult") != plan_after.get("planResult"):
                bad += 1
                print("FAIL %s: plan[6] result changed" % label)
            condition = json.dumps(plan_after.get("planCondition"))
            if "currentIso" not in condition or "not_eq" not in condition:
                bad += 1
                print("FAIL %s: plan[6] does not scope the user limits to XPAN" % label)
            if condition.count("hqRawIsoLimiter") != 1:
                bad += 1
                print("FAIL %s: plan[6] should keep exactly one stock limiter arm" % label)
    for key, value in before.items():
        if key in ("condition", "algoResult"):
            continue
        if value != after.get(key):
            bad += 1
            print("FAIL %s: HQRAW field changed: %s" % (label, key))
    if not bad:
        print("ok   %s: only the XPAN gate + plan[6] XPAN arm changed; 其它节点/plan 逐字段不变" % label)
    return bad


def default_config(stock):
    """What native serves by default: the XPAN branch is removed from HQRAW."""
    cfg = copy.deepcopy(stock)
    node = {n["mode"]: n for _, n in nodes(cfg)}[HQRAW]
    node["condition"]["and"]["or"].pop("eq2", None)
    return cfg


def env(**overrides):
    values = dict(xpan_tree.DEFAULT_ENV)
    values.update(overrides)
    return values


def check(label, cfg, inputs, node, feature, bracket):
    unknowns = set()
    result = xpan_tree.run_case(cfg, inputs, unknowns)
    ok = (result.get("_node") == node and result.get("featureType") == feature
          and result.get("bracketMode") == bracket)
    print("%s %-56s %-30s %-40s %s" % (
        "ok  " if ok else "FAIL", label, result.get("_node"),
        result.get("featureType"), result.get("bracketMode")))
    return 0 if ok else 1


def main(argv):
    if len(argv) != 4:
        print(__doc__)
        return 2
    stock = load(argv[1])
    relaxed = load(argv[2])
    defaults = load(argv[3])
    patched = default_config(stock)

    bad = 0
    bad += check_bytes(argv[1], argv[2], "relaxed-6400")
    bad += check_bytes(argv[1], argv[3], "relaxed-defaults")
    bad += check_structure(stock, relaxed, "relaxed-6400")
    bad += check_structure(stock, defaults, "relaxed-defaults")

    xpan_dark = dict(currentIso=4600, fwkLuxIdx=372, fwkDrcIso=4600, currentdrcGain=2.16,
                     zoomRatio=1.0)
    xpan_bright = dict(currentIso=800, fwkLuxIdx=500, fwkDrcIso=800, currentdrcGain=1.0,
                       zoomRatio=1.0)
    hp_plan6 = dict(captureMode="APS_CAPMODE_AI_HIGH_PIXEL", zoomRatio=3.0,
                    currentIso=1000, fwkDrcIso=1500, fwkLuxIdx=250, currentdrcGain=1.0)
    hp_bright = dict(captureMode="APS_CAPMODE_AI_HIGH_PIXEL", zoomRatio=1.0,
                     currentIso=800, fwkDrcIso=900, fwkLuxIdx=250, currentdrcGain=1.0)
    hp_dark = dict(captureMode="APS_CAPMODE_AI_HIGH_PIXEL", zoomRatio=1.0,
                   currentIso=4600, fwkDrcIso=4600, fwkLuxIdx=372, currentdrcGain=2.16)

    cases = [
        ("XPAN 亮场 + 原厂配置（60/35）", stock, env(**xpan_bright),
         HQRAW, QUADBAYER, HR_PSL_QBC),
        ("XPAN 亮场 + 模块默认配置（63/28）", patched, env(**xpan_bright),
         "ALGO_HYBRIDRAW_NIGHT", HDR_SR, TR_PSL),
        ("XPAN 亮场 + 放宽默认值（60/35）", defaults, env(**xpan_bright),
         HQRAW, QUADBAYER, HR_PSL_QBC),
        ("XPAN 亮场 + 放宽到 6400（60/35）", relaxed, env(**xpan_bright),
         HQRAW, QUADBAYER, HR_PSL_QBC),
        ("XPAN 暗场 + 放宽到 6400/300/300/2.0（60/35）", relaxed, env(**xpan_dark),
         HQRAW, QUADBAYER, HR_PSL_QBC),
        ("XPAN 暗场 + 放宽默认值（应仍 63/28）", defaults, env(**xpan_dark),
         "ALGO_HYBRIDRAW_NIGHT", HDR_SR, TR_PSL),
        ("XPAN 暗场 + 模块默认配置（63/28）", patched, env(**xpan_dark),
         "ALGO_HYBRIDRAW_NIGHT", HDR_SR, TR_PSL),
        ("XPAN 暗场 + ISO 7000 超过 6400（63/28）",
         relaxed, env(**dict(xpan_dark, currentIso=7000)),
         "ALGO_HYBRIDRAW_NIGHT", HDR_SR, TR_PSL),
        ("XPAN 暗场 + lux 250 低于 300（63/28）",
         relaxed, env(**dict(xpan_dark, fwkLuxIdx=250)),
         "ALGO_HYBRIDRAW_NIGHT", HDR_SR, TR_PSL),
        ("哈苏超清 plan[6]（zoom 3.0）+ 放宽配置（须不变）", relaxed, env(**hp_plan6),
         HQRAW, QUADBAYER, HR_PSL_QBC),
        ("哈苏超清 plan[6] + 原厂配置（对照）", stock, env(**hp_plan6),
         HQRAW, QUADBAYER, HR_PSL_QBC),
        ("哈苏超清 1x 亮场 + 放宽配置（plan[0]，须不变）", relaxed, env(**hp_bright),
         HQRAW, QUADBAYER, HR_PSL_QBC),
        ("哈苏超清暗场（进不了 HQRAW）+ 放宽配置（须不变）", relaxed, env(**hp_dark),
         "ALGO_HYBRIDRAW_NIGHT", HDR_SR, TR_PSL),
    ]
    for label, cfg, inputs, node, feature, bracket in cases:
        bad += check(label, cfg, inputs, node, feature, bracket)
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
