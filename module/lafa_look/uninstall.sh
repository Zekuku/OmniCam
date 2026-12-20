#!/system/bin/sh
# OmniCam Hydrogen - 卸载时清理（第 84 轮，2026-11-16）
#
# KernelSU 在「移除模块」时执行这个脚本。目标只有一个：**卸载后手机必须能正常开机**，
# 相机回到原厂状态。挂载不用管 —— 那些是内存里的 bind，重启就没了；这里清的是重启
# 也不会自己消失的东西。
#
# 为什么卸载后一定能开机（三道保证，见 docs/HANDOFF.md 第八十四轮）：
#   1. 模块从不写 /system、/vendor、/boot、/odm —— /odm 是只读 erofs，写不进去；
#      模块全部效果都是内存 bind mount，重启自动消失，不碰分区。
#   2. 模块没有 initrc/、preinit/、system.prop、sepolicy.rule —— 这些才是能把手机
#      卡在开机动画的东西，一个都没有。
#   3. post-fs-data.sh 里没有 setprop（那个会死锁开机），只做一个 mount。
# 所以最坏情况只是「相机打不开」，清一下相机数据或重启就好，不会变砖。
#
# 本脚本清理：
#   1. 相机私有模式库 mode_data.db —— POP（retroCamera）那一行存在这里。配置挂载没了、
#      这一行还在，模式栏就会列出一个「进去就冻住」的 POP 且切不走。
#   2. /data/adb/pop（约 100MB）、/data/adb/lafa_stock_lmt、/data/adb/lafa_stock_sc。
#   3. 相机私有目录里我们 stage 的 ricoh_gr（41MB）、pop_port、odm、jiege 等。
#
# 不碰：照片、相册、相机设置、其它模块、/odm。
# 全部步骤都带超时，任何一步失败都不影响卸载本身和下次开机。
set -u
MODDIR=${0%/*}
# 稳健取模块目录：不同管理器/调用方式下 $0 可能是相对路径，甚至只有文件名。
# 取不到就用固定路径兜底（模块 id 固定，卸载时目录还在）。
case "$MODDIR" in
  /*) [ -d "$MODDIR/config" ] || MODDIR=/data/adb/modules/lafa_look ;;
  *)  MODDIR=/data/adb/modules/lafa_look ;;
esac
CAM=/data/user/0/com.oplus.camera
NOTE=/data/local/tmp/OmniCam-Hydrogen_uninstall.txt
BUSY=/data/adb/ksu/bin/busybox

log() { echo "$*"; echo "$*" >> "$NOTE" 2>/dev/null; }

# 有 busybox 就用它的 timeout，保证任何一步都不会卡住卸载流程
T() {
  if [ -x "$BUSY" ]; then "$BUSY" timeout 20 "$@"; else "$@"; fi
}

: > "$NOTE" 2>/dev/null
log "OmniCam Hydrogen uninstall: $(date '+%Y-%m-%d %H:%M:%S')"

# Quiesce the daemon and keep camera-side patches disabled after module removal.
. "$MODDIR/bin/lifecycle.sh"
lock_module || exit 1
trap unlock_module EXIT
# 停用只是尽力而为：写不进去也要继续清理，否则卸载后模式栏留着进不去的 POP。
pause_module || log "无法写入停用状态（继续清理）"
log "daemon paused"

# 相机正在跑的话先结束，否则它会把删掉的库又写回去
T am force-stop com.oplus.camera >/dev/null 2>&1
sleep 1

# 1. 模式库（POP 那一行的载体）。
#    判据用两条：开关在（开过 POP），或者库文件里真的出现 retroCamera 字样。
#    只删该删的：没开过 POP 就保留用户自己的模式排序，少动一样东西。
DB=$CAM/databases/mode_data.db
POP_ROW=0
[ -f "$MODDIR/config/pop" ] && POP_ROW=1
if [ "$POP_ROW" = "0" ] && [ -f "$DB" ]; then
  # 库是二进制，直接按字节找模式名（sqlite3 在 Android 上不一定有）
  grep -aq "retroCamera" "$DB" 2>/dev/null && POP_ROW=1
fi
if [ "$POP_ROW" = "1" ]; then
  rm -f "$CAM"/databases/mode_data.db* 2>/dev/null \
    && log "cleaned mode_data.db (POP 行会随原厂配置重建)"
else
  log "POP never enabled: mode_data.db left alone"
fi

# 2. /data/adb 下的持久副本
for d in /data/adb/pop /data/adb/lafa_stock_lmt /data/adb/lafa_stock_sc; do
  [ -e "$d" ] && T rm -rf "$d" 2>/dev/null && log "removed $d"
done

# 3. 相机私有目录里我们 stage 的东西
for d in ricoh_gr pop_port odm jiege; do
  [ -e "$CAM/files/$d" ] && T rm -rf "$CAM/files/$d" 2>/dev/null && log "removed files/$d"
done
rm -f "$CAM/files/lafa_request" "$CAM/files/lafa_applied" 2>/dev/null

# 4. APS 的孤儿延迟拍照任务（相机正常收尾会自己删；留着会让下次开相机段错误）
for CAMUSER in /data/vendor/camera_process/*; do
  [ -d "$CAMUSER" ] || continue
  for JOB in "$CAMUSER"/job_*; do
    [ -d "$JOB" ] || continue
    T rm -rf "$JOB" 2>/dev/null && log "removed stale aps job ${JOB##*/}"
  done
done

log "done."
log "手机下次开机不受影响：模块没有改过任何分区，也没有 initrc/preinit/system.prop。"
log "如果相机里还列着 POP：重启一次；仍不对就清除相机数据（设置 → 应用 → 相机 → 清除数据）。"
log "别忘了也卸载 LSPosed 里的 local.zk.camera，否则它还会去 hook 相机。"
exit 0
