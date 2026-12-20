#!/usr/bin/env python3
"""XPAN fType 60 / 63 判定树：离线复现 + 设备配置核对（不需要手机）。

背景（第 31 轮）：XPAN 在 lafa 上有两种采集结果——
  60 = APS_FEATURE_HYBRIDRAW_QUADBAYER（4 帧 8192x6144，bkMode 35，原厂 HybridRaw Case 68）
  63 = APS_FEATURE_HYBRIDRAW_HDR_SR_BINNING（8 帧 4096x3072，bkMode 28，Case 95）
本脚本把「哪条节点/条件/plan 产生哪一个」从解密后的决策表里复现出来，并对
设备上 dump 到的明文做状态核对（原厂条件 vs 模块删掉 XPAN 分支之后）。

用法：
  # 1) 核对设备配置状态（HOQRAW 的 XPAN 分支还在不在）
  python3 tools/xpan_tree.py state  <plain.json> [--params <params.json>]

  # 2) 打印 HQRAW 的条件与 plan 表（带枚举数字）
  python3 tools/xpan_tree.py node   <plain.json> ALGO_HYBRIDRAW_MASTER_HQRAW

  # 3) 复现两条路各自的判决（默认参数 = 第 30 轮 1x 主摄 XPAN）
  python3 tools/xpan_tree.py simulate <plain.json>

  # 4) 两份 dump 的相关节点逐条 diff
  python3 tools/xpan_tree.py diff <a.json> <b.json>

plain.json 来自 marker files/jiege/natural/dump 落盘的 files/jiege/natural/scan/dec_*.bin，
或仓库里 lafa 明文副本 artifacts/x10pro/rom/config/lafa_preview_decision_config.plain.json。
枚举数字来自同机的 oplus_preview_decision_params.json（featureType / bracketMode / sensorMode 的 valueRange 顺序即枚举值）。
"""
import argparse
import json
import os
import sys

OPS = ("not_eq", "not", "eq", "lt", "gt", "elt", "egt", "and", "or")

# 与 native 的 compactDecisionJson 一致：只去掉字符串外的空白。
def compact(text):
    out, quoted, esc = [], False, False
    for c in text:
        if not quoted and c in " \t\r\n":
            continue
        out.append(c)
        if esc:
            esc = False
        elif quoted and c == "\\":
            esc = True
        elif c == '"':
            quoted = not quoted
    return "".join(out)


def op_of(key):
    base = key.rstrip("0123456789")
    return base if base in OPS else None


def load_config(path):
    raw = open(path, encoding="utf-8").read()
    return raw, json.loads(raw)


def find_node(cfg, mode):
    for group in ("prerequisites", "algo"):
        for i, n in enumerate(cfg["multiAlgo"].get(group) or []):
            if n.get("mode") == mode:
                return group, i, n
    return None, None, None


def hqraw_condition(cfg):
    _, _, node = find_node(cfg, "ALGO_HYBRIDRAW_MASTER_HQRAW")
    if node is None:
        return None
    return node.get("condition", {}).get("and", {}).get("or", {})


def xpan_branch_key(cfg):
    """返回 HQRAW 条件 or 里捕获 XPAN 的那个键（eq2），不存在则 None。"""
    node_or = hqraw_condition(cfg)
    if not node_or:
        return None
    for key, val in node_or.items():
        if isinstance(val, list) and len(val) == 2 and val[0] == "captureMode" \
                and val[1] == "APS_CAPMODE_XPAN_PARALLEL":
            return key
    return None


def state_of(raw, cfg):
    compacted = '"mode":"ALGO_HYBRIDRAW_MASTER_HQRAW"' in raw
    key = xpan_branch_key(cfg)
    n = len(compact(raw.strip() + "\n")) if not compacted else None
    return {
        "xpan_branch": key,
        "stock": key is not None,
        "format": "compact" if compacted else "odm-pretty",
        "raw_bytes": len(raw),
        "compact_bytes": n,
    }


def same(a, b):
    if isinstance(a, bool) or isinstance(b, bool):
        return a == b
    num = (int, float)
    if isinstance(a, num) and isinstance(b, num):
        return abs(float(a) - float(b)) < 1e-9
    if isinstance(a, num) and isinstance(b, str):
        try:
            return abs(float(a) - float(b)) < 1e-9
        except ValueError:
            return False
    if isinstance(b, num) and isinstance(a, str):
        try:
            return abs(float(a) - float(b)) < 1e-9
        except ValueError:
            return False
    return a == b


def combine_and(subs):
    if any(s is False for s in subs):
        return False
    return True if all(s is True for s in subs) else None


def combine_or(subs):
    if any(s is True for s in subs):
        return True
    return False if all(s is False for s in subs) else None


def eval_op(key, arg, env, unknowns):
    """一个操作符：key 决定算子，arg 是该算子的实参。三值逻辑。"""
    op = op_of(key)
    if op is None:
        return None
    if op in ("and", "or", "not"):
        subs = [eval_op(k, v, env, unknowns) for k, v in (arg or {}).items()]
        if op == "and":
            return combine_and(subs)
        if op == "or":
            return combine_or(subs)
        if any(s is None for s in subs):
            return None
        return not combine_and(subs)
    if not isinstance(arg, list) or len(arg) != 2:
        return None
    var, want = arg
    if var not in env:
        unknowns.add(var)
        return None
    got = env[var]
    if op == "eq":
        return same(got, want)
    if op == "not_eq":
        return not same(got, want)
    # 阈值可以写成另一个参数名（如 "turbohdrthreshold"），引擎按参数表取值。
    if isinstance(want, str):
        try:
            float(want)
        except ValueError:
            if want not in env:
                unknowns.add(want)
                return None
            want = env[want]
    try:
        g, w = float(got), float(want)
    except (TypeError, ValueError):
        return None
    return {"lt": g < w, "gt": g > w, "elt": g <= w, "egt": g >= w}[op]


def eval_cond(cond, env, unknowns):
    """条件对象 = 成员之间 AND；None 视为恒真；三值逻辑 True/False/None。"""
    if cond is None:
        return True
    if isinstance(cond, bool):
        return cond
    if not isinstance(cond, dict):
        return None
    return combine_and([eval_op(k, v, env, unknowns) for k, v in cond.items()])


def merge_result(node, env, unknowns):
    if not node:
        return None, None
    slots = node.get("algoResult") or []
    if not slots:
        return None, None
    slot = slots[0]
    result = dict(slot.get("defaultResult") or {})
    chosen = None
    for idx, plan in enumerate(slot.get("plan") or []):
        verdict = eval_cond(plan.get("planCondition"), env, unknowns)
        if verdict is True:
            chosen = idx
            result.update(plan.get("planResult") or {})
            break
    return result, chosen


def next_mode(node):
    return (node or {}).get("nextMode")


def walk(cfg, env, unknowns, trace):
    pre = cfg["multiAlgo"].get("prerequisites") or []
    by_name = {n["mode"]: n for n in pre}
    start = pre[0]["mode"] if pre else None
    entry = None
    seen = set()
    cur = start
    while cur and cur in by_name and cur not in seen:
        seen.add(cur)
        node = by_name[cur]
        verdict = eval_cond(node.get("condition"), env, unknowns)
        trace.append(("prereq", cur, verdict))
        if verdict is True:
            entry = node.get("childMode")
            break
        cur = next_mode(node)
    if entry is None:
        for node in pre:
            if eval_cond(node.get("condition"), env, unknowns) is True:
                entry = node.get("childMode")
                break

    algo = cfg["multiAlgo"].get("algo") or []
    by_algo = {n["mode"]: n for n in algo}
    cur = entry
    seen = set()
    while cur and cur in by_algo and cur not in seen:
        seen.add(cur)
        node = by_algo[cur]
        verdict = eval_cond(node.get("condition"), env, unknowns)
        result, plan_index = merge_result(node, env, unknowns)
        trace.append(("algo", cur, verdict, plan_index, result))
        if verdict is True:
            return cur, plan_index, result
        cur = next_mode(node)
    return None, None, None


DEFAULT_ENV = {
    "captureMode": "APS_CAPMODE_XPAN_PARALLEL",
    "logicCameraId": 2,
    "zoomRatio": 1.0,
    "currentPipeline": 1,
    "fwkLuxIdx": 300,
    "fwkDrcIso": 1200,
    "currentdrcGain": 1.0,
    "currentIso": 250,
    "currentexposuretime": 0.008,
    "currentdarkBoostGain": 1.0,
    "isFromMainMenu": True,
    "isHybridRawEnable": True,
    "isFromExtension": False,
    "isSupportHR2Dol": False,
    "isSupportBokehHR": False,
    "turboRawNightLimiter": False,
    "turboRawBurstCaptureNums": 0,
    "turbohdrthreshold": 99,
    "turbohdrFlagCnt": 0,
    "totalMemory": 100000,
    "hrDebugMode": 0,
    "forceMacroMode": 0,
    "aiSceneValue": "AI_SCN_NONE",
    "aiSceneryHighPixel": 0,
    "recordingCapture": 0,
    "paramsHolder->tiltshift_open": 0,
    "paramsHolder->raw_value": "none",
    "paramsHolder->high_pixel_200mp_enable": False,
    "paramsHolder->exposure_time_from_app->-1->int64": 10000000,
    "paramsHolder->iso_value_from_app": -1,
    "paramsHolder->global_ev_enable": False,
    "paramsHolder->fineFoodEnable": False,
    "paramsHolder->motion_capture_enable": 0,
    "paramsHolder->full_bining_qbc_open": False,
    "paramsHolder->livephoto_enable": False,
    "paramsHolder->macro_closeup_enable": False,
    "meta->ANDROID_CONTROL_AE_EXPOSURE_COMPENSATION": 0,
    "oplusMeta->com.oplus.auto.hdr.enable": "HDR_MODE_OFF",
    "oplusMeta->com.qti.stats_control.hdr_detected": 0,
    "oplusMeta->com.qti.stats_control.motion_detected": 0,
    "oplusMeta->com.qti.stats_control.aec_face_num": 0,
    "oplusMeta->com.qti.stats_control.is_flash_snapshot": 0,
    "oplusMeta->com.oplus.MicroDistance": 0,
    "oplusMeta->com.oplus.color.sensor.lux": 300.0,
    # 引擎按 fwkLuxIdx / fwkDrcIso / currentdrcGain 推出来的四个 HQRAW 门（ApsPreviewDecisionTree::hqRawParameters）
    "hqRawIsoLimiter": True,
    "hqRawLuxLimiter": True,
    "hqRawNightLuxLimiter": True,
    "hqRawDrcGainLimiter": True,
}


def enum_maps(params_path):
    maps = {}
    if not params_path:
        return maps
    data = json.load(open(params_path, encoding="utf-8"))
    for entry in data.get("algoResult") or []:
        name = entry.get("paramName")
        values = entry.get("valueRange")
        if name in ("featureType", "bracketMode", "sensorMode") and isinstance(values, list):
            maps[name] = {v: i for i, v in enumerate(values)}
    return maps


def show(result, maps):
    if not result:
        return "-"
    ft, br, sm = result.get("featureType"), result.get("bracketMode"), result.get("sensorMode")
    def num(kind, val):
        table = maps.get(kind) or {}
        return "%s=%s" % (val, table.get(val, "?")) if val else "-"
    algo = result.get("algoList")
    return "%s | %s | %s | %s" % (
        num("featureType", ft), num("bracketMode", br), num("sensorMode", sm),
        ",".join(algo) if isinstance(algo, list) else algo)


LITERAL = '"eq2":["captureMode","APS_CAPMODE_XPAN_PARALLEL"],'


def cmd_state(args):
    raw, cfg = load_config(args.config)
    branch = xpan_branch_key(cfg)
    compacted = compact(raw)
    single_line = "\n" not in raw.strip()
    print("config        : %s" % args.config)
    print("形态          : %s（%d B；压紧后 %d B）" % (
        "单行紧凑（设备实际喂给 APS 的那种）" if single_line else "多行（ODM 原文/仓库副本）",
        len(raw), len(compacted)))
    print("解析后 XPAN 分支: %s" % (branch or "不存在"))
    print("native 字面量 : %s" % ("在（在这份 buffer 上能删）"
                                 if LITERAL in raw else "不在（这份 buffer 上删不掉）"))
    if not single_line:
        print("  压紧后是否在 : %s" % ("在" if LITERAL in compacted else "不在"))
    if branch is None:
        print("判定          : patched —— HQRAW 条件已没有 XPAN，XPAN 落到 ALGO_HYBRIDRAW_NIGHT（63）")
    elif LITERAL in raw:
        print("判定          : stock —— XPAN 分支在，且能按 native 的方式删掉（默认 63 的来源）")
    else:
        print("判定          : stock —— XPAN 分支在，但这份是多行副本，native 删不掉；"
              "要判断设备状态请用设备 dump 的单行 dec_*.bin")
    return 0


def cmd_patch(args):
    """按 patchXpanSkipHqraw 的原样编辑一份副本，打印 HQRAW 条件的前后对照。"""
    raw, cfg = load_config(args.config)
    text = compact(raw)
    if LITERAL not in text:
        print("native 字面量不在压紧副本里，patchXpanSkipHqraw 会直接 return false", file=sys.stderr)
        return 2
    after = text.replace(LITERAL, "", 1)
    before_cfg = json.loads(text)
    after_cfg = json.loads(after)
    b = xpan_branch_key(before_cfg)
    a = xpan_branch_key(after_cfg)
    print("HQRAW or 里的 XPAN 键：%s -> %s" % (b, a))
    print("压紧长度：%d -> %d（native 还要求 edited.size() <= size，尾部补空格）" % (
        len(text), len(after)))
    print("\n改后 HQRAW.condition.and.or：")
    print(json.dumps(hqraw_condition(after_cfg), ensure_ascii=False, indent=1)[:1200])
    return 0


def cmd_node(args):
    raw, cfg = load_config(args.config)
    group, index, node = find_node(cfg, args.mode)
    if node is None:
        print("节点不存在：%s" % args.mode, file=sys.stderr)
        return 2
    maps = enum_maps(args.params)
    print("%s = multiAlgo.%s[%d]" % (args.mode, group, index))
    print("nextMode = %s" % node.get("nextMode"))
    print("condition = %s" % json.dumps(node.get("condition"), ensure_ascii=False, indent=1))
    for si, slot in enumerate(node.get("algoResult") or []):
        default = slot.get("defaultResult") or {}
        print("  slot[%d] default: %s" % (si, show(default, maps)))
        for pi, plan in enumerate(slot.get("plan") or []):
            cond = json.dumps(plan.get("planCondition"), ensure_ascii=False)
            merged = dict(default)
            merged.update(plan.get("planResult") or {})
            print("    plan[%d] %s" % (pi, cond))
            print("            -> %s" % show(merged, maps))
    return 0


def scenario(cfg, env, maps, label, trace):
    base = dict(DEFAULT_ENV)
    base.update(env)
    unknowns = set()
    trace.clear()
    node, plan_index, result = walk(cfg, base, unknowns, trace)
    print("\n== %s" % label)
    for row in trace:
        if row[0] == "prereq":
            _, name, verdict = row
            if verdict is True or name in ("PREREQUISITES_HYBRIDRAW", "PREREQUISITES_NORMAL"):
                print("   prereq %-32s %s" % (name, {True: "T", False: ".", None: "?"}[verdict]))
        else:
            _, name, verdict, plan_index, res = row
            mark = {True: "MATCH", False: "no", None: "unknown"}[verdict]
            extra = ""
            if verdict is True:
                extra = " plan[%s] %s" % (plan_index, show(res, maps))
            print("   algo   %-34s %-7s%s" % (name, mark, extra))
    if unknowns:
        print("   (输入未知，已按 None 处理：%s)" % ", ".join(sorted(unknowns)))
    print("   => 判决节点 %s，featureType %s" % (
        node or "-", (result or {}).get("featureType", "-")))
    return node, result


def cmd_simulate(args):
    raw, cfg = load_config(args.config)
    maps = enum_maps(args.params)
    env = {}
    for item in args.env or []:
        key, _, value = item.partition("=")
        try:
            env[key] = json.loads(value)
        except json.JSONDecodeError:
            env[key] = value

    trace = []
    scenario(cfg, env, maps, "原厂条件（XPAN 分支保留）", trace)

    patched = json.loads(json.dumps(cfg))
    node_or = hqraw_condition(patched)
    key = xpan_branch_key(patched)
    if key:
        node_or.pop(key, None)
        scenario(patched, env, maps,
                 "模块默认（第 37 轮起：HQRAW 条件里删掉 %s 的 XPAN 分支）" % key, trace)
    return 0


def run_case(cfg, env, unknowns_out):
    unknowns = set()
    node, _, result = walk(cfg, dict(env), unknowns, [])
    unknowns_out.update(unknowns)
    out = dict(result or {})
    out["_node"] = node
    return out


def cmd_verify(args):
    """离线回归：设备上实测过/设计过的形态都要复现。"""
    raw, cfg = load_config(args.config)
    maps = enum_maps(args.params)
    patched = json.loads(json.dumps(cfg))
    key = xpan_branch_key(patched)
    if key:
        hqraw_condition(patched).pop(key, None)
    env = dict(DEFAULT_ENV)
    for item in args.env or []:
        k, _, v = item.partition("=")
        try:
            env[k] = json.loads(v)
        except json.JSONDecodeError:
            env[k] = v
    dark = dict(env)
    dark["hqRawIsoLimiter"] = False
    dark["hqRawLuxLimiter"] = False

    cases = [
        ("原厂条件 + 亮场（60/35）", cfg, env,
         "ALGO_HYBRIDRAW_MASTER_HQRAW", "APS_FEATURE_HYBRIDRAW_QUADBAYER",
         "APS_BRACKET_HR_PSL_QBC"),
        ("模块默认（删 XPAN 分支）+ 亮场（63/28）", patched, env,
         "ALGO_HYBRIDRAW_NIGHT", "APS_FEATURE_HYBRIDRAW_HDR_SR_BINNING",
         "APS_BRACKET_TR_PSL_STATIC"),
        ("模块默认（删 XPAN 分支）+ 暗场（63/28）", patched, dark,
         "ALGO_HYBRIDRAW_NIGHT", "APS_FEATURE_HYBRIDRAW_HDR_SR_BINNING",
         "APS_BRACKET_TR_PSL_STATIC"),
        ("对照组：原厂条件 + 暗场 limiters 不过（51/0）", cfg, dark,
         "ALGO_HYBRIDRAW_MASTER_HQRAW", "APS_FEATURE_HYBRIDRAW", "APS_BRACKET_NONE"),
    ]
    bad = 0
    for label, tree, inputs, node, feature, bracket in cases:
        got = run_case(tree, inputs, set())
        ok = (got.get("_node") == node and got.get("featureType") == feature
              and got.get("bracketMode") == bracket)
        bad += 0 if ok else 1
        print("%s %-44s %-32s %-40s %s" % (
            "ok  " if ok else "FAIL", label, got.get("_node"),
            got.get("featureType"), got.get("bracketMode")))
    return 1 if bad else 0


def rel_nodes(cfg):
    names = ["ALGO_HYBRIDRAW_MFNR", "ALGO_HYBRIDRAW_MOON",
             "ALGO_HYBRIDRAW_MASTER_HQRAW_200M", "ALGO_HYBRIDRAW_MASTER_HQRAW",
             "ALGO_HYBRIDRAW_MASTER_MODE", "ALGO_HYBRIDRAW_DAYTIME_4x",
             "ALGO_HR_REAR_50M", "ALGO_HYBRIDRAW_DAYTIME_2DOL",
             "ALGO_HYBRIDRAW_DAYTIME", "ALGO_HYBRIDRAW_QBC_NIGHT", "ALGO_HYBRIDRAW_NIGHT"]
    out = {}
    for name in names:
        _, _, node = find_node(cfg, name)
        out[name] = node
    return out


def cmd_diff(args):
    _, a = load_config(args.config)
    _, b = load_config(args.other)
    na, nb = rel_nodes(a), rel_nodes(b)
    changed = 0
    for name in na:
        sa = json.dumps(na[name], ensure_ascii=False, sort_keys=True)
        sb = json.dumps(nb[name], ensure_ascii=False, sort_keys=True)
        if sa != sb:
            changed += 1
            print("DIFF %s" % name)
            print("  A condition: %s" % json.dumps((na[name] or {}).get("condition"), ensure_ascii=False))
            print("  B condition: %s" % json.dumps((nb[name] or {}).get("condition"), ensure_ascii=False))
        else:
            print("same %s" % name)
    print("\n%d/%d 个相关节点不同" % (changed, len(na)))
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=("state", "patch", "node", "simulate", "diff", "verify"))
    parser.add_argument("config")
    parser.add_argument("mode", nargs="?")
    parser.add_argument("--params", default=os.environ.get("XPAN_PARAMS"))
    parser.add_argument("--env", action="append", help="key=json，覆盖模拟输入")
    args = parser.parse_args()
    if args.command == "node" and not args.mode:
        parser.error("node 需要节点名")
    if args.command == "diff":
        args.other = args.mode
        if not args.other:
            parser.error("diff 需要第二份配置")
    return {"state": cmd_state, "patch": cmd_patch, "node": cmd_node,
            "simulate": cmd_simulate, "diff": cmd_diff,
            "verify": cmd_verify}[args.command](args)


if __name__ == "__main__":
    sys.exit(main())
