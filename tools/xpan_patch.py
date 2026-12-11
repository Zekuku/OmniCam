#!/usr/bin/env python3
"""给 camera_unit_config 打 XPAN 补丁。

b1：只把 xpan_mode 加进 mode_type_list.rear_main（入口 + 主摄建流）
b2：再加 mode_operation_mode.xpan_mode=80AC 与 usecase_info.xpan_case（YUV capture，已证实会触发 Raw2rawCrop / HAL abort）
a1：pma110 同款全尺寸 RAW10 xpan_case + mode_operation_mode.xpan_mode=80AC
a2：pma110 同款全尺寸 RAW10 xpan_case + mode_operation_mode.xpan_mode=8001（对照 CHI 识别）
a1w（第128轮）：a1 的 RAW10 全尺寸用例 + 把 xpan_mode 也注册进 rear_wide（切 0.6x 超广用；
    不再加 X10 的 tuning_data_raw / 流数量表 —— 第128轮实测那两项会让预览一直「not ready」按不动快门）
x10（第128轮，试验）：1:1 照 Find X10 Pro Max 的注册
    - rear_main + rear_wide 都注册 xpan_mode（切 0.6x 超广才不崩建流）
    - usecase_info.xpan_case = X10 的五条 var_camera（含 capture_raw10_fullsize / raw_output /
      capture_raw10_dol / tuning_data_raw），与 app 侧 XpanRawPipeline 走的 RAW 链一致
    - capture_stream_number.xpan_mode = X10 的 rear_wide/main/tele 2dol/3dol 表
"""
import json
import sys

GUARD = "  // xpan"

RAW10_XPAN_CASE = [
    {"preview": "var_camera"},
    {"capture_raw10_fullsize": "var_camera"},
    {"raw_output": "var_camera"},
    {"capture_raw10_dol": "var_camera"},
]

# X10 Pro Max 原厂 config 里的两份表（逐字照抄）
X10_XPAN_CASE = RAW10_XPAN_CASE + [{"tuning_data_raw": "var_camera"}]
X10_XPAN_STREAM_NUMBER = {
    "rear_wide": {"2dol": "2", "3dol": "3"},
    "rear_main": {"2dol": "2", "3dol": "3"},
    "rear_tele": {"2dol": "2", "3dol": "3"},
}


def patch(doc, level):
    changed = []

    mtl = doc.setdefault("mode_type_list", {})
    lenses = ("rear_main", "rear_wide") if level in ("x10", "a1w") else ("rear_main",)
    for lens in lenses:
        lst = mtl.setdefault(lens, [])
        if "xpan_mode" not in lst:
            lst.append("xpan_mode")
            changed.append("mode_type_list." + lens)

    if level == "x10":
        mom = doc.setdefault("mode_operation_mode", {})
        if mom.get("xpan_mode") != "80AC":
            mom["xpan_mode"] = "80AC"
            changed.append("mode_operation_mode.xpan_mode=80AC")

        ui = doc.setdefault("usecase_info", {})
        if ui.get("xpan_case") != X10_XPAN_CASE:
            ui["xpan_case"] = [dict(item) for item in X10_XPAN_CASE]
            changed.append("usecase_info.xpan_case=X10(5)")

        csn = doc.setdefault("capture_stream_number", {})
        if csn.get("xpan_mode") != X10_XPAN_STREAM_NUMBER:
            csn["xpan_mode"] = {k: dict(v) for k, v in X10_XPAN_STREAM_NUMBER.items()}
            changed.append("capture_stream_number.xpan_mode=X10")
    elif level == "b2":
        mom = doc.setdefault("mode_operation_mode", {})
        if "xpan_mode" not in mom:
            mom["xpan_mode"] = "80AC"
            changed.append("mode_operation_mode.xpan_mode=80AC")

        ui = doc.setdefault("usecase_info", {})
        if "xpan_case" not in ui:
            ui["xpan_case"] = [
                {"preview": "var_camera"},
                {"capture": "var_camera"},
            ]
            changed.append("usecase_info.xpan_case")
    elif level in ("a1", "a2", "a1w"):
        opmode = "80AC" if level in ("a1", "a1w") else "8001"
        mom = doc.setdefault("mode_operation_mode", {})
        mom["xpan_mode"] = opmode
        changed.append("mode_operation_mode.xpan_mode=" + opmode)

        ui = doc.setdefault("usecase_info", {})
        ui["xpan_case"] = [dict(item) for item in RAW10_XPAN_CASE]
        changed.append("usecase_info.xpan_case=raw10_fullsize")
    return changed


def main():
    src, dst, level = sys.argv[1], sys.argv[2], sys.argv[3]
    doc = json.load(open(src, encoding="utf-8"))
    changed = patch(doc, level)
    json.dump(doc, open(dst, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
    # 自检：能读回来，且键都在
    back = json.load(open(dst, encoding="utf-8"))
    assert "xpan_mode" in back["mode_type_list"]["rear_main"]
    print("patched:", ", ".join(changed) if changed else "（已经是补丁版，未改动）")


if __name__ == "__main__":
    main()
