#!/system/bin/sh
# OmniCam Hydrogen - KernelSU 模块页的「执行」按钮
# 点一下 = 一键还原相机到原厂（不动模块本身，随时可以再测）。
# 细节见 bin/restore.sh。
MODDIR=${0%/*}
# $0 可能是相对路径或只有文件名（部分模块管理器就这么调）；取不到就按模块 id 兜底。
case "$MODDIR" in
  /*) [ -d "$MODDIR/bin" ] || MODDIR=/data/adb/modules/lafa_look ;;
  *)  MODDIR=/data/adb/modules/lafa_look ;;
esac
exec sh "$MODDIR/bin/restore.sh"
