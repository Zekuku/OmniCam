#!/system/bin/sh
# OmniCam Hydrogen — 关闭 / 恢复 POP（M1 安全流程）
#
# 推荐入口（同时改期望 flag）：
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/toggle-pop.sh off'
# 只执行迁移、不动期望 flag（daemon 内部用）：
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/pop_off.sh'
#
# 固定顺序（docs/pop-mode-port-plan.md §M1.2）：
#   1) 拿模块锁；daemon 已持锁时用 --locked，避免递归加锁
#   2) 停相机并等进程真的退出（basictone 有活文件时 umount 会 EBUSY）
#   3) 模式库：库里有 retroCamera 行时，先备份到 config/backup/ 并逐文件 md5 复核，
#      再精确删除 mode_data.db / -wal / -shm / -journal（不用通配符、不做 SQL）
#   4) 撤四层 POP 挂载（读 mountinfo，子层先撤，被占用时懒卸载）
#   5) 按开机链恢复 hp / look / master_sat / sc_lut，master_x10 最后收口
#   6) 复核：basictone、filters_lut 不再挂载；unit/feature 不是 /data/adb/pop 来源；库里没有 retroCamera
#   7) 回执：成功写 off；任一步失败写 failed-off + pop_detail=<原因>，并停在那一步
#
# 期望 flag（config/pop）只由 App 或 toggle-pop.sh 改；本脚本不碰它。
set -u

MODDIR=${OMNICAM_MODDIR:-}
[ -n "$MODDIR" ] || MODDIR=$(cd "${0%/*}/.." 2>/dev/null && pwd)
[ -d "${MODDIR:-}/bin" ] || MODDIR=/data/adb/modules/lafa_look

CAM=${OMNICAM_CAMERA_DATA:-/data/user/0/com.oplus.camera}
DB=$CAM/databases/mode_data.db
BK=$MODDIR/config/backup
MOUNTINFO=${OMNICAM_MOUNTINFO:-/proc/self/mountinfo}
UNIT=/odm/etc/camera/config/camera_unit_config
FEATURE=/odm/etc/camera/config/camera_unit_feature_config.protobuf
BASIC=/odm/etc/camera/basictone
FLUT=/odm/etc/camera/filters_lut
MLIB_TARGET=/odm/lib64/libmsnativefilter.so

MODE=off
LOCKED=0
for arg in "$@"; do
  case "$arg" in
    --locked) LOCKED=1 ;;
    --verify-only) MODE=verify ;;
    --layers-only) MODE=layers ;;
    --db-drop) MODE=dbdrop ;;
    *) echo "usage: pop_off.sh [--locked] [--verify-only|--layers-only|--db-drop]" >&2; exit 2 ;;
  esac
done

detail() { printf '%s\n' "$1" > "$MODDIR/config/pop_detail" 2>/dev/null; }
# M1.3: mirror expected/applied/detail where the camera process can read it. Missing the script
# changes nothing (old module build), so the receipt and exit codes below stay authoritative.
sync_state() { [ -x "$MODDIR/bin/pop_state.sh" ] && sh "$MODDIR/bin/pop_state.sh" >/dev/null 2>&1; }
fail_plain() {
  detail "off: $1"
  echo "pop_off: FAILED: $1" >&2
  exit 1
}
fail() {
  echo "failed-off" > "$MODDIR/config/pop_applied" 2>/dev/null
  detail "off: $1"
  sync_state
  echo "pop_off: FAILED: $1" >&2
  exit 1
}
ok() {
  echo off > "$MODDIR/config/pop_applied" 2>/dev/null
  rm -f "$MODDIR/config/pop_detail" 2>/dev/null
  sync_state
  echo "pop_off: done"
  exit 0
}

# ---- 0) 锁 -----------------------------------------------------------------------------------
if [ "$LOCKED" = 0 ]; then
  . "$MODDIR/bin/lifecycle.sh" 2>/dev/null || fail "lifecycle.sh missing"
  lock_module || fail "module lock timeout"
fi

# ---- 1) 停相机 -------------------------------------------------------------------------------
stop_camera() {
  am force-stop com.oplus.camera >/dev/null 2>&1
  i=0
  while [ $i -lt 20 ]; do
    if ! pidof com.oplus.camera >/dev/null 2>&1; then return 0; fi
    sleep 0.5
    i=$((i+1))
  done
  return 1
}

# ---- 2) 模式库 -------------------------------------------------------------------------------
# 备份并复核后才允许删除；任何一步不成立都保留原库。
db_backup() {
  mkdir -p "$BK" 2>/dev/null || { echo "backup dir unavailable"; return 1; }
  stamp=$(date +%Y%m%d-%H%M%S)
  for f in "$DB" "$DB-wal" "$DB-shm" "$DB-journal"; do
    [ -f "$f" ] || continue
    b="$BK/$(basename "$f").$stamp"
    cp -f "$f" "$b" 2>/dev/null || { echo "backup copy failed: $(basename "$f")"; return 1; }
    if [ "$(md5sum "$f" 2>/dev/null | cut -d' ' -f1)" != "$(md5sum "$b" 2>/dev/null | cut -d' ' -f1)" ]; then
      echo "backup verify failed: $(basename "$f")"
      return 1
    fi
  done
  return 0
}

db_drop_exact() {
  rm -f "$DB" "$DB-wal" "$DB-shm" "$DB-journal" 2>/dev/null || { echo "delete failed"; return 1; }
  [ ! -f "$DB" ] || { echo "delete incomplete"; return 1; }
  return 0
}

# 库里还有 retroCamera 行时才需要处理；没有就静默跳过（幂等）。
db_row_present() {
  [ -f "$DB" ] || return 1
  grep -aq retroCamera "$DB" 2>/dev/null
}

# ---- 3) 撤 POP 挂载 --------------------------------------------------------------------------
targets_under() {
  awk -v list="$UNIT $FEATURE $BASIC $FLUT $MLIB_TARGET" '
    BEGIN { n = split(list, t, " "); for (i = 1; i <= n; i++) T[i] = t[i] }
    {
      mp = $5
      for (i = 1; i <= n; i++)
        if (mp == T[i] || index(mp, T[i] "/") == 1) { print mp; break }
    }' "$MOUNTINFO" 2>/dev/null
}

drop_layers() {
  pass=0
  while [ $pass -lt 8 ]; do
    list=$(targets_under | awk -F/ '{ print NF" "$0 }' | sort -rn | cut -d' ' -f2-)
    [ -n "$list" ] || return 0
    progress=0
    for mp in $list; do
      if umount "$mp" 2>/dev/null; then
        progress=1
      elif umount -l "$mp" 2>/dev/null; then
        # 被 cameraserver 等进程 mmap 时普通卸载 EBUSY；懒卸载只从命名空间摘掉。
        echo "pop_off: $mp busy, lazy unmount" >&2
        progress=1
      fi
    done
    [ "$progress" = 1 ] || break
    pass=$((pass+1))
  done
  left=$(targets_under)
  if [ -n "$left" ]; then
    echo "$left"
    return 1
  fi
  return 0
}

# ---- 4) 按开机链恢复（POP 关闭后的正常组合）--------------------------------------------------
restore_chain() {
  [ -f "$MODDIR/config/hp" ] && [ -x "$MODDIR/bin/hp.sh" ] && sh "$MODDIR/bin/hp.sh" >/dev/null 2>&1
  LOOK=$(cat "$MODDIR/config/current" 2>/dev/null)
  if [ -n "${LOOK:-}" ] && [ "$LOOK" != stock ] && [ -x "$MODDIR/bin/apply.sh" ]; then
    sh "$MODDIR/bin/apply.sh" "$LOOK" >/dev/null 2>&1
  fi
  [ -x "$MODDIR/bin/master_sat.sh" ] && sh "$MODDIR/bin/master_sat.sh" on >/dev/null 2>&1
  if [ -x "$MODDIR/bin/sc_lut.sh" ]; then
    if [ -f "$MODDIR/config/sc_lut_off" ]; then
      sh "$MODDIR/bin/sc_lut.sh" off >/dev/null 2>&1
    else
      sh "$MODDIR/bin/sc_lut.sh" on >/dev/null 2>&1
    fi
  fi
  # 唯一最后写者：master_x10 决定 unit/feature 该挂 stock / XPAN 变体。
  [ -x "$MODDIR/bin/master_x10.sh" ] && sh "$MODDIR/bin/master_x10.sh" apply >/dev/null 2>&1
  if [ -x "$MODDIR/bin/hp.sh" ]; then
    if [ -f "$MODDIR/config/hp" ]; then hp_state=on; else hp_state=off; fi
    if sh "$MODDIR/bin/hp.sh" verify "$hp_state" >/dev/null 2>&1; then
      echo "$hp_state" > "$MODDIR/config/hp_applied" 2>/dev/null
    else
      echo "failed-$hp_state" > "$MODDIR/config/hp_applied" 2>/dev/null
    fi
  fi
  rm -f "$MODDIR/config/master_applied" 2>/dev/null
  return 0
}

# ---- 5) 复核 ---------------------------------------------------------------------------------
verify_off() {
  # 2026-12-13（M3.0-α 真机暴露）：restore_chain 会把 SC32Lut 正常重挂到
  # /odm/etc/camera/basictone/lmt/ 下，它们是模块的常规颜色表，不是 POP 残留。旧判据按
  # 「路径在 basictone 下面」一律算残留，导致 off 在开着 SC 表的机器上永远写 failed-off。
  # 现行判据：目标本身被挂（原厂不会挂 basictone/filters_lut）算残留；子路径只在该挂载的
  # 来源属于 POP 暂存目录时才算残留。
  left=$(awk -v b="$BASIC" -v f="$FLUT" '
    { mp = $5; src = $4
      if (mp == b || mp == f) { print mp; next }
      if (index(src, "/pop/") > 0 && (index(mp, b "/") == 1 || index(mp, f "/") == 1)) print mp
    }' "$MOUNTINFO" 2>/dev/null)
  [ -z "$left" ] || { echo "POP layer still mounted: $(echo $left)"; return 1; }

  bad=$(awk -v u="$UNIT" -v t="$FEATURE" '
    { mp = $5
      if ((mp == u || mp == t) && index($4, "/pop")) print mp }' "$MOUNTINFO" 2>/dev/null)
  [ -z "$bad" ] || { echo "POP config still bound: $(echo $bad)"; return 1; }

  badlib=$(awk -v m="$MLIB_TARGET" '$5 == m { print $5 }' "$MOUNTINFO" 2>/dev/null)
  [ -z "$badlib" ] || { echo "POP library still mounted: $(echo $badlib)"; return 1; }

  if db_row_present; then
    echo "mode library still has retroCamera"
    return 1
  fi
  return 0
}

# ---- 分支 ------------------------------------------------------------------------------------
case "$MODE" in
  verify)
    out=$(verify_off)
    [ $? = 0 ] || fail "verify: $out"
    ok
    ;;
  dbdrop)
    # 只做模式库精确重建（pop_on 在四层复核通过后调用）；相机已由调用方停好。
    [ -f "$DB" ] || exit 0
    out=$(db_backup)
    [ $? = 0 ] || fail_plain "mode_db backup: $out"
    out=$(db_drop_exact)
    [ $? = 0 ] || fail_plain "mode_db drop: $out"
    exit 0
    ;;
  layers)
    out=$(drop_layers)
    [ $? = 0 ] || fail_plain "layers left: $out"
    restore_chain
    exit 0
    ;;
esac

# ---- 默认：完整关闭 --------------------------------------------------------------------------
# 期望 flag 还在 = 用户想要开；此时只允许 toggle-pop.sh 先改意图，避免和 daemon 打架。
if [ -f "$MODDIR/config/pop" ]; then
  fail "config/pop still present (expected on); use toggle-pop.sh off"
fi

stop_camera || fail "camera still running"
if db_row_present; then
  out=$(db_backup)
  [ $? = 0 ] || fail "mode_db backup: $out"
  out=$(db_drop_exact)
  [ $? = 0 ] || fail "mode_db drop: $out"
fi
out=$(drop_layers)
[ $? = 0 ] || fail "layers left: $out"
restore_chain
out=$(verify_off)
[ $? = 0 ] || fail "verify: $out"
ok
