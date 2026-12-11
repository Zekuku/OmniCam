#!/system/bin/sh
# OmniCam Hydrogen —— 打开 POP（第 89 轮）
#
# 设置页「POP」总开关打开后，守护进程调用这里；手工跑用：
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/pop_on.sh'
#
# 顺序照 service.sh 的开机链：pop.sh（四层配置）→ look 的 LMT → 大师 SAT → 饱和度 SC，
# 最后删掉 config/master_applied 让守护进程按当前模式重挂大师表（pop.sh 会盖住那 6 个槽）。
# 必须跑在全局挂载命名空间；两个方向都会先停相机（basictone 里有活文件时 umount 会 EBUSY）。
set -u
MODDIR=$(cd "${0%/*}/.." 2>/dev/null && pwd)
[ -d "${MODDIR:-}/bin" ] || MODDIR=/data/adb/modules/lafa_look
CAM=/data/user/0/com.oplus.camera
DB=$CAM/databases/mode_data.db

mkdir -p "$MODDIR/config" 2>/dev/null
echo on > "$MODDIR/config/pop"

am force-stop com.oplus.camera >/dev/null 2>&1
sleep 1

sh "$MODDIR/bin/pop.sh" || { echo "pop_on: pop.sh failed"; exit 1; }

# POP 把整个 basictone 目录 bind 走了，look 的 32 个槽和 SC 表要重挂到它上面才看得见
LOOK=$(cat "$MODDIR/config/current" 2>/dev/null)
[ -n "$LOOK" ] && [ "$LOOK" != "stock" ] && sh "$MODDIR/bin/apply.sh" "$LOOK" >/dev/null 2>&1
[ -x "$MODDIR/bin/master_sat.sh" ] && sh "$MODDIR/bin/master_sat.sh" on >/dev/null 2>&1
if [ -x "$MODDIR/bin/sc_lut.sh" ]; then
  if [ -f "$MODDIR/config/sc_lut_off" ]; then sh "$MODDIR/bin/sc_lut.sh" off >/dev/null 2>&1
  else sh "$MODDIR/bin/sc_lut.sh" on >/dev/null 2>&1; fi
fi
rm -f "$MODDIR/config/master_applied"

# 上次关闭把这行删了：只在真的不在时重建库
if [ -f "$DB" ] && ! grep -aq retroCamera "$DB"; then
  rm -f "$CAM"/databases/mode_data.db* 2>/dev/null \
    && echo "pop_on: mode library rebuilt (POP row restored)"
fi
echo "pop_on: done"
