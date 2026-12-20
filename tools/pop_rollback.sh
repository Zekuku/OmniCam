#!/usr/bin/env bash
# 旧 POP 回滚含 umount、递归删除和清日志，不能作为 AI 的通用回滚入口。
set -u
echo "DEVICE_GUARD_DISABLED_LEGACY: 此旧脚本会 umount、删除相机数据库并递归删除目录，已停用。" >&2
echo "POP 回滚请走模块脚本（经网关，需要相机租约）：" >&2
echo "  tools/phone.sh acquire --purpose \"POP 回滚\"" >&2
echo "  tools/phone.sh adb shell su -M -c \"sh /data/adb/modules/lafa_look/bin/toggle-pop.sh off\"" >&2
echo "  tools/phone.sh release" >&2
exit 126
