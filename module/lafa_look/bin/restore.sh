#!/system/bin/sh
# KernelSU 「执行」：暂停补丁、撤掉本模块挂载，并打开原厂相机。
set -u
MODDIR=$(cd "${0%/*}/.." 2>/dev/null && pwd) || MODDIR=
[ -n "$MODDIR" ] && [ -d "$MODDIR/bin" ] || MODDIR=/data/adb/modules/lafa_look
CAM=/data/user/0/com.oplus.camera
. "$MODDIR/bin/lifecycle.sh"

# A private su namespace may see different mounts. Do all maintenance in init's namespace.
current_ns=$(readlink /proc/self/ns/mnt) || exit 1
init_ns=$(readlink /proc/1/ns/mnt) || exit 1
if [ "$current_ns" != "$init_ns" ]; then
  [ "${1:-}" != --global ] || exit 1
  exec nsenter -t 1 -m -- /system/bin/sh "$MODDIR/bin/restore.sh" --global
fi

lock_module || exit 1
trap unlock_module EXIT
pause_module || { echo "还原失败：无法写入停用状态" >&2; exit 1; }
am force-stop com.oplus.camera || { echo "还原失败：相机未停止" >&2; exit 1; }
drop_module_mounts || { echo "还原未完成：请重启手机以撤掉剩余挂载，然后重试" >&2; exit 1; }

# Do not delete the underlying files until all of our mounts have been removed.
[ -d "$CAM/files" ] || { echo "还原未完成：请先解锁手机" >&2; exit 1; }
rm -f "$CAM"/databases/mode_data.db* "$CAM/files/lafa_request" "$CAM/files/lafa_applied" || exit 1
for dir in ricoh_gr pop_port odm jiege; do
  rm -rf "$CAM/files/$dir" || exit 1
done
rm -rf /data/adb/lafa_palette || exit 1
rm -rf /data/user/0/com.coloros.gallery3d/files/jiege_ipu \
       /data/user/0/com.coloros.gallery3d/files/jiege || exit 1

for flag in pop hp wide21 pop_frame xpan sc_lut_applied \
    master_applied hp_applied hp_mounted xpan_applied; do
  rm -f "$MODDIR/config/$flag" || exit 1
done
printf 'stock\n' > "$MODDIR/config/current" && printf 'stock\n' > "$MODDIR/config/applied" || exit 1

started=$(am start -W -a android.media.action.STILL_IMAGE_CAMERA -p com.oplus.camera) || exit 1
if ! printf '%s\n' "$started" | grep -q '^Status: ok' || ! pidof com.oplus.camera >/dev/null; then
  echo "模块挂载已撤掉，但相机启动失败" >&2
  exit 1
fi
echo "还原完成：本模块挂载已清理，相机已启动。"
