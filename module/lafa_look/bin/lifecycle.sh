#!/system/bin/sh
# Shared by boot, the daemon and maintenance. Never signal a PID stored on disk.
CAMERA_PAUSE=/data/user_de/0/com.oplus.camera/omnicam_restored

lock_module() {
  [ -d "$MODDIR/config" ] || mkdir -p "$MODDIR/config" || return 1
  exec 9>"$MODDIR/config/lifecycle.lock" || return 1
  local attempt=0
  while ! flock -n 9 9>&9; do
    attempt=$((attempt + 1))
    if [ "$attempt" -ge 30 ]; then
      unlock_module
      echo "OmniCam: 等待模块操作完成超时" >&2
      return 1
    fi
    sleep 1
  done
}

unlock_module() {
  exec 9>&-
}

pause_module() {
  touch "$MODDIR/config/daemon_stop" && rm -f "$MODDIR/config/enable_next_boot" || return 1
  touch "$CAMERA_PAUSE" && chmod 644 "$CAMERA_PAUSE" && restorecon "$CAMERA_PAUSE"
}

owned_mounts() {
  [ -r "$1" ] || return 1
  awk -v module="$MODDIR" '
    function data_path(path) { return path ~ /^\/adb\// ? "/data" path : path }
    {
      source = data_path($4)
      target = data_path($5)
      if (target !~ /^\/odm\/etc\/camera\// &&
          target !~ /^\/odm\/lib64\/lib(BasicTonePhoto(X9|X10)?|AlgoInterface|msnativefilter)\.so$/ &&
          index(target, module "/payload/") != 1) next
      if (index(source, module "/") == 1 ||
          source ~ /^\/data\/adb\/(pop|lafa_palette|lafa_stock_lmt|lafa_stock_sc)\// ||
          source ~ /^\/data\/adb\/lafa_look\/wide21\//) print $1, target
    }
  ' "$1"
}

visible_mount_id() (
  exec 8<"$1" || return 1
  while read -r field value rest; do
    if [ "$field" = mnt_id: ]; then
      printf '%s\n' "$value"
      return 0
    fi
  done </proc/self/fdinfo/8
  return 1
)

drop_module_mounts() {
  local mounts target id pass=0 progress
  mounts=$(owned_mounts /proc/self/mountinfo) || return 1
  # Removing a directory mount can expose owned layers hidden underneath it.
  while [ -n "$mounts" ] && [ "$pass" -lt 32 ]; do
    progress=0
    for target in $(printf '%s\n' "$mounts" | awk 'NF == 2 {print $2}' | sort -ru); do
      id=$(visible_mount_id "$target" 2>/dev/null) || continue
      printf '%s\n' "$mounts" | grep -Fxq "$id $target" || continue
      if umount "$target" 2>/dev/null; then
        progress=1
      elif umount -l "$target" 2>/dev/null; then
        # 被占用的挂载也要撤：调色盘那几个库在开机时先挂，cameraserver 会 mmap
        # /odm/lib64/libAlgoInterface.so，普通卸载一直 EBUSY（第 212 轮）。
        # 懒卸载只把它从命名空间摘掉，占用进程继续用旧 inode，不再阻塞还原/卸载。
        printf 'OmniCam: %s 被占用，已懒卸载\n' "$target" >&2
        progress=1
      fi
    done
    mounts=$(owned_mounts /proc/self/mountinfo) || return 1
    [ "$progress" = 1 ] || break
    pass=$((pass + 1))
  done
  if [ -n "$mounts" ]; then
    printf 'OmniCam: 仍有本模块挂载，可能被占用或被其他模块覆盖：\n%s\n' "$mounts" >&2
    return 1
  fi
}
