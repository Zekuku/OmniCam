#!/system/bin/sh
# OmniCam Hydrogen — 打开 POP（M1 安全流程）
#
# 推荐入口（同时改期望 flag）：
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/toggle-pop.sh on'
# 只执行迁移、不动期望 flag（daemon 内部用）：
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/pop_on.sh'
#
# 顺序（docs/pop-mode-port-plan.md §M1.2 / S11）：
#   1) 拿模块锁；daemon 已持锁时用 --locked
#   2) 停相机并等进程真的退出
#   3) pop.sh 挂四层配置；四层全部复核成功才允许进入模式库步骤，缺一层立即回滚已挂的层
#   4) 模式库：备份后精确删除 mode_data.db 组，让相机按"支持 POP"重建出 retroCamera 行
#   5) 按开机链恢复 hp / look / master_sat / sc_lut，master_x10 最后收口
#   6) 回执：成功写 on；失败写 failed-on + pop_detail=<原因>
#
# 期望 flag（config/pop）只由 App 或 toggle-pop.sh 改；本脚本不碰它。
set -u

MODDIR=${OMNICAM_MODDIR:-}
[ -n "$MODDIR" ] || MODDIR=$(cd "${0%/*}/.." 2>/dev/null && pwd)
[ -d "${MODDIR:-}/bin" ] || MODDIR=/data/adb/modules/lafa_look

CAM=${OMNICAM_CAMERA_DATA:-/data/user/0/com.oplus.camera}
MOUNTINFO=${OMNICAM_MOUNTINFO:-/proc/self/mountinfo}
UNIT=/odm/etc/camera/config/camera_unit_config
FEATURE=/odm/etc/camera/config/camera_unit_feature_config.protobuf
BASIC=/odm/etc/camera/basictone
FLUT=/odm/etc/camera/filters_lut
MLIB_SRC=$MODDIR/payload/algo/libmsnativefilter.so.bin
MLIB_TARGET=/odm/lib64/libmsnativefilter.so
LOG=$MODDIR/config/pop_on.log

MODE=on
LOCKED=0
for arg in "$@"; do
  case "$arg" in
    --locked) LOCKED=1 ;;
    --verify-only) MODE=verify ;;
    *) echo "usage: pop_on.sh [--locked] [--verify-only]" >&2; exit 2 ;;
  esac
done

detail() { printf '%s\n' "$1" > "$MODDIR/config/pop_detail" 2>/dev/null; }
# M1.3: mirror expected/applied/detail where the camera process can read it. Missing the script
# changes nothing (old module build), so the receipt and exit codes below stay authoritative.
sync_state() { [ -x "$MODDIR/bin/pop_state.sh" ] && sh "$MODDIR/bin/pop_state.sh" >/dev/null 2>&1; }
fail() {
  echo "failed-on" > "$MODDIR/config/pop_applied" 2>/dev/null
  detail "on: $1"
  sync_state
  echo "pop_on: FAILED: $1" >&2
  exit 1
}
ok() {
  echo on > "$MODDIR/config/pop_applied" 2>/dev/null
  rm -f "$MODDIR/config/pop_detail" 2>/dev/null
  sync_state
  echo "pop_on: done"
  exit 0
}

if [ "$LOCKED" = 0 ]; then
  . "$MODDIR/bin/lifecycle.sh" 2>/dev/null || fail "lifecycle.sh missing"
  lock_module || fail "module lock timeout"
fi

stop_camera() {
  am force-stop com.oplus.camera >/dev/null 2>&1
  i=0
  while [ $i -lt 20 ]; do
    if ! pidof com.oplus.camera >/dev/null 2>&1; then return 0; fi
    sleep 0.5
    i=$((i+1))
  done
  return 1
}

# 失败恢复：停相机 → 精确重建模式库（备份→删除）→ 撤层并恢复开机链。
# 这样即使 pop.sh 只挂上一部分，也不会留下「入口在、配置缺」的半挂载洞（S11）。
recover_to_off() {
  stop_camera >/dev/null 2>&1
  sh "$MODDIR/bin/pop_off.sh" --db-drop --locked >/dev/null 2>&1
  sh "$MODDIR/bin/pop_off.sh" --layers-only --locked >/dev/null 2>&1
}

# 四层复核：basictone / filters_lut 必须真的是 POP 的那份；unit / feature 必须挂上且可读。
verify_on() {
  mps=$(awk '{ print $5 }' "$MOUNTINFO" 2>/dev/null)
  printf '%s\n' "$mps" | grep -Fxq "$BASIC" || { echo "basictone layer missing"; return 1; }
  printf '%s\n' "$mps" | grep -Fxq "$FLUT" || { echo "filters_lut layer missing"; return 1; }
  [ -f "$BASIC/.built" ] || { echo "basictone is not the POP tree"; return 1; }
  [ -f "$FLUT/bt709_srgb_to_p3_srgb_3dlut_light.cube" ] || { echo "filters_lut placeholders missing"; return 1; }
  # unit/feature 是共享配置层：pop.sh 末尾会再叠 hp/master_sat，来源不再是 /data/adb/pop，
  # 因此这里只要求它们确实挂上且可读；POP 专属的两层（basictone/filters_lut）已在上面验内容。
  printf '%s\n' "$mps" | grep -Fxq "$UNIT" || { echo "unit config not mounted"; return 1; }
  printf '%s\n' "$mps" | grep -Fxq "$FEATURE" || { echo "feature config not mounted"; return 1; }
  [ -r "$UNIT" ] || { echo "unit config unreadable"; return 1; }
  [ -r "$FEATURE" ] || { echo "feature config unreadable"; return 1; }
  # 有补丁库 payload 的新模块要求第五层也挂上；旧模块/夹具没有该文件时保持四层检查。
  if [ -f "$MLIB_SRC" ]; then
    printf '%s\n' "$mps" | grep -Fxq "$MLIB_TARGET" || { echo "library not mounted"; return 1; }
  fi
  return 0
}

case "$MODE" in
  verify)
    out=$(verify_on)
    if [ $? != 0 ]; then
      recover_to_off
      fail "verify: $out"
    fi
    ok
    ;;
esac

stop_camera || fail "camera still running"

sh "$MODDIR/bin/pop.sh" > "$LOG" 2>&1 || {
  tail=$(tail -n 2 "$LOG" 2>/dev/null)
  recover_to_off
  fail "pop.sh failed: $(echo $tail)"
}

out=$(verify_on)
if [ $? != 0 ]; then
  recover_to_off
  fail "layer verify: $out"
fi

# 四层确认后才动模式库：备份 + 精确删除，让相机重建（不 SQL、不编辑）。
if ! sh "$MODDIR/bin/pop_off.sh" --db-drop --locked >> "$LOG" 2>&1; then
  sh "$MODDIR/bin/pop_off.sh" --layers-only --locked >/dev/null 2>&1
  fail "mode_db rebuild: $(tail -n 1 "$LOG")"
fi

# 唯一最后写者：master_x10 按 master/XPAN 状态重挂 unit/feature，并补回被 pop.sh 盖住的层。
[ -x "$MODDIR/bin/master_x10.sh" ] && sh "$MODDIR/bin/master_x10.sh" apply >/dev/null 2>&1
rm -f "$MODDIR/config/master_applied" 2>/dev/null
ok
