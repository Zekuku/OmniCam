#!/system/bin/sh
# OmniCam Hydrogen - switch the BasicTone photo LMT.
# usage: apply.sh <look name|stock>
MODDIR=$(cd "${0%/*}/.." && pwd)
BUSY=/data/adb/ksu/bin/busybox
LOOK=${1:-stock}
SRC="$MODDIR/looks/$LOOK.lmt"

# The camera mmaps the LMT files, so it has to be stopped before they can be unmounted.
am force-stop com.oplus.camera >/dev/null 2>&1
sleep 1

umount_all() {
  for S in 0 1 2 3; do
    for N in 0 1 2 3 4 5 6 7; do
      T=/odm/etc/camera/basictone/lmt/Photo/Sensor$S/LMTLut$N
      [ -e "$T" ] || continue
      i=0
      while [ $i -lt 4 ]; do
        umount "$T" 2>/dev/null || break
        i=$((i+1))
      done
    done
  done
}

# POP 开着时 /odm/etc/camera/basictone 是 /data/adb/pop/basictone 的整目录 bind（bin/pop.sh）。
# 这时对 /odm/.../LMTLutN 做 bind，toybox 会顺带把挂载落到**源路径** /data/adb/pop/... 上，
# 而 /odm 视图里看到的还是 POP 副本那份旧内容 —— 于是"apply 成功、相机却没变"。
# 第 85 轮实测：apply.sh 报 verify ok（它比的是同一个被污染路径），相机读到的仍是旧表。
# 对策：POP 副本存在时，直接把表**复制**进 POP 副本（相机读的就是它），再对 /odm 挂一层兜底。
POP_BASIC=/data/adb/pop/basictone
pop_active() {
  [ -d "$POP_BASIC/lmt/Photo/Sensor0" ] &&
    grep -qF " /odm/etc/camera/basictone " /proc/self/mountinfo 2>/dev/null
}

if [ "$LOOK" = "stock" ]; then
  umount_all
  echo "stock"
else
  [ -f "$SRC" ] || { echo "missing $SRC"; exit 1; }
  umount_all
  chown root:root "$SRC"; chmod 644 "$SRC"
  chcon u:object_r:vendor_configs_file:s0 "$SRC" 2>/dev/null
  OK=0
  # POP 副本是相机真正读的那份：先把它就地改成选中的表（不需要挂载、也不受 bind 传播影响）。
  POP_OK=0
  if pop_active; then
    for S in 0 1 2 3; do
      D=$POP_BASIC/lmt/Photo/Sensor$S
      [ -d "$D" ] || continue
      for N in 0 1 2 3 4 5 6 7; do
        [ -f "$D/LMTLut$N" ] || continue
        umount "$D/LMTLut$N" 2>/dev/null
        cp -f "$SRC" "$D/LMTLut$N" 2>/dev/null && POP_OK=$((POP_OK+1))
        chmod 644 "$D/LMTLut$N" 2>/dev/null
        chcon u:object_r:vendor_configs_file:s0 "$D/LMTLut$N" 2>/dev/null
      done
    done
  fi
  for S in 0 1 2 3; do
    for N in 0 1 2 3 4 5 6 7; do
      T=/odm/etc/camera/basictone/lmt/Photo/Sensor$S/LMTLut$N
      [ -f "$T" ] || continue
      umount "$T" 2>/dev/null
      if $BUSY mount --bind "$SRC" "$T"; then OK=$((OK+1)); fi
    done
  done
  echo "$LOOK mounted $OK/32${POP_OK:+ (pop $POP_OK)}"
fi

# verify the top layer really is what we asked for.
# 第 85 轮：以前只比 /odm 视图，POP 开着时那里正好也是被污染的那份，于是"假 ok"。
# 现在 POP 开着就比相机真正读的 POP 副本。
if [ "$LOOK" = "stock" ]; then
  LEFT=$(mount 2>/dev/null | grep -c 'basictone/lmt/Photo')
  echo "leftover mounts: $LEFT"
else
  WANT=$($BUSY md5sum "$SRC" | cut -d' ' -f1)
  NOW=$($BUSY md5sum /odm/etc/camera/basictone/lmt/Photo/Sensor0/LMTLut0 | cut -d' ' -f1)
  VERDICT=ok
  [ "$NOW" = "$WANT" ] || VERDICT=FAIL
  if pop_active; then
    POPNOW=$($BUSY md5sum "$POP_BASIC/lmt/Photo/Sensor0/LMTLut0" | cut -d' ' -f1)
    [ "$POPNOW" = "$WANT" ] || VERDICT=FAIL
    echo "verify $VERDICT (odm $NOW / pop $POPNOW / want $WANT)"
  else
    echo "verify $VERDICT ($NOW / want $WANT)"
  fi
fi

echo "$LOOK" > "$MODDIR/config/current"
echo "$LOOK" > "$MODDIR/config/applied"
am force-stop com.oplus.camera >/dev/null 2>&1
