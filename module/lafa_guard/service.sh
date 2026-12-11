#!/system/bin/sh
# 开机后：延迟 45 秒再跑二级（递归）自检，不阻塞开机。
MODDIR=$(dirname "$0")
mkdir -p /data/adb/lafa_guard 2>/dev/null
( sleep 45; sh "$MODDIR/bin/guard.sh" deep ) >> /data/adb/lafa_guard/boot.log 2>&1 &
