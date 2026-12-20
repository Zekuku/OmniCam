#!/usr/bin/env bash
# XPAN 手工 bind 实验已停用；保留只读状态查询。
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PHONE="$ROOT/tools/phone.sh"
TARGET=/odm/etc/camera/config/camera_unit_config
if [ "$#" -eq 0 ]; then set -- status; fi

case "$1" in
  status)
    echo "== 挂载表中的 camera_unit_config =="
    "$PHONE" adb shell mount | grep 'camera/config/camera_unit_config' || true
    echo "== 当前配置 rear_main =="
    "$PHONE" adb exec-out su -c "cat $TARGET" |
      python3 -c 'import json,sys; print(json.load(sys.stdin)["mode_type_list"]["rear_main"])'
    ;;
  on|off)
    echo "DEVICE_GUARD_DISABLED_LEGACY: 手工 cp/chcon/bind/umount 已停用；只使用经审查的模块脚本。" >&2
    exit 126
    ;;
  *)
    echo "用法：$0 status（on/off 旧入口已停用）" >&2
    exit 2
    ;;
esac
