#!/system/bin/sh
# 更早于 service.sh：HAL（vendor.qti.camera.provider-service_64）开机后不久就会读
# /odm/etc/camera/CameraHWConfiguration.config，那时 service.sh（等 boot_completed）还没跑。
# 这里只做「把换镜头点挂上」这一件小事，开关是 config/wide21（默认关）。
MODDIR=${0%/*}
mkdir -p "$MODDIR/config" 2>/dev/null

# 脚本权限自愈（第 85 轮真机）：ksud 解压 zip 不保留可执行位，全部变成 644。
# 这里比 service.sh 更早跑，先把权限补回来，后面的脚本才跑得起来。
chmod 755 "$MODDIR"/*.sh "$MODDIR"/bin/*.sh 2>/dev/null

. "$MODDIR/bin/lifecycle.sh"
lock_module || exit 1
trap unlock_module EXIT
if [ -f "$MODDIR/config/enable_next_boot" ]; then
  rm -f "$MODDIR/config/enable_next_boot" "$MODDIR/config/daemon_stop" || exit 1
fi
[ -f "$MODDIR/config/daemon_stop" ] && exit 0

# Palette (X9U/QTI) library binds early: the shim + X9/X10 backends + libAlgoInterface
# must be in place before the camera app loads them. Configs/basictone follow in service.sh.
[ -x "$MODDIR/bin/palette.sh" ] && sh "$MODDIR/bin/palette.sh" libs >/dev/null 2>&1

sh "$MODDIR/bin/wide21.sh" auto >/dev/null 2>&1
