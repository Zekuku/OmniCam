#!/system/bin/sh
# 开机早期（/data 已解密、system_server 未起）：只做一级目录的快检快修，几十毫秒。
MODDIR=$(dirname "$0")
mkdir -p /data/adb/lafa_guard 2>/dev/null
sh "$MODDIR/bin/guard.sh" early >> /data/adb/lafa_guard/boot.log 2>&1
