#!/system/bin/sh
# OmniCam Hydrogen - 诊断日志采集（第 86 轮）
#
# 目的：别人把日志发过来，能直接定位 bug，而不是靠猜。
# 默认常开、开机就起，用户什么都不用点；导出由 App 打包（local.jiege.ui.LogExport）。
#
# 为什么不沿用旧的 `logcat -d -b main -t 20000`：
#   真机实测 main buffer 只有 256 KiB，被 SatelliteController / QmiClient 这类电话日志塞满，
#   相机相关行只剩三十几行 —— 相机开机那段早被冲掉了。所以这里做两件事：
#     1) 按关键词过滤，只留相机/模块相关的行（同样的空间能装下几十倍的时间跨度）；
#     2) 后台常驻录制到 /data/adb/lafa_logs/，App 不开也在录。
#
# 落盘：/data/adb/lafa_logs/（持久，重启不清；模块卸载时由 uninstall.sh 清掉）
#   cam.log          相机相关 logcat（4 MiB × 3 滚动）
#   crash.log        crash buffer，Java 崩溃（4 MiB × 3 滚动）
#   events.log       events buffer，相机服务连接/断开（1 MiB × 2）
#   tombstones/      含 camera 的 native 崩溃记录（只留最新 5 份）
#   dmesg.log        内核里 camera/isp 相关的行（每次开机重写）
#   mounts.log       挂载快照，带时间戳（开机 + 切换后 + 每 10 分钟追加）
#   camservice.log   dumpsys media.camera 的事件日志（每 5 分钟）
#   photos.log       最新照片的文件名/尺寸/字节数（每 5 分钟）
#   env.txt          环境快照（版本/机型/系统/开关）
#
# 按写入字节轮转，由写入进程先关闭文件再移动，避免旧文件改名后继续接收新日志。
#
# usage: logs.sh start|stop|status|snapshot|rotate|grab|clear

set -u
umask 077
MODDIR=$(cd "${0%/*}/.." && pwd)
DIR=/data/adb/lafa_logs
SELF="$MODDIR/bin/logs.sh"
MAX_KB=4096
KEEP=2

# 相机/模块相关关键词。改这里时同步改 App 侧「怎么读.txt」的说明。
# 只留相机链路自己的标签。第一版用过 'oplus\.camera' 这种"包名/路径"式关键词，
# 结果把启动器、任务管理器的 Intent 日志也抓进来（ActivityTaskManager: pre-Filtered:[... com.oplus.camera ...]），
# 真机实测 67 KB 里一半是噪音。改成按 tag 前缀匹配。
PATTERN='APS_ALOG|BasicTone|CombineLut|MeisheFilter|MeisheRender|IPU_BaseProcessUnit|IPU_Filter|PREVIEW_FB_JNI|faceBeauty|FaceBeauty|ApsProcessor|CaptureRequest|capture_defer|libAlgoInterface|LafaLook|PopPort|PopGlow|PopTrace|PopPreviewSplit|NaturalMode|MasterGrain|HighPixel|TiltShift|RicohGr|retroCamera|OplusCameraManagerGlobal|CameraService|Camera3Device|camera_device|CameraProvider'

say() { echo "logs: $*" >&2; }

private_dir() {
  [ -d "$1" ] && [ ! -L "$1" ] && [ "$(stat -c '%u:%a' "$1")" = 0:700 ]
}

ensure_dir() {
  if ! private_dir "$DIR"; then
    if [ -e "$DIR" ] || [ -L "$DIR" ]; then
      stop_legacy_workers || return 1
      archive=$(mktemp -d "$DIR.previous.XXXXXX") || return 1
      mv "$DIR" "$archive/" || return 1
      say "previous logs saved outside the active log directory: $archive"
    fi
    mkdir "$DIR" || return 1
  fi
  if [ ! -e "$DIR/tombstones" ] && [ ! -L "$DIR/tombstones" ]; then
    mkdir "$DIR/tombstones" || return 1
  fi
  private_dir "$DIR/tombstones"
}

# ------------------------------------------------------------------ 滚动
rotate_one() {
  F=$1
  [ -f "$F" ] || return 1
  # 单位是块（1 KiB）；stat -c %s 给字节
  SZ=$(stat -c %s "$F" 2>/dev/null || echo 0)
  [ "$SZ" -gt $((MAX_KB * 1024)) ] || return 1
  I=$KEEP
  while [ "$I" -ge 1 ]; do
    P=$((I - 1))
    [ "$P" = 0 ] && SRC="$F" || SRC="$F.$P"
    DST="$F.$I"
    [ -f "$SRC" ] && mv -f "$SRC" "$DST" 2>/dev/null
    I=$((I - 1))
  done
  : > "$F" 2>/dev/null
  say "rotated ${F##*/}"
}

# Validate process identity before signalling a group. The worker is its session leader.
process_in_group() {
  case "$1" in ''|*[!0-9]*|0|1) return 1 ;; esac
  local proc_stat
  proc_stat=$(cat "/proc/$1/stat" 2>/dev/null) || return 1
  set -- "$2" ${proc_stat##*) }
  [ "${2:-Z}" != Z ] && [ "${4:-}" = "$1" ] && [ "${5:-}" = "$1" ]
}

worker_group() { process_in_group "$1" "$1"; }

read_worker() {
  private_dir "$DIR" || return 1
  [ -f "$DIR/.worker.pid" ] && [ ! -L "$DIR/.worker.pid" ] || return 1
  read -r worker camera_writer crash_writer < "$DIR/.worker.pid" || return 1
  worker_group "$worker" || return 1
  [ "$(tr '\0' ' ' 2>/dev/null < "/proc/$worker/cmdline")" = "/system/bin/sh $SELF worker " ]
}

running() {
  read_worker || return 1
  process_in_group "$camera_writer" "$worker" && process_in_group "$crash_writer" "$worker"
}

stop_worker_group() {
  local pid=$1 attempt=0
  worker_group "$pid" || return 0
  kill -s TERM -- "-$pid" || return 1
  while worker_group "$pid"; do
    [ "$attempt" -lt 5 ] || { say "capture worker $pid did not stop"; return 1; }
    sleep 1
    attempt=$((attempt + 1))
  done
}

stop_legacy_workers() {
  local pid
  for pid in $(pgrep -f -x '/system/bin/sh /data/adb/lafa_logs/\.worker\.sh'); do
    stop_worker_group "$pid" || return 1
  done
}

stop_capture() {
  if read_worker; then
    stop_worker_group "$worker" || return 1
  fi
  if private_dir "$DIR"; then
    rm -f "$DIR/.worker.pid" || return 1
  fi
  stop_legacy_workers || return 1
  say "capture stopped"
}

# ------------------------------------------------------------------ 快照
snapshot() {
  {
    echo "===== $(date '+%Y-%m-%d %H:%M:%S') uptime=$(cut -d' ' -f1 /proc/uptime)s ====="
    sh "$MODDIR/bin/status.sh" 2>/dev/null
    echo
  } >> "$DIR/mounts.log" || return 1
  L=$(wc -l < "$DIR/mounts.log" 2>/dev/null || echo 0)
  if [ "$L" -gt 2000 ]; then
    tail -n 1500 "$DIR/mounts.log" > "$DIR/.mounts.tmp" 2>/dev/null &&
      mv -f "$DIR/.mounts.tmp" "$DIR/mounts.log" 2>/dev/null
  fi
  say "mount snapshot appended"
}

env_snapshot() {
  {
    echo "时间       $(date '+%Y-%m-%d %H:%M:%S')"
    echo "开机秒数   $(cut -d' ' -f1 /proc/uptime)"
    echo "模块版本   $(grep '^version=' "$MODDIR/module.prop" 2>/dev/null | cut -d= -f2)"
    echo "机型       $(getprop ro.product.model) ($(getprop ro.product.device))"
    echo "系统       Android $(getprop ro.build.version.release) SDK $(getprop ro.build.version.sdk)"
    echo "构建       $(getprop ro.build.display.id)"
    echo "指纹       $(getprop ro.build.fingerprint)"
    echo "内核       $(uname -r)"
    echo "相机版本   $(dumpsys package com.oplus.camera 2>/dev/null | grep -m1 versionName | tr -d ' ')"
    echo "相册版本   $(dumpsys package com.coloros.gallery3d 2>/dev/null | grep -m1 versionName | tr -d ' ')"
    echo "当前 look  $(cat "$MODDIR/config/current" 2>/dev/null)"
    echo "开关       pop=$([ -f "$MODDIR/config/pop" ] && echo on || echo off) hp=$([ -f "$MODDIR/config/hp" ] && echo on || echo off) wide21=$([ -f "$MODDIR/config/wide21" ] && echo on || echo off) sc_off=$([ -f "$MODDIR/config/sc_lut_off" ] && echo on || echo off)"
  } > "$DIR/env.txt" 2>/dev/null
}

grab_tombstones() {
  N=0
  for F in $(ls -t /data/tombstones/tombstone_* 2>/dev/null | grep -v '\.pb$' | head -12); do
    [ "$N" -ge 5 ] && break
    head -3 "$F" 2>/dev/null | grep -qiE 'camera|provider' || continue
    B=${F##*/}
    if [ ! -f "$DIR/tombstones/$B" ] || [ "$F" -nt "$DIR/tombstones/$B" ]; then
      # Android 会重用 tombstone 编号，保留源文件时间才能识别同名的新崩溃。
      TS=$(mktemp "$DIR/tombstones/.copy.XXXXXX") || return 1
      if ! head -n 3000 "$F" > "$TS" || ! touch -r "$F" "$TS" || ! mv -f "$TS" "$DIR/tombstones/$B"; then
        rm -f "$TS"
        return 1
      fi
    fi
    N=$((N + 1))
  done
  ls -t "$DIR/tombstones"/tombstone_* 2>/dev/null | tail -n +6 | while read -r OLD; do
    rm -f "$OLD" 2>/dev/null
  done
}

grab_dmesg() {
  dmesg 2>/dev/null | grep -iE 'camera|cam_|msm_isp|aps|camss' > "$DIR/dmesg.log" 2>/dev/null
}

grab_camservice() {
  dumpsys media.camera 2>/dev/null | sed -n '/Camera service events log/,/^$/p' \
    > "$DIR/camservice.log" 2>/dev/null
}

# 照片只记名字/大小/时间：尺寸和 EXIF 由 App 导出时用 Android API 解析（更可靠）。
grab_photos() {
  # 文件名里可能有中文和点（"AGC_20261009_180545450.理光负片.jpg"），
  # 一行一个用 while read 读，别用 for $(ls) —— 会被空格/特殊字符拆开。
  ls -t /sdcard/DCIM/Camera/*.jpg 2>/dev/null | head -8 > "$DIR/.ph.tmp" 2>/dev/null
  {
    while IFS= read -r F; do
      [ -n "$F" ] || continue
      printf '%s  %s B  %s\n' "$(basename "$F")" \
        "$(stat -c %s "$F" 2>/dev/null || echo 0)" \
        "$(stat -c %y "$F" 2>/dev/null | cut -d. -f1)"
    done < "$DIR/.ph.tmp"
  } > "$DIR/photos.log" 2>/dev/null
  rm -f "$DIR/.ph.tmp" 2>/dev/null
}

record_log() {
  local file=$1 size
  size=$(stat -c %s "$file" 2>/dev/null) || size=0
  LC_ALL=C awk -v file="$file" -v pattern="$2" -v size="$size" \
    -v limit="$((MAX_KB * 1024))" -v keep="$KEEP" -f "$MODDIR/bin/rotate_logs.awk"
}

capture_worker() {
  private_dir "$DIR" && worker_group "$$" || return 1
  # Both logcat pipelines belong to this worker's private session.
  ( logcat -b main,system -v threadtime 2>/dev/null | record_log "$DIR/cam.log" "$PATTERN" ) &
  camera_writer=$!
  ( logcat -b crash -v threadtime 2>/dev/null | record_log "$DIR/crash.log" "" ) &
  crash_writer=$!
  if ! printf '%s %s %s\n' "$$" "$camera_writer" "$crash_writer" > "$DIR/.worker.pid"; then
    kill -s TERM -- "-$$"
    return 1
  fi

  T=0
  while kill -0 "$camera_writer" "$crash_writer" 2>/dev/null; do
    sleep 60
    T=$((T + 60))
    [ -d "$MODDIR" ] && [ ! -f "$MODDIR/config/logs_off" ] || break
    [ $((T % 300)) -eq 0 ] && sh "$SELF" grab
    [ $((T % 600)) -eq 0 ] && sh "$SELF" snapshot
  done
  # A config change outside the controller or a failed writer must stop both pipelines.
  kill -s TERM -- "-$$"
}

start_capture() {
  if [ -f "$MODDIR/config/logs_off" ]; then
    say "disabled by config/logs_off"
    return 0
  fi
  ensure_dir || return 1
  running && { say "already recording"; return 0; }
  stop_capture || return 1
  env_snapshot
  snapshot
  grab_dmesg
  grab_tombstones
  grab_camservice
  grab_photos

  setsid /system/bin/sh "$SELF" worker </dev/null >/dev/null 2>&1 7>&- &
  local start_pid=$! attempt=0
  while [ "$attempt" -lt 5 ]; do
    sleep 1
    if running; then
      say "started (dir $DIR)"
      return 0
    fi
    attempt=$((attempt + 1))
  done
  if [ "${worker:-}" = "$start_pid" ] && read_worker; then
    stop_worker_group "$start_pid"
  fi
  say "capture did not start"
  return 1
}

# Serialize rotation, clearing, migration and start/stop. The detached worker does not retain the lock.
case "${1:-start}" in
  start|stop|enable|disable|rotate|clear|grab|snapshot)
    exec 7>"$DIR.lock" || exit 1
    flock -n 7 || { say "capture command already in progress"; exit 1; }
    ;;
esac

case "${1:-start}" in
  start)
    start_capture
    ;;
  worker)
    capture_worker
    ;;
  stop)
    stop_capture
    ;;
  disable)
    touch "$MODDIR/config/logs_off" || exit 1
    stop_capture || exit 1
    say "disabled (config/logs_off)"
    ;;
  enable)
    if [ -f "$MODDIR/config/logs_off" ]; then
      rm -f "$MODDIR/config/logs_off" || exit 1
      if ! start_capture; then
        touch "$MODDIR/config/logs_off"
        exit 1
      fi
    else
      start_capture || exit 1
    fi
    say "enabled"
    ;;
  rotate)
    running && { say "active writers rotate their own files"; exit 0; }
    ensure_dir || exit 1;
    rotate_one "$DIR/cam.log"
    rotate_one "$DIR/crash.log"
    ;;
  clear)
    # 「清除日志」：先停录制（文件被 logcat 打开着，直接删会留下已删除但仍写入的句柄），
    # 清空目录，再按开关状态决定是否恢复采集。mounts.log 的快照历史也一并清掉。
    stop_capture || exit 1
    ensure_dir || exit 1
    for entry in "$DIR"/* "$DIR"/.[!.]*; do
      [ -e "$entry" ] || [ -L "$entry" ] || continue
      [ "$entry" = "$DIR/tombstones" ] && continue
      rm -f "$entry" || exit 1
    done
    rm -rf "$DIR/tombstones" || exit 1
    say "cleared all logs"
    if [ ! -f "$MODDIR/config/logs_off" ]; then
      start_capture || exit 1
    fi
    ;;
  grab)
    ensure_dir || exit 1
    grab_tombstones || exit 1
    grab_camservice
    grab_photos
    ;;
  status)
    if running; then echo "recording"; else echo "stopped"; fi
    if [ -f "$MODDIR/config/logs_off" ]; then echo "capture=disabled"; else echo "capture=enabled"; fi
    echo "dir=$DIR"
    if private_dir "$DIR"; then ls -lh "$DIR" 2>/dev/null | head -14; fi
    ;;
  snapshot)
    ensure_dir || exit 1
    snapshot
    ;;
  *)
    echo "usage: $0 start|stop|enable|disable|status|snapshot|rotate|grab|clear" >&2
    exit 1
    ;;
esac
