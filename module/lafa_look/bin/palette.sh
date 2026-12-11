#!/system/bin/sh
# Palette chain (X9U/QTI). post-fs-data binds libraries before camera loads;
# service.sh applies configs, BasicTone data and SDK, then enables capture.
set -u
MODDIR=$(cd "${0%/*}/.." && pwd)
P=$MODDIR/payload/palette
MANIFEST=$MODDIR/bin/palette-files.txt
D=/data/adb/lafa_palette
CAM=/data/user/0/com.oplus.camera
CFG=/odm/etc/camera/config
BT=/odm/etc/camera/basictone
LIB=/odm/lib64
STAMP=$MODDIR/config/palette_applied
ON=$CAM/files/jiege/palette_capture_on
OFF=$CAM/files/jiege/palette_capture_off
SDK=$CAM/files/jiege/ipu/x10_palette_sdk.dex
LIBRARIES="libBasicTonePhotoX9.so libBasicTonePhotoX10.so libAlgoInterface.so libBasicTonePhoto.so"
CONFIGS="oplus_camera_config oplus_camera_algo_switch_config oplus_camera_preview_decision_config.json"

log() { echo "palette: $*"; }
fail() { log "$*" >&2; return 1; }

wants_palette() {
  [ -f "$MODDIR/config/palette_on" ] && [ ! -f "$MODDIR/config/palette_off" ]
}

check_payload() {
  [ -s "$MANIFEST" ] || { fail "missing $MANIFEST"; return 1; }
  while IFS= read -r path; do
    [ -f "$P/$path" ] && [ -s "$P/$path" ] && [ -r "$P/$path" ] ||
      { fail "missing, empty or unreadable payload: $path"; return 1; }
  done < "$MANIFEST"
}

# mountinfo reports /data/adb files with an /adb root prefix.
top_source() { awk -v t="$1" '$5==t {s=$4} END{print s}' /proc/self/mountinfo; }
norm() { case "$1" in /adb/*) printf '/data%s' "$1" ;; *) printf '%s' "$1" ;; esac; }
is_ours() { [ "$(norm "$(top_source "$2")")" = "$1" ]; }

bind_file() {
  local src=$1 dst=$2 ctx=$3
  if ! is_ours "$src" "$dst"; then
    chmod 644 "$src" && chcon "$ctx" "$src" && mount --bind "$src" "$dst" ||
      { fail "bind failed: $dst"; return 1; }
  fi
  is_ours "$src" "$dst" || fail "bind verification failed: $dst"
}

mount_libs() {
  local lib
  for lib in $LIBRARIES; do
    # Only the two shim backends may need placeholders. Bind them before the shim.
    case "$lib" in
      libBasicTonePhotoX9.so|libBasicTonePhotoX10.so)
        [ -e "$LIB/$lib" ] || touch "$LIB/$lib" || return 1
        ;;
    esac
    bind_file "$P/libs/$lib" "$LIB/$lib" u:object_r:same_process_hal_file:s0 || return 1
  done
}

# MF-1: when the M1.1b master candidate owns the algo config, do not bind palette's
# copy over it (that covers the candidate and can leak a bind mount onto its source).
master_owns_algo() {
  [ -x "$MODDIR/bin/master_x10.sh" ] || return 1
  [ "$(sh "$MODDIR/bin/master_x10.sh" algo-owner 2>/dev/null)" = master ]
}

mount_configs() {
  local config
  for config in $CONFIGS; do
    if [ "$config" = oplus_camera_algo_switch_config ] && master_owns_algo; then
      log "master candidate owns oplus_camera_algo_switch_config; skip palette algo bind"
      continue
    fi
    bind_file "$P/config/$config" "$CFG/$config" u:object_r:vendor_configs_file:s0 || return 1
  done
}

unmount_owned() {
  local src=$1 dst=$2 attempts=0
  while is_ours "$src" "$dst"; do
    if [ "$attempts" -ge 4 ]; then
      fail "unmount failed: $dst"
      return 1
    fi
    if umount "$dst" 2>/dev/null; then
      :
    elif umount -l "$dst" 2>/dev/null; then
      # 挂着也要撤掉：调色盘开机就开着时，libAlgoInterface.so 在 post-fs-data 里先挂上，
      # cameraserver 随后把它 mmap 了，普通 umount 一直 EBUSY（第 211 轮实测）。
      # 懒卸载只把挂载从命名空间摘掉，新打开的文件回到原厂那份；旧 inode 留给仍持有它的
      # 进程（cameraserver）直到它重启，不再阻塞开关。
      log "lazy unmount: $dst"
    else
      fail "unmount failed: $dst"
      return 1
    fi
    attempts=$((attempts + 1))
  done
}

off_layers() {
  local config lib rc=0
  for config in $CONFIGS; do
    unmount_owned "$P/config/$config" "$CFG/$config" || rc=1
  done
  unmount_owned "$D/basictone" "$BT" || rc=1
  # Remove the shim before its backends. Keep both backends if the shim is still mounted.
  unmount_owned "$P/libs/libBasicTonePhoto.so" "$LIB/libBasicTonePhoto.so" || return 1
  for lib in libAlgoInterface.so libBasicTonePhotoX10.so libBasicTonePhotoX9.so; do
    unmount_owned "$P/libs/$lib" "$LIB/$lib" || rc=1
  done
  return "$rc"
}

mount_basictone() {
  # Rebuild from the current POP/stock view without copying through our previous layer.
  unmount_owned "$D/basictone" "$BT" &&
    rm -rf "$D/basictone" && mkdir -p "$D/basictone" &&
    cp -a "$BT"/. "$D/basictone"/ &&
    cp -a "$P/basictone"/. "$D/basictone"/ &&
    find "$D/basictone" -type d -exec chmod 755 {} + &&
    find "$D/basictone" -type f -exec chmod 644 {} + &&
    chcon -R u:object_r:vendor_configs_file:s0 "$D/basictone" &&
    mount --bind "$D/basictone" "$BT" &&
    is_ours "$D/basictone" "$BT" || fail "BasicTone merge or mount failed"
}

stage_dex() {
  local owner staged=$SDK.tmp.$$
  if owner=$(stat -c '%u:%g' "$CAM") &&
      mkdir -p "${SDK%/*}" &&
      cp "$P/ipu/x10_palette_sdk.dex" "$staged" && cmp -s "$P/ipu/x10_palette_sdk.dex" "$staged" &&
      chown "$owner" "$staged" && chmod 444 "$staged" && restorecon "$staged" &&
      mv -f "$staged" "$SDK"; then
    return 0
  fi
  rm -f "$staged"
  fail "SDK staging failed"
}


unstage_preview_tables() {
  rm -rf "$CAM/files/jiege/palette_preview"
}

disable_capture() {
  rm -f "$ON" || return 1
  # App-private storage can still be locked during post-fs-data.
  [ -d "$CAM/files" ] || return 0
  mkdir -p "${OFF%/*}" && echo 1 > "$OFF" && chmod 644 "$OFF"
}

write_state() {
  local stamp_tmp=$STAMP.tmp.$$
  if printf '%s %s\n' "$1" "$(date +%s)" > "$stamp_tmp" && mv -f "$stamp_tmp" "$STAMP"; then
    return 0
  fi
  rm -f "$stamp_tmp"
  fail "cannot write state: $1"
}

rollback() {
  disable_capture || log "could not clear capture markers"
  off_layers || log "some palette mounts remain after rollback"
  write_state "failed-$1"
  return 1
}

case "${1:-apply}" in
  libs)
    [ ! -f "$MODDIR/config/daemon_stop" ] && wants_palette || exit 0
    rm -f "$STAMP" && check_payload && mount_libs || rollback on
    ;;
  apply)
    rm -f "$STAMP" || exit 1
    if wants_palette; then
      if disable_capture && check_payload && stage_dex && mount_libs && mount_basictone && mount_configs &&
          echo 1 > "$ON" && chmod 644 "$ON" && rm -f "$OFF" && write_state on; then
        log "applied: libraries, BasicTone, configs and SDK"
      else
        rollback on
      fi
    else
      if disable_capture && off_layers && unstage_preview_tables && write_state off; then
        log "off"
      else
        rollback off
      fi
    fi
    ;;
  off)
    rm -f "$STAMP" && disable_capture && off_layers && unstage_preview_tables || rollback off
    ;;
  *) log "unknown mode ${1:-}"; exit 2 ;;
esac
