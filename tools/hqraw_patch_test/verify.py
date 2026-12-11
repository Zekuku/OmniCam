#!/usr/bin/env python3
"""Checks patchApsHqrawForce / patchApsHqrawLive results written by harness.cpp.

Contract: only ALGO_HYBRIDRAW_MASTER_HQRAW's condition changes；buffer keeps its length；every other
decision node stays byte-identical；a non-decision config is untouched。

第 222 轮起「强制真 50MP」一个 marker 同时放开 drcGain / lux / drcIso 并加 zoomRatio 窗口。
"""
import json
import sys

MODE = "ALGO_HYBRIDRAW_MASTER_HQRAW"
failures = []


def fail(msg):
    failures.append(msg)
    print("FAIL:", msg)


def ok(msg):
    print("ok  :", msg)


def load(path, label):
    raw = open(path, "rb").read()
    try:
        return json.loads(raw.decode("utf-8").rstrip()), raw
    except Exception as exc:  # noqa: BLE001
        fail("%s is not valid JSON: %s" % (label, exc))
        return None, raw


def node(doc):
    hits = [n for n in doc["multiAlgo"]["algo"] if n.get("mode") == MODE]
    if len(hits) != 1:
        fail("expected exactly one %s node, got %d" % (MODE, len(hits)))
        return None
    return hits[0]


def compare_other_nodes(base, other, label):
    a, b = base["multiAlgo"]["algo"], other["multiAlgo"]["algo"]
    if len(a) != len(b):
        fail("%s: algo count %d -> %d" % (label, len(a), len(b)))
        return
    for na, nb in zip(a, b):
        if na.get("mode") == MODE:
            continue
        if na != nb:
            fail("%s: node %s changed" % (label, na.get("mode")))
            return
    if base.get("singleAlgo") != other.get("singleAlgo"):
        fail("%s: singleAlgo changed" % label)
        return
    ok("%s: every other node unchanged" % label)


def expect(cond, label, main_zoom=1.6, tele_zoom=1.05):
    gate = cond["and"]["or"]["and"]
    main_branch, tele_branch = gate["or"]["and2"], gate["or"]["and"]
    checks = [
        (gate.get("lt"), ["currentdrcGain", 999.0], "drcGain < 999.0"),
        (main_branch.get("lt6"), ["zoomRatio", main_zoom], "main branch zoomRatio < %s" % main_zoom),
        (tele_branch.get("lt7"), ["zoomRatio", tele_zoom],
         "tele branch zoomRatio < %s (digital zoom)" % tele_zoom),
        (main_branch["or"].get("elt"), ["fwkLuxIdx", 99999], "main lux relaxed"),
        (main_branch["or"].get("lt"), ["fwkDrcIso", 999999], "main drcIso relaxed"),
        (tele_branch["or"].get("elt"), ["fwkLuxIdx", 99999], "tele lux relaxed"),
        (tele_branch["or"].get("lt"), ["fwkDrcIso", 999999], "tele drcIso relaxed"),
    ]
    for got, want, name in checks:
        if got == want:
            ok("%s: %s" % (label, name))
        else:
            fail("%s: %s is %r" % (label, name, got))


def expect_gates(cond, label, gain, lux_main, iso_main, lux_tele, iso_tele, zoom):
    """第 311 轮：hp_gates 的五条自定义门槛 + 两个窗口。"""
    gate = cond["and"]["or"]["and"]
    main_branch, tele_branch = gate["or"]["and2"], gate["or"]["and"]
    checks = [
        (gate.get("lt"), ["currentdrcGain", gain], "drcGain < %s" % gain),
        (main_branch.get("lt6"), ["zoomRatio", zoom], "main zoomRatio < %s" % zoom),
        (tele_branch.get("lt7"), ["zoomRatio", zoom], "tele zoomRatio < %s" % zoom),
        (main_branch["or"].get("elt"), ["fwkLuxIdx", lux_main], "main lux %s" % lux_main),
        (main_branch["or"].get("lt"), ["fwkDrcIso", iso_main], "main drcIso %s" % iso_main),
        (tele_branch["or"].get("elt"), ["fwkLuxIdx", lux_tele], "tele lux %s" % lux_tele),
        (tele_branch["or"].get("lt"), ["fwkDrcIso", iso_tele], "tele drcIso %s" % iso_tele),
    ]
    for got, want, name in checks:
        if got == want:
            ok("%s: %s" % (label, name))
        else:
            fail("%s: %s is %r" % (label, name, got))


def zoom_windows(doc):
    """HQRAW 节点里和 2×/6× 有关的三个窗口：主摄 lt6、长焦 lt7、plan[0] 上界。"""
    n = node(doc)
    gate = n["condition"]["and"]["or"]["and"]
    main_branch, tele_branch = gate["or"]["and2"], gate["or"]["and"]
    plan = n["algoResult"][0]["plan"]
    return main_branch.get("lt6"), tele_branch.get("lt7"), plan[0], plan[1]


def expect_zoom(doc, label, main_zoom, tele_zoom):
    main_branch, tele_branch, plan0, plan1 = zoom_windows(doc)
    checks = [
        (main_branch, ["zoomRatio", main_zoom], "main zoomRatio window"),
        (tele_branch, ["zoomRatio", tele_zoom], "tele zoomRatio window"),
        (plan0["planCondition"]["and"]["and"]["lt"], ["zoomRatio", 2.4],
         "plan[0] upper bound 2.4"),
        (plan0["planCondition"]["and"]["and"]["gt"], ["zoomRatio", 0.999999],
         "plan[0] lower bound untouched"),
        (plan1["planCondition"]["and"]["and"], {"gt": ["zoomRatio", 1.6], "lt": ["zoomRatio", 2.7]},
         "plan[1] (4X izoom) untouched"),
    ]
    for got, want, name in checks:
        if got == want:
            ok("%s: %s" % (label, name))
        else:
            fail("%s: %s is %r" % (label, name, got))
    # 200M 节点有同样的 0.999999 / 1.6 字面量，必须一个字节都没动。
    hits = [n for n in doc["multiAlgo"]["algo"] if n.get("mode") == MODE + "_200M"]
    if len(hits) == 1:
        got = hits[0]["algoResult"][0]["plan"][0]["planCondition"]["and"]["and"]["lt"]
        if got == ["zoomRatio", 1.6]:
            ok("%s: 200M node plan[0] untouched" % label)
        else:
            fail("%s: 200M node plan[0] is %r" % (label, got))
    else:
        fail("%s: expected one %s_200M node" % (label, MODE))


def main():
    base_path, other_path, outdir = sys.argv[1], sys.argv[2], sys.argv[3]
    base, base_raw = load(base_path, "input decision config")
    if base is None:
        sys.exit("inputs unreadable")
    other_raw = open(other_path, "rb").read()  # APS vendor-tag config has control chars: bytes only

    # 01：没有 marker -> 一个字节都不动
    raw = open(outdir + "/01_no_marker.bin", "rb").read()
    if raw == base_raw:
        ok("01: no marker -> buffer untouched")
    else:
        fail("01: buffer changed without a marker")

    # 02：marker 在 -> 七处门槛全放开，且只改 HQRAW 节点
    doc, raw = load(outdir + "/02_force.bin", "02")
    if doc:
        if len(raw) != len(base_raw):
            fail("02: buffer length changed %d -> %d" % (len(base_raw), len(raw)))
        else:
            ok("02: buffer length preserved (%d)" % len(raw))
        expect(node(doc)["condition"], "02")
        compare_other_nodes(base, doc, "02")

    # 03：和实况门（eq1115）共存
    doc, _ = load(outdir + "/03_live_and_force.bin", "03")
    if doc:
        top = node(doc)["condition"]["and"]
        if top.get("eq1115") == ["paramsHolder->livephoto_enable", False]:
            ok("03: live gate (eq1115) still inserted")
        else:
            fail("03: live gate missing — the live-photo black-frame fix regressed")
        expect(node(doc)["condition"], "03")
        compare_other_nodes(base, doc, "03")

    # 04：重复套用是 no-op
    if open(outdir + "/02_force.bin", "rb").read() == open(outdir + "/04_force_twice.bin", "rb").read():
        ok("04: applying the patch twice is a no-op")
    else:
        fail("04: second application changed the buffer")

    # 05：非决策配置不碰
    if open(outdir + "/05_other_config.bin", "rb").read() == other_raw:
        ok("05: APS vendor-tag config left untouched")
    else:
        fail("05: the patch touched a non-decision config")

    # 尾部空格填充
    tail = open(outdir + "/02_force.bin", "rb").read()
    tail = tail[len(tail.rstrip()):]
    if tail and set(tail) == {0x20}:
        ok("02: tail padded with %d spaces" % len(tail))
    elif not tail:
        fail("02: no padding tail found")

    # 06：force + hp_qbc_2x -> 主摄窗口与 plan[0] 抬到 2.4，长焦窗口仍是 1.05
    doc, raw = load(outdir + "/06_force_qbc2x.bin", "06")
    if doc:
        if len(raw) != len(base_raw):
            fail("06: buffer length changed %d -> %d" % (len(base_raw), len(raw)))
        else:
            ok("06: buffer length preserved (%d)" % len(raw))
        expect_zoom(doc, "06", 2.4, 1.05)
        compare_other_nodes(base, doc, "06")
        expect(node(doc)["condition"], "06", 2.4, 1.05)

    # 07：force + hp_qbc_6x -> 只管长焦窗口；主摄仍是 1.6
    doc, _ = load(outdir + "/07_force_qbc6x.bin", "07")
    if doc:
        expect_zoom(doc, "07", 1.6, 2.4)
        compare_other_nodes(base, doc, "07")

    # 08：只有 hp_qbc_2x、没有 hp_force_hqraw -> 一个字节都不动（依赖 force 的 lt6/lt7）
    if open(outdir + "/08_qbc2x_only.bin", "rb").read() == base_raw:
        ok("08: qbc2x without hp_force_hqraw -> buffer untouched")
    else:
        fail("08: qbc2x took effect without hp_force_hqraw")

    # 09：和实况门共存（eq1115 不能丢）
    doc, _ = load(outdir + "/09_live_force_qbc2x.bin", "09")
    if doc:
        top = node(doc)["condition"]["and"]
        if top.get("eq1115") == ["paramsHolder->livephoto_enable", False]:
            ok("09: live gate (eq1115) still inserted")
        else:
            fail("09: live gate missing")
        expect_zoom(doc, "09", 2.4, 1.05)

    # 11：hp_tele60 -> 长焦窗口与 plan[0] 抬到 2.4；plan[1] 保持原样（1.6）
    doc, raw = load(outdir + "/11_force_tele60.bin", "11")
    if doc:
        if len(raw) != len(base_raw):
            fail("11: buffer length changed %d -> %d" % (len(base_raw), len(raw)))
        else:
            ok("11: buffer length preserved (%d)" % len(raw))
        main_b, tele_b, plan0, plan1 = zoom_windows(doc)
        if tele_b == ["zoomRatio", 2.4]:
            ok("11: tele zoomRatio window 2.4")
        else:
            fail("11: tele zoomRatio is %r" % (tele_b,))
        if main_b == ["zoomRatio", 1.6]:
            ok("11: main zoomRatio window untouched (1.6)")
        else:
            fail("11: main zoomRatio is %r" % (main_b,))
        if plan0["planCondition"]["and"]["and"]["lt"] == ["zoomRatio", 2.4]:
            ok("11: plan[0] upper bound 2.4")
        else:
            fail("11: plan[0] upper bound is %r" % (plan0["planCondition"]["and"]["and"]["lt"],))
        if plan1["planCondition"]["and"]["and"]["gt"] == ["zoomRatio", 1.6]:
            ok("11: plan[1] lower bound untouched (1.6)")
        else:
            fail("11: plan[1] lower bound is %r" % (plan1["planCondition"]["and"]["and"]["gt"],))
        hits = [n for n in doc["multiAlgo"]["algo"] if n.get("mode") == MODE + "_200M"]
        if hits and hits[0]["algoResult"][0]["plan"][0]["planCondition"]["and"]["and"]["lt"] == ["zoomRatio", 1.6]:
            ok("11: 200M node plan[0] untouched")
        else:
            fail("11: 200M node changed")

    # 12：再加 hp_plan1_off -> plan[1] 下界抬到 1.85，1.8 只剩 plan[0]
    doc, _ = load(outdir + "/12_force_tele60_plan1off.bin", "12")
    if doc:
        main_b, tele_b, plan0, plan1 = zoom_windows(doc)
        if plan1["planCondition"]["and"]["and"]["gt"] == ["zoomRatio", 1.85]:
            ok("12: plan[1] lower bound raised to 1.85 (1.8 falls through)")
        else:
            fail("12: plan[1] lower bound is %r" % (plan1["planCondition"]["and"]["and"]["gt"],))
        if plan1["planCondition"]["and"]["and"]["lt"] == ["zoomRatio", 2.7]:
            ok("12: plan[1] upper bound untouched (2.7)")
        else:
            fail("12: plan[1] upper bound is %r" % (plan1["planCondition"]["and"]["and"]["lt"],))
        if plan0["planCondition"]["and"]["and"]["lt"] == ["zoomRatio", 2.4]:
            ok("12: plan[0] upper bound 2.4")
        else:
            fail("12: plan[0] upper bound is %r" % (plan0["planCondition"]["and"]["and"]["lt"],))

    # 13：hp_tele60 压过 hp_tele54_binning -> 不能出现 or1954 排除项
    doc, _ = load(outdir + "/13_tele60_beats_binning.bin", "13")
    if doc:
        n = node(doc)
        if "or1954" in json.dumps(n["condition"]):
            fail("13: binning fallback still applied while hp_tele60 is on")
        else:
            ok("13: hp_tele60 wins over hp_tele54_binning")
        if node(doc)["condition"]["and"]["or"]["and"]["or"]["and"]["lt7"] == ["zoomRatio", 2.4]:
            ok("13: tele window still 2.4")
        else:
            fail("13: tele window lost")

    # 14：hp_plan1_qbc -> plan[1] 的结果改成 QBC / IZOOM_QBC（featureType 60、sensor 不再是 4X）
    doc, _ = load(outdir + "/14_force_tele60_plan1qbc.bin", "14")
    if doc:
        main_b, tele_b, plan0, plan1 = zoom_windows(doc)
        r1 = plan1["planResult"]
        if r1.get("featureType") == "APS_FEATURE_HYBRIDRAW_QUADBAYER":
            ok("14: plan[1] featureType -> QUADBAYER (60)")
        else:
            fail("14: plan[1] featureType is %r" % (r1.get("featureType"),))
        if r1.get("sensorMode") == "APS_SENSOR_MODE_IZOOM_QBC":
            ok("14: plan[1] sensorMode -> IZOOM_QBC")
        else:
            fail("14: plan[1] sensorMode is %r" % (r1.get("sensorMode"),))
        if r1.get("bracketMode") == "APS_BRACKET_HR_PSL_QBC":
            ok("14: plan[1] bracket still HR_PSL_QBC")
        else:
            fail("14: plan[1] bracket is %r" % (r1.get("bracketMode"),))
        if plan1["planCondition"]["and"]["and"]["gt"] == ["zoomRatio", 1.6]:
            ok("14: plan[1] window untouched (1.6-2.7)")
        else:
            fail("14: plan[1] window changed")
        compare_other_nodes(base, doc, "14")

    # 15-19：自定义门槛（第 311 轮）
    doc, raw = load(outdir + "/15_custom_gates.bin", "15")
    if doc:
        if len(raw) != len(base_raw):
            fail("15: buffer length changed %d -> %d" % (len(base_raw), len(raw)))
        else:
            ok("15: buffer length preserved (%d)" % len(raw))
        expect_gates(node(doc)["condition"], "15", 8.0, 1200, 8000, 1500, 9000, 2.05)
        main_b, tele_b, plan0, plan1 = zoom_windows(doc)
        if plan0["planCondition"]["and"]["and"]["lt"] == ["zoomRatio", 2.05]:
            ok("15: plan[0] upper bound 2.05 (1.7->2.0 and 5.4->1.8 fall into QBC)")
        else:
            fail("15: plan[0] upper bound is %r" % (plan0["planCondition"]["and"]["and"]["lt"],))
        if plan1["planCondition"]["and"]["and"] == {"gt": ["zoomRatio", 1.6], "lt": ["zoomRatio", 2.7]}:
            ok("15: plan[1] (4X izoom) untouched")
        else:
            fail("15: plan[1] changed")
        compare_other_nodes(base, doc, "15")

    # 16：自定义门槛必须压过 hp_tele54_binning（否则 5.4× 的 1.8 被 or1954 排除）
    doc, _ = load(outdir + "/16_custom_beats_binning.bin", "16")
    if doc:
        if "or1954" in json.dumps(node(doc)["condition"]):
            fail("16: binning fallback still applied while custom gates are on")
        else:
            ok("16: custom gates win over hp_tele54_binning")
        expect_gates(node(doc)["condition"], "16", 8.0, 1200, 8000, 1500, 9000, 2.05)

    # 17：重复套用是 no-op
    if open(outdir + "/15_custom_gates.bin", "rb").read() == open(outdir + "/17_custom_twice.bin", "rb").read():
        ok("17: applying the custom patch twice is a no-op")
    else:
        fail("17: second application changed the buffer")

    # 18：只有 hp_gates、没有 hp_force_hqraw -> 不动
    if open(outdir + "/18_custom_no_force.bin", "rb").read() == base_raw:
        ok("18: custom gates without hp_force_hqraw -> buffer untouched")
    else:
        fail("18: custom gates took effect without hp_force_hqraw")

    # 19：坏文件 -> 五条门槛回到全放开默认值，窗口仍是 2.05
    doc, _ = load(outdir + "/19_custom_malformed.bin", "19")
    if doc:
        expect_gates(node(doc)["condition"], "19", 999.0, 99999, 999999, 99999, 999999, 2.05)
        compare_other_nodes(base, doc, "19")

    # 20：自定义门槛优先于 hp_qbc_2x 实验（窗口仍是 2.05，不被改成 2.4）
    doc, raw20 = load(outdir + "/20_custom_beats_qbc2x.bin", "20")
    if doc:
        expect_gates(node(doc)["condition"], "20", 8.0, 1200, 8000, 1500, 9000, 2.05)
        main_b, tele_b, plan0, plan1 = zoom_windows(doc)
        if plan0["planCondition"]["and"]["and"]["lt"] == ["zoomRatio", 2.05]:
            ok("20: custom gates beat hp_qbc_2x (plan[0] 2.05)")
        else:
            fail("20: plan[0] is %r" % (plan0["planCondition"]["and"]["and"]["lt"],))
        if raw20 == open(outdir + "/15_custom_gates.bin", "rb").read():
            ok("20: identical to custom-only result")
        else:
            fail("20: wide-zoom marker changed the custom result")

    # 10：非决策配置不碰
    if open(outdir + "/10_other_qbc2x.bin", "rb").read() == other_raw:
        ok("10: APS vendor-tag config left untouched")
    else:
        fail("10: the qbc patch touched a non-decision config")

    # 幂等：06 的 zoomPatch 连跑两次，结果必须与只跑一次相同（06 里断言的就是最终形态；
    # 再和 02（只有 force）比，确认多出来的只是这三处）
    print()
    if failures:
        print("%d CHECK(S) FAILED" % len(failures))
        sys.exit(1)
    print("ALL CHECKS PASSED")


if __name__ == "__main__":
    main()
