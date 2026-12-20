#!/system/bin/sh
# OmniCam Hydrogen - SAT 大师（默认常驻，2026-11-12 第五十八轮·续四十二）
#
# 背景：lafa 原厂的专业/大师走单摄（professional_case = var_camera），一加 15 走 SAT
# （rear_sat 多摄融合）。把一加 15 的两处配置差异搬过来，大师才能以 APS_CAPMODE_MASTER(33)
# 真正出片；再给 feature 表补 live_photo / capture_defer，大师下才有实况。
#
# 挂两份（bind mount，不改 /odm 原文件）：
#   /odm/etc/camera/config/camera_unit_config
#     <- payload/master_sat/camera_unit_config（POP 版为底：mode_type_list.rear_sat 加
#        professional_mode，professional_case / professional_hqraw_case 换成 SAT 组合）
#   /odm/etc/camera/config/camera_unit_feature_config.protobuf
#     <- payload/master_sat/camera_unit_feature_config.protobuf（POP+HP 版为底：
#        professional_mode/common 补 live_photo + capture_defer，ctype 49 补 hdr_all_route）
#
# 顺序：pop.sh / hp.sh 会整文件重挂这两份，所以 SAT 必须最后挂 —— pop.sh 末尾会调本脚本，
# service.sh 开机段也调一次；daemon 重跑 pop.sh 时由 pop.sh 末尾那行兜住。
# 注意（2026-11-12 踩到的坑）：不要在目标已经是「文件 bind 挂载」时再用 toybox mount 叠一层，
# 它会在被挂文件的源路径上也多挂一层（把我们的 payload 盖掉）。所以本脚本先 drop 再 bind，
# 并在开头把 payload 路径上的误挂清掉。
#
# 每次运行的记录写在 config/master_sat.log（开机后可据此确认尺寸/md5）。
#
# usage: master_sat.sh on|off
set -u
MODDIR=$(cd "${0%/*}/.." && pwd)
DIR=$MODDIR/payload/master_sat
UNIT_SRC=$DIR/camera_unit_config
FEAT_SRC=$DIR/camera_unit_feature_config.protobuf
# XPAN（第 128 轮）：unit 配置是整文件 bind，不能叠层（bind-on-bind 会落到源文件上把 payload
# 盖掉），所以按开关换「整份文件」而不是加一层：
#   config/xpan 在 -> payload/xpan/camera_unit_config（= SAT 版 + rear_main.xpan_mode
#                    + mode_operation_mode.xpan_mode=80AC + usecase_info.xpan_case）
#   config/xpan 不在 -> payload/master_sat/camera_unit_config（SAT 版原样）
# 切换由 bin/xpan.sh 负责（它会先停相机、切完再删 mode_data.db 让相机重建入口行）。
if [ -f "$MODDIR/config/xpan" ] && [ -f "$MODDIR/payload/xpan/camera_unit_config" ]; then
  UNIT_SRC=$MODDIR/payload/xpan/camera_unit_config
fi
UNIT_T=/odm/etc/camera/config/camera_unit_config
FEAT_T=/odm/etc/camera/config/camera_unit_feature_config.protobuf
BUSY=/data/adb/ksu/bin/busybox
LOG=$MODDIR/config/master_sat.log

log() {
  echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG" 2>/dev/null
}

# 和 pop.sh 的 drop() 一样：bind 会叠层，挂之前先卸最多 4 层，防止越挂越深。
drop() {
  i=0
  while [ $i -lt 4 ]; do
    umount "$1" 2>/dev/null || break
    i=$((i+1))
  done
}

prep() {
  chown root:root "$1" 2>/dev/null
  chmod 644 "$1" 2>/dev/null
  chcon u:object_r:vendor_configs_file:s0 "$1" 2>/dev/null
}

md5_of() {
  md5sum "$1" 2>/dev/null | cut -d' ' -f1
}

bind_one() {
  if $BUSY mount --bind "$1" "$2" 2>/dev/null; then return 0; fi
  mount --bind "$1" "$2"
}

# 幂等：目标内容已经是我们的（cmp 会透过 bind 读源文件）就不再动，避免把下面 POP/HP 的层卸掉。
mount_one() {
  SRC=$1
  T=$2
  NAME=$3
  if [ ! -f "$SRC" ]; then
    log "$NAME skip: payload missing"
    return 0
  fi
  prep "$SRC"
  if [ -f "$T" ] && cmp -s "$SRC" "$T" 2>/dev/null; then
    log "$NAME already $(stat -c %s "$T" 2>/dev/null) B md5=$(md5_of "$T")"
    return 0
  fi
  drop "$T"
  bind_one "$SRC" "$T" || { log "$NAME bind failed"; return 1; }
  # 校验：目标读出来必须和 payload 一致（bind-on-bind 的坑就是在这里暴露的）。
  A=$(md5_of "$SRC")
  B=$(md5_of "$T")
  if [ -n "$A" ] && [ "$A" = "$B" ]; then
    log "$NAME mounted $(stat -c %s "$SRC" 2>/dev/null) B md5=$A"
    return 0
  fi
  log "$NAME MISMATCH src=$A target=$B -> retry"
  drop "$T"
  bind_one "$SRC" "$T"
  A=$(md5_of "$SRC")
  B=$(md5_of "$T")
  if [ -n "$A" ] && [ "$A" = "$B" ]; then
    log "$NAME mounted (retry) $(stat -c %s "$SRC" 2>/dev/null) B md5=$A"
    return 0
  fi
  log "$NAME STILL MISMATCH src=$A target=$B"
  return 1
}

# 只撤我们自己这一层：顶层内容 == 我们的 payload 才卸（下面可能是 POP/HP 的挂载）。
unmount_one() {
  SRC=$1
  T=$2
  NAME=$3
  if [ -f "$SRC" ] && [ -f "$T" ] && cmp -s "$SRC" "$T" 2>/dev/null; then
    umount "$T" 2>/dev/null && log "$NAME dropped"
  else
    log "$NAME not ours, left alone"
  fi
}

# 防御：payload 自己绝不该是挂载点。真出现（别人在文件 bind 之上又叠了一层），先清掉，
# 否则后面 bind 出去的其实是别人盖在 payload 上的内容。
clear_self_mounts() {
  for f in "$DIR/camera_unit_config" "$MODDIR/payload/xpan/camera_unit_config" "$FEAT_SRC"; do
    i=0
    while [ $i -lt 4 ]; do
      umount "$f" 2>/dev/null || break
      log "cleared stray mount on ${f##*/}"
      i=$((i+1))
    done
  done
}

case "${1:-}" in
  on)
    : > "$LOG" 2>/dev/null
    touch "$LOG" 2>/dev/null
    log "master_sat on (pop/hp 之后, xpan=$([ -f "$MODDIR/config/xpan" ] && echo on || echo off))"
    clear_self_mounts
    mount_one "$UNIT_SRC" "$UNIT_T" unit_config
    mount_one "$FEAT_SRC" "$FEAT_T" feature_config
    log "done"
    ;;
  off)
    unmount_one "$UNIT_SRC" "$UNIT_T" unit_config
    unmount_one "$FEAT_SRC" "$FEAT_T" feature_config
    ;;
  *)
    echo "usage: $0 on|off"
    exit 1
    ;;
esac
