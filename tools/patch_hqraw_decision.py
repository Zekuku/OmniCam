#!/usr/bin/env python3
"""复习/模拟「强制真 50MP」对决策配置做的改动（与 native 侧逐字一致）。

native 实现：lafa-port/app/src/main/cpp/hasselblad_tags.cpp::patchApsHqrawForce
本脚本做同一次编辑，用来：
  1. 离线 review 改完的 JSON 长什么样（打印逐条 before -> after）；
  2. 上机后核对设备上真正被喂给 APS 的那份配置（marker files/jiege/natural/dump 会把它落在
     files/jiege/natural/scan/dec_*.bin，明文 JSON）。

用法：
  python3 tools/patch_hqraw_decision.py --check artifacts/popframe/decrypted/lafa/oplus_camera_preview_decision_config.json.plain
  python3 tools/patch_hqraw_decision.py --out /tmp/patched.json <config>

判定：只有 ALGO_HYBRIDRAW_MASTER_HQRAW 自己的 condition 会变，其余节点必须逐字节不变。
"""
import argparse
import json
import sys

MODE = "ALGO_HYBRIDRAW_MASTER_HQRAW"
HEAD = '"mode":"%s","condition":' % MODE
STOPS = ('"algoResult"', '"singleAlgoResult"', '"prerequisiteResult"', '"nextMode"')

# 与 hasselblad_tags.cpp 里的字面量逐字对应（注意 stock 写的是 4.0000，不是 4.0）
# drcGain 的门槛值按「键前缀 + 数字」处理：设备上真正喂进 APS 的那份是 App 重新序列化的紧凑 JSON，
# 4.0000 会变成 4；ODM 原文件才是 4.0000。
VALUE_EDITS = [
    ('drcGain', '"lt":["currentdrcGain",', '999.0'),
]
EDITS = [
    ('scope-main', '"and2":{"eq":["logicCameraId",2],',
     '"and2":{"eq":["logicCameraId",2],"lt6":["zoomRatio",1.6],'),
    # zoomRatio 是「相对当前摄像头的数码变焦」：长焦 2.7× 报 1.0，3× 报 1.11，6× 报 2.2187。
    ('scope-tele', '"and":{"eq":["logicCameraId",4],',
     '"and":{"eq":["logicCameraId",4],"lt7":["zoomRatio",1.05],'),
]
LUX_EDITS = [
    ('lux-main', '"elt":["fwkLuxIdx",300]', '"elt":["fwkLuxIdx",99999]'),
    ('iso-main', '"lt":["fwkDrcIso",2000]', '"lt":["fwkDrcIso",999999]'),
    ('lux-tele', '"elt":["fwkLuxIdx",320]', '"elt":["fwkLuxIdx",99999]'),
    ('iso-tele', '"lt":["fwkDrcIso",3200]', '"lt":["fwkDrcIso",999999]'),
]


def compact(text):
    """JSON 里字符串外的空白全部去掉——与 native 的 compactJson 一致。"""
    out = []
    instr = False
    esc = False
    for c in text:
        if instr:
            out.append(c)
            if esc:
                esc = False
            elif c == "\\":
                esc = True
            elif c == '"':
                instr = False
        elif c == '"':
            instr = True
            out.append(c)
        elif c in " \t\r\n":
            continue
        else:
            out.append(c)
    return "".join(out)


def condition_span(text):
    at = text.find(HEAD)
    if at < 0:
        return None
    stop = -1
    for marker in STOPS:
        p = text.find(marker, at + len(HEAD))
        if p >= 0 and (stop < 0 or p < stop):
            stop = p
    return (at + len(HEAD), stop) if stop > 0 else None


def apply_value(text, label, prefix, value, changed):
    span = condition_span(text)
    if span is None:
        return text
    pos = text.find(prefix, span[0])
    if pos < 0 or pos + len(prefix) > span[1]:
        return text
    begin = pos + len(prefix)
    end = text.find("]", begin)
    if end < 0 or end > span[1] or end <= begin:
        return text
    if text[begin:end] == value:
        return text
    changed.append(label)
    return text[:begin] + value + text[end:]


def apply_once(text, label, src, dst, changed):
    span = condition_span(text)
    if span is None:
        return text
    pos = text.find(src, span[0])
    if pos < 0 or pos + len(src) > span[1]:
        return text
    changed.append(label)
    return text[:pos] + dst + text[pos + len(src):]


def patch(text):
    # 与 native 的守卫一致：已打过补丁的文本原样返回，避免 lt6 重复插入。
    if '"lt6":["zoomRatio",1.6]' in text:
        return text, []
    changed = []
    for label, prefix, value in VALUE_EDITS:
        text = apply_value(text, label, prefix, value, changed)
    for label, src, dst in EDITS:
        text = apply_once(text, label, src, dst, changed)
    # 第 222 轮起 lux/ISO 与 drcGain 同属「强制真 50MP」一个开关，总是应用。
    for label, src, dst in LUX_EDITS:
        text = apply_once(text, label, src, dst, changed)
    return text, changed


def apply_expected(text):
    """把补丁按原样再套一次，用来判断幂等（已打过补丁的文本应当原样返回）。"""
    return patch(text)[0]


def only_hqraw_changed(before, after):
    """整份 JSON 逐节点比较：除 HQRAW 节点外必须完全一致。"""
    a = json.loads(before)
    b = json.loads(after)
    for algo_a, algo_b in zip(a["multiAlgo"]["algo"], b["multiAlgo"]["algo"]):
        if algo_a.get("mode") == MODE:
            continue
        if algo_a != algo_b:
            return False, "node %s changed" % algo_a.get("mode")
    if a.get("singleAlgo") != b.get("singleAlgo"):
        return False, "singleAlgo changed"
    return True, ""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("config")
    ap.add_argument("--out", help="把改完的 JSON 写到这个文件")
    ap.add_argument("--check", action="store_true", help="只校验，不写文件")
    args = ap.parse_args()

    raw = open(args.config, "rb").read()
    if raw[:2] == b"\x01\x01":
        sys.exit("这是密文（01 01 头）。先用设备上的 natural/dump 拿明文，或解密后再跑。")
    text = raw.decode("utf-8").lstrip("\ufeff")
    compacted = compact(text)
    after, changed = patch(compacted)

    if not changed:
        if '"lt6":["zoomRatio",1.6]' in compacted:
            print("这份配置已经是打过补丁的形态（HQRAW 门槛已放宽、zoom 已收口）。")
            ok, why = only_hqraw_changed(compacted, apply_expected(compacted))
            print("幂等性：再次套用补丁不改动任何字节" if compacted == apply_expected(compacted)
                  else "注意：这份配置是另一种形态（%s）" % why)
            return
        sys.exit("一个字面量都没匹配上——配置格式变了，先看 %s" % MODE)

    print("匹配并修改的条目：")
    for label in changed:
        print("  -", label)
    before_len, after_len = len(compacted), len(after)
    print("紧凑 JSON：%d -> %d 字节（native 补空格回到原始长度 %d）" % (before_len, after_len, len(raw)))

    ok, why = only_hqraw_changed(compacted, after)
    print("其余节点未改动：%s %s" % ("是" if ok else "否", why))
    if not ok:
        sys.exit(1)

    node = json.loads(after)["multiAlgo"]["algo"]
    hq = [n for n in node if n.get("mode") == MODE][0]
    print("\nHQRAW 条件（改后）：")
    print(json.dumps(hq["condition"], ensure_ascii=False, indent=1))

    if args.out and not args.check:
        with open(args.out, "w", encoding="utf-8") as fh:
            fh.write(after)
        print("\n写出：%s" % args.out)


if __name__ == "__main__":
    main()
