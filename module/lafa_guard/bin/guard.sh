#!/system/bin/sh
# OmniCam SELinux 标签守卫
# 规则：
#   1. 只修白名单目录；永不 restorecon -R /data；
#   2. 不碰模块 payload（那里的 vendor_configs_file 是模块自己设的）；
#   3. 二级递归只做只读检查，带超时，不阻塞开机。

umask 077
GUARD=/data/adb/lafa_guard
LOG="$GUARD/guard.log"
SNAPS="$GUARD/snapshots"

# 一级：目录自身，开机快检快修
L1="/data/system /data/misc /data/user /data/user/0 /data/user_de/0 /data/adb /data/adb/modules /data/vendor /data/vendor_ce /data/vendor_de"

# 二级：只读检查的子树（不含 /data/adb/modules）
L2="/data/system /data/misc /data/user/0"

# 永不触碰（模块 payload 与临时目录）
SKIP="/data/adb/modules/lafa_look /data/adb/modules/lafa_guard /data/local/tmp"

log() { echo "$(date '+%F %T') $*" >> "$LOG"; }

is_skip() {
  for s in $SKIP; do
    case "$1" in
      "$s"|"$s"/*) return 0 ;;
    esac
  done
  return 1
}

count_pending() {
  # Android libselinux only reports pending relabels with -v and uses stderr.
  {
    "$@" 2>&1
    printf 'omnicam: restorecon exit %s\n' "$?"
  } | awk '
    /^SELinux: Relabeling / { count++; next }
    /^omnicam: restorecon exit [0-9]+$/ { completed=1; if ($NF != 0) failed=1; next }
    NF { print > "/dev/stderr"; failed=1 }
    END { if (!completed || failed) exit 1; print count+0 }
  '
}

pending() { count_pending restorecon -n -v "$1"; }

pending_deep() { count_pending timeout 180 restorecon -n -v -R -F -D "$1"; }

fix_one() { restorecon "$1"; }

cmd_early() {
  mkdir -p "$GUARD" || return 1
  bad=0
  failed=0
  for p in $L1; do
    [ -e "$p" ] || continue
    is_skip "$p" && continue
    if ! n=$(pending "$p"); then
      log "early: check failed $p"
      failed=1
      continue
    fi
    [ "$n" = "0" ] && continue
    bad=$((bad + 1))
    if fix_one "$p" && [ "$(pending "$p")" = "0" ]; then
      log "early: fixed $p ($n)"
    else
      log "early: repair failed $p"
      failed=1
    fi
  done
  [ "$bad" = "0" ] && [ "$failed" = "0" ] && log "early: clean"
  return "$failed"
}

cmd_deep() {
  mkdir -p "$GUARD" || return 1
  failed=0
  for p in $L2; do
    [ -e "$p" ] || continue
    is_skip "$p" && continue
    if ! n=$(pending_deep "$p"); then
      log "deep: $p check failed"
      failed=1
    elif [ "$n" = "0" ]; then
      log "deep: $p clean"
    else
      log "deep: $p labels differ ($n); no changes made"
    fi
  done
  return "$failed"
}

print_check() {
  local label_count
  if ! label_count=$("$1" "$2"); then
    printf '%-26s ERROR\n' "$2"
    return 1
  fi
  printf '%-26s %s\n' "$2" "$label_count"
}

cmd_check() {
  failed=0
  for p in $L1; do
    [ -e "$p" ] || continue
    is_skip "$p" && continue
    print_check pending "$p" || failed=1
  done
  echo "--- deep ---"
  for p in $L2; do
    [ -e "$p" ] || continue
    is_skip "$p" && continue
    print_check pending_deep "$p" || failed=1
  done
  return "$failed"
}

cmd_fix() {
  local status=0
  cmd_early || status=1
  cmd_deep || status=1
  return "$status"
}

valid_tag() {
  case "$1" in
    ''|.|..|*[!A-Za-z0-9._-]*) return 1 ;;
  esac
  [ "${#1}" -le 64 ]
}

trusted_dir() {
  [ -d "$1" ] && [ ! -L "$1" ] || return 1
  case "$(stat -c '%u:%a' "$1")" in
    0:[1-7][0145][0145]) return 0 ;;
    *) return 1 ;;
  esac
}

valid_entry() {
  case "$1" in
    u:object_r:*:s[0-9]*) ;;
    *) return 1 ;;
  esac
  local allowed
  for allowed in $L1; do
    [ "$2" = "$allowed" ] && return 0
  done
  return 1
}

cmd_backup() (
  tag=${1:-manual-$(date +%Y%m%d-%H%M%S)}
  valid_tag "$tag" || { echo "备份名无效: $tag" >&2; return 2; }
  out="$SNAPS/$tag"
  [ ! -L "$GUARD" ] && [ ! -L "$SNAPS" ] && [ ! -L "$out" ] || return 1
  mkdir -p "$out" || return 1
  trusted_dir "$GUARD" && trusted_dir "$SNAPS" && trusted_dir "$out" || return 1
  tmp=$(mktemp "$out/.labels.XXXXXX") || return 1
  trap 'rm -f "$tmp"' EXIT
  trap 'exit 1' HUP INT TERM
  for path in $L1; do
    [ -e "$path" ] || continue
    is_skip "$path" && continue
    entry=$(ls -Zd "$path") || { echo "备份失败，无法读取标签: $path" >&2; return 1; }
    read -r ctx recorded_path extra <<EOF
$entry
EOF
    if [ "$recorded_path" != "$path" ] || [ -n "$extra" ] || ! valid_entry "$ctx" "$path"; then
      echo "备份失败，标签记录无效: $path" >&2
      return 1
    fi
    printf '%s %s\n' "$ctx" "$path" >> "$tmp" || return 1
  done
  [ -s "$tmp" ] || { echo "备份失败，没有可保存的标签" >&2; return 1; }
  [ ! -L "$out/labels.txt" ] && [ ! -d "$out/labels.txt" ] || return 1
  mv -f "$tmp" "$out/labels.txt" || return 1
  log "backup: $tag"
  echo "$out"
)

cmd_restore() {
  tag=$1
  valid_tag "$tag" || { echo "用法: guard.sh restore <备份名>" >&2; return 2; }
  trusted_dir "$GUARD" && trusted_dir "$SNAPS" && trusted_dir "$SNAPS/$tag" || return 2
  f="$SNAPS/$tag/labels.txt"
  [ -f "$f" ] && [ ! -L "$f" ] || { echo "没有有效备份: $tag" >&2; return 2; }
  # 只读取一次，避免校验后同名备份被替换。
  entries=$(cat "$f") || return 1
  [ -n "$entries" ] || { echo "备份为空: $tag" >&2; return 2; }
  while read -r ctx path extra; do
    if [ -n "$extra" ] || ! valid_entry "$ctx" "$path"; then
      echo "备份标签或路径无效: $path" >&2
      return 2
    fi
  done <<EOF
$entries
EOF

  failed=0
  while read -r ctx path; do
    if chcon -h "$ctx" "$path"; then
      log "restore: $path -> $ctx"
    else
      log "restore: failed $path"
      echo "还原失败: $path" >&2
      failed=1
    fi
  done <<EOF
$entries
EOF
  return "$failed"
}

cmd_status() {
  echo "== 最近日志 =="
  tail -20 "$LOG" 2>/dev/null || echo "(还没有日志)"
  echo
  echo "== 备份 =="
  ls "$SNAPS" 2>/dev/null || echo "(还没有备份)"
}

case "$1" in
  early) cmd_early ;;
  deep) cmd_deep ;;
  check) cmd_check ;;
  fix) cmd_fix ;;
  backup) shift; cmd_backup "$1" ;;
  restore) shift; cmd_restore "$1" ;;
  status) cmd_status ;;
  *)
    echo "用法: guard.sh early|deep|check|fix|backup <标签>|restore <标签>|status"
    exit 2
    ;;
esac
