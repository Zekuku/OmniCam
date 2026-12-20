#!/system/bin/sh
# 暗片护栏（第 271 轮）：把 HybridRaw 的基准帧钉在 EV0 帧 0
#
# 背景（第 270 轮已确证）：HybridRaw 的选帧器 MainBinningPickFrame 在夜间 9 帧计划里，
# 把第 9 帧（EV-24 长曝光帧，下标 8）当成了 EV0 候选并选为基准帧。基准不是 EV0，
# 融合就拿不到有效基准 → CVTM/提亮不产出 → 落盘一张没做色调映射的线性帧（mean≈6，看着全黑）。
#
# 原厂的正常逻辑（第 271 轮复核）：只在"偶数下标"的帧里挑最清晰的那张当基准
#   ——  0/2/4/6 是 EV0，1/3/5/7 是短曝光（日志里奇数帧的清晰度恒为 0.000000，不参与竞争）。
#   4/6/8 帧计划里这个奇偶假设成立，所以原厂是对的。
#   9 帧计划在末尾多塞一张 EV-33 长曝光帧，下标正好是 8（也是偶数）→ 被误当成 EV0 候选；
#   它被 25–55 倍提亮放大后噪声也放大，清晰度分数虚高（3.6–4.9，正常帧才 1.8–2.2）→ 夺冠。
#
# 做法：原厂自带调试开关 persist.camera.hybridraw.baseframeid（十进制整数）。
#   DumpSwitches::dumpGetBaseFrameId() 用 atoi 解析，非数字/-1 = 不覆盖（= 原厂逻辑）。
#   选帧器读到 N 后强制 ev0baseId=N、ev12Id=N+1（EV0 帧与它的曝光配对帧）。
#   钉 0 → 基准帧永远是第 0 帧。
#
# 为什么只能钉 0：帧 0 在任何帧数计划里都存在。第 271 轮实测钉 8 在 8 帧计划里
# 越界 SIGSEGV（tombstone 10:15 / 10:20 两次，栈都在 MainBinningPickFrame::process）
# —— 这个属性**没有边界检查**，钉不支持的值会直接把相机打崩。
#
# 代价（Zeku 2026-12-02）：钉死 = 全场景都不再"自动挑最清晰的 EV0 帧"，
# 白天 4/6/8 帧计划本来是正常的，也会被降级成固定第 0 帧；手持虚焦时更容易糊。
# 所以**默认关**，只在验证夜间 9 帧场景时临时开。
#
# 用法： sh bin/darkfix.sh on|off|status|apply
#   on   = 写 marker config/darkfix 并立即生效（属性是热读的，不用重启相机）
#   off  = 删 marker 并清空属性（persist.* 会跨重启，必须主动清）→ 回到原厂逻辑
#   apply= 开机时由 service.sh 调用：有 marker 就钉 0，没有就清空
#
# 默认：**关**（原厂逻辑）。要开：sh bin/darkfix.sh on
set -u

MODDIR=${MODDIR:-${0%/*}}
[ -d "$MODDIR/bin" ] || MODDIR=$(cd "$MODDIR/.." && pwd)
FLAG=$MODDIR/config/darkfix
PROP=persist.camera.hybridraw.baseframeid

on_now() {
  setprop "$PROP" 0 2>/dev/null || return 1
  echo "darkfix: on, $PROP=[$(getprop "$PROP")]"
}

off_now() {
  setprop "$PROP" "" 2>/dev/null
  echo "darkfix: off (原厂逻辑), $PROP=[$(getprop "$PROP")]"
}

case "${1:-status}" in
  on)
    mkdir -p "$MODDIR/config" 2>/dev/null
    touch "$FLAG" || exit 1
    on_now
    ;;
  off)
    rm -f "$FLAG"
    off_now
    ;;
  apply)
    if [ -f "$FLAG" ]; then on_now; else off_now; fi
    ;;
  status)
    echo "darkfix: $([ -f "$FLAG" ] && echo on || echo off) prop=[$(getprop "$PROP")]"
    ;;
  *)
    echo "usage: sh bin/darkfix.sh on|off|status|apply" >&2
    exit 2
    ;;
esac
