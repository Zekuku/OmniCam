#!/system/bin/sh
# OmniCam Hydrogen - 重新开启（第 84 轮）
#
# 「一键还原」（action.sh / bin/restore.sh）会写下 config/daemon_stop，模块从此不再生效，
# 保证还原就是真还原。想再开始测试时跑这个脚本，然后重启手机。
#
#   su -c 'sh /data/adb/modules/lafa_look/bin/enable.sh'
#
# 只登记下次开机恢复，避免当前守护进程重新接管。
set -u
MODDIR=$(cd "${0%/*}/.." 2>/dev/null && pwd)
# 兜底：$0 是相对路径/只有文件名时上面会失败，直接用固定模块路径（id 固定）
[ -d "${MODDIR:-}/bin" ] || MODDIR=/data/adb/modules/lafa_look

. "$MODDIR/bin/lifecycle.sh"
lock_module || exit 1
trap unlock_module EXIT
touch "$MODDIR/config/enable_next_boot" || exit 1
# Leave the camera paused until service.sh has prepared its mounts on the next boot.
echo "OmniCam Hydrogen: 已安排重新启用，重启手机后模块生效。"
echo "（POP 开关仍是关的；要测 POP 就 touch $MODDIR/config/pop，再重启）"
