#!/system/bin/sh
# OmniCam Hydrogen —— 关闭 POP（第 89 轮）
#
# 设置页「POP」总开关关闭后，守护进程调用这里；手工跑用：
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/pop_off.sh'
#
# 顺序：停相机 → 撤 POP 的四层挂载 → 按开机链把 look / 大师 SAT / SC 表重挂回来 →
# 删掉相机私有模式库里的 retroCamera 行。
# 说明两件事：
#   1. **必须先停相机**：basictone 里如果还有活文件，umount 会 EBUSY；实测也确认了。
#   2. basictone 上叠着 look 的 32 个槽和 SC 的 9 个槽，得先把可见的子挂载一轮轮撤掉，
#      目录本身才撤得下来（第 89 轮真机验证：两轮撤干净，露出原厂树 + 无 setting_Retro）。
set -u
MODDIR=$(cd "${0%/*}/.." 2>/dev/null && pwd)
[ -d "${MODDIR:-}/bin" ] || MODDIR=/data/adb/modules/lafa_look
CAM=/data/user/0/com.oplus.camera
DB=$CAM/databases/mode_data.db
BASE=/odm/etc/camera/basictone

rm -f "$MODDIR/config/pop"

am force-stop com.oplus.camera >/dev/null 2>&1
sleep 1

# 叠了好几层，逐个 umount 直到失败（与 pop.sh 自己的 drop() 同一套）
drop() {
  i=0
  while [ $i -lt 4 ]; do
    umount "$1" 2>/dev/null || break
    i=$((i+1))
  done
}

# basictone：先把可见的子挂载撤掉，再撤目录本身；循环到目录真的不在 mount 表里为止
n=0
while [ $n -lt 6 ] && mount | grep -q "on $BASE "; do
  mount | sed -n "s|^.* on \\($BASE/[^ ]*\\) type .*|\\1|p" | sort -r | while read -r m; do
    umount "$m" 2>/dev/null
  done
  drop "$BASE"
  n=$((n+1))
done
drop /odm/etc/camera/config/camera_unit_config
drop /odm/etc/camera/config/camera_unit_feature_config.protobuf
rm -f "$MODDIR/config/hp_mounted"
drop /odm/etc/camera/filters_lut

# 撤挂载会把 hp / look / SAT / SC 的层一起带掉，按开机链补回来
if [ -f "$MODDIR/config/hp" ]; then
  sh "$MODDIR/bin/hp.sh" >/dev/null 2>&1
fi
LOOK=$(cat "$MODDIR/config/current" 2>/dev/null)
[ -n "$LOOK" ] && [ "$LOOK" != "stock" ] && sh "$MODDIR/bin/apply.sh" "$LOOK" >/dev/null 2>&1
[ -x "$MODDIR/bin/master_sat.sh" ] && sh "$MODDIR/bin/master_sat.sh" on >/dev/null 2>&1
if [ -x "$MODDIR/bin/sc_lut.sh" ]; then
  if [ -f "$MODDIR/config/sc_lut_off" ]; then sh "$MODDIR/bin/sc_lut.sh" off >/dev/null 2>&1
  else sh "$MODDIR/bin/sc_lut.sh" on >/dev/null 2>&1; fi
fi
rm -f "$MODDIR/config/master_applied"

if [ -f "$DB" ] && grep -aq retroCamera "$DB"; then
  rm -f "$CAM"/databases/mode_data.db* 2>/dev/null \
    && echo "pop_off: mode library rebuilt (POP row dropped)"
fi
echo "pop_off: done"
