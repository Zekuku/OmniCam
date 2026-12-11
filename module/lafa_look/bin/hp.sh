#!/system/bin/sh
# 哈苏超清：把带 live_photo 特性的 feature protobuf 挂到相机配置上。
#
# 目标：/odm/etc/camera/config/camera_unit_feature_config.protobuf
#   - 开（config/hp 存在）：挂 payload/hp/camera_unit_feature_config.protobuf
#     （= POP 的 feature_retro6 + high_pixel_mode/common 里一条 live_photo Feature）
#   - 关：撤掉我们这一层（下面若是 POP 的挂载会露出来，否则回到原厂文件）
#
# 需要在全局 mount namespace 里跑（service.sh 里就是；手动跑要 `su -M`）。
set -u
MODDIR=$(cd "${0%/*}/.." && pwd)
TARGET=/odm/etc/camera/config/camera_unit_feature_config.protobuf
SRC=$MODDIR/payload/hp/camera_unit_feature_config.protobuf
FLAG=$MODDIR/config/hp
MOUNTED=$MODDIR/config/hp_mounted

# Check the feature table visible after all shared mounts have settled. SAT includes
# the HP live feature in both settings; the APK separately gates the HP vendor tags.
verify() {
  case "$1" in on|off) ;; *) return 2 ;; esac
  if [ ! -f "$TARGET" ] || [ ! -r "$TARGET" ]; then
    echo "hp $1: feature table unavailable"
    return 1
  fi
  if cmp -s "$MODDIR/payload/master_sat/${TARGET##*/}" "$TARGET"; then
    echo "hp $1: shared SAT feature table verified"
    return 0
  fi
  if cmp -s "$SRC" "$TARGET"; then
    if [ "$1" = on ]; then
      echo "hp on: HP feature table verified"
      return 0
    fi
    echo "hp off: dedicated HP feature table is still active"
    return 1
  fi
  if [ "$1" = off ]; then
    if cmp -s "$MODDIR/payload/pop_seed/${TARGET##*/}" "$TARGET"; then
      echo "hp off: POP feature table verified"
      return 0
    fi
    if grep -qF " $TARGET " /proc/self/mountinfo; then
      :
    elif [ "$?" = 1 ]; then
      echo "hp off: no feature table bind"
      return 0
    fi
  fi
  echo "hp $1: unexpected feature table"
  return 1
}

if [ "${1:-}" = verify ]; then
  verify "${2:-}"
  exit $?
fi

drop_ours() {
  # 只撤我们自己这一层：下面可能还叠着 POP 的 feature 挂载，不能一起拔掉。
  # 顶层大小 == 我们的 payload 才说明最上面是我们的层。
  # 同尺寸不等于同一份内容（原厂表可能恰好同长）；能比内容就比内容。
  if [ -f "$SRC" ] && [ -f "$TARGET" ] && cmp -s "$SRC" "$TARGET"; then
    umount "$TARGET" 2>/dev/null
  fi
  rm -f "$MOUNTED"
}

if [ -f "$FLAG" ]; then
  [ -f "$SRC" ] || { echo "hp: payload missing"; exit 1; }
  chcon u:object_r:vendor_configs_file:s0 "$SRC" 2>/dev/null
  chmod 644 "$SRC" 2>/dev/null
  # 已经有我们的层就别再叠（bind 会叠很多层）
  if [ -f "$MOUNTED" ] && [ -f "$TARGET" ] && cmp -s "$SRC" "$TARGET"; then
    echo "hp: already mounted"
    exit 0
  fi
  mount --bind "$SRC" "$TARGET" && touch "$MOUNTED" && echo "hp: mounted $(stat -c %s "$SRC") B"
else
  drop_ours
  echo "hp: off"
fi
