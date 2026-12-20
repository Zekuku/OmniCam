#!/usr/bin/env bash
# OmniCam 相机前台租约：多窗口共用一台手机时的“借还”管理。
# 只保护相机前台：只读 adb 不借租约，走短命令锁；会动相机的操作才需要 acquire。
# 用法：tools/phone.sh help
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GATEWAY="$ROOT/tools/device_gateway.py"
LEASE="${OMNICAM_LEASE:-/tmp/omnicam_phone.lease}"
GUARD="${OMNICAM_LEASE_GUARD:-/tmp/omnicam_phone.lease.lock}"
CMD_LOCK="${OMNICAM_CMD_LOCK:-/tmp/omnicam_phone.cmd.lock}"
INSTALL_LOG="${OMNICAM_INSTALL_LOG:-/tmp/omnicam_phone.installed}"
CAMERA="${OMNICAM_CAMERA:-com.oplus.camera}"
SAFETY_MIN="${OMNICAM_LEASE_TTL_MIN:-20}"
case "$SAFETY_MIN" in ''|*[!0-9]*) SAFETY_MIN=20 ;; esac

usage() {
  cat <<'EOF'
OmniCam 相机前台租约（多窗口共用一台手机）

只读命令（ls/cat/grep/logcat/dumpsys/pull/md5sum/ps/mount 查看）：
  tools/phone.sh adb shell ls -l /sdcard           # 白名单只读，不借租约
  tools/phone.sh relabel-file <清单内精确文件> vendor-bind  # 单文件修标签，要租约
  tools/phone.sh relabel-file <模块偏好镜像> lsposed-file   # 模块 prefs 标签，要租约
  tools/phone.sh restore-file /data/user/0/com.oplus.camera/files/<路径>  # 单文件恢复标签，要租约

POP 标记（M4 唯一变量：files/jiege 下 marker 文件在不在；名字固定白名单，要租约）：
  tools/phone.sh marker pop_base_filter on        # 开（touch）
  tools/phone.sh marker pop_base_filter off       # 关（rm -f；对不存在的文件也返回 0，幂等）
  tools/phone.sh marker list                      # 列出白名单 20 个名字（只读，不借租约）
  tools/phone.sh marker status                    # 列出 jiege 目录实际存在哪些 + 标签（只读）
  # 翻完 marker 必须 force-stop 重开相机才生效（PopGate/PopBaseFilter 都在安装时读一次）。
  # 参数只接受 0 或 2 个：多给 --check 之类会直接报用法错误，不会被吞掉。

相机前台（点屏/开停相机/装 APK/改配置）：
  tools/phone.sh acquire --purpose "大师效果 A/B"
  tools/phone.sh adb shell input tap 500 500
  tools/phone.sh force-stop                      # 需要持租约
  tools/phone.sh release                         # 干完活立刻释放（默认不关相机）
  tools/phone.sh release --stop-camera           # 要关相机（没租约时加 --force）

短任务（自动借还，结束即刻释放）：
  tools/phone.sh shot artifacts/shot.png --purpose "看大师面板"
  tools/phone.sh run --purpose "装包并停相机" -- install-stop <APK>
  （run 接受 adb/force-stop/install-stop）

看界面（uiautomator 文本 + 坐标，只读，约 2 秒；比截图 OCR 快）：
  tools/phone.sh ui                    # 列出控件和中心坐标
  tools/phone.sh ui --grep 快门         # 关键字过滤（text/desc/id）
  tools/phone.sh ui --tap 快门          # 唯一匹配才点（要持租约）

改模块 App 开关（不打开设置页，自动借还租约）：
  tools/phone.sh setting --list [--grep TEXT]   # 看 key / 类型 / 当前值（只读）
  tools/phone.sh setting --get <key>            # 看一个值（只读）
  tools/phone.sh setting <key> <value>          # 改；写镜像并停相机
  tools/phone.sh setting <key> <value> --dry-run
  # hp/xpan/pop/master 四个特殊开关会自动做对应模块动作；其余只写设置。

刷模块 zip（只接受项目模块 zip；校验后 ksud 暂存到 modules_update，重启生效）：
  tools/phone.sh module-install <zip 路径>       # 自动借还租约，不会自动重启

固定模块脚本仍会识别为相机操作；未知/递归/广域命令一律拒绝，不能加 --camera 绕过。

租约不设固定时长：拿到后一直持有，干完相机活必须立刻 release。
每次相机 adb 命令会自动刷新活动时间；仅当连续 20 分钟（OMNICAM_LEASE_TTL_MIN）
没有任何相机操作时才视为失联自动失效，防止窗口崩溃占死。
（兼容旧用法：--minutes 与 renew 仍可接受，但不再按分钟借用。）

规则：
  - 只读 adb 直接用；要动相机才 acquire，动完立刻 release。
  - 拿不到相机租约就做离线工作，不要直接 adb force-stop 抢。
  - acquire/release 默认不 force-stop；要停相机用 force-stop 或 release --stop-camera。
  - 短截图 shot / run 自动借还，不停相机。
EOF
}

now() { date +%s; }
fmt_hm() { date -d "@$1" '+%H:%M'; }
fmt_dur() {
  local d="${1:-0}"
  [ "$d" -lt 0 ] && d=0
  if [ "$d" -lt 60 ]; then
    printf '%ss' "$d"
  elif [ "$d" -lt 3600 ]; then
    local m=$((d / 60)) s=$((d % 60))
    if [ "$s" -eq 0 ]; then printf '%sm' "$m"; else printf '%sm%ss' "$m" "$s"; fi
  else
    local h=$((d / 3600)) m=$(((d % 3600) / 60))
    printf '%sh%sm' "$h" "$m"
  fi
}

owner_id() {
  if [ -n "${DSH_SESSION_ID:-}" ]; then
    printf '%s' "$DSH_SESSION_ID"
  elif [ -n "${OMNICAM_OWNER:-}" ]; then
    printf '%s' "$OMNICAM_OWNER"
  else
    printf 'manual-%s-%s' "$(id -u)" "${PPID:-$$}"
  fi
}

short_id() { printf '%s' "$1" | sha1sum | cut -c1-8; }

load_lease() {
  LEASE_EXISTS=0
  OWNER=""
  OWNER_SHORT=""
  MODE=""
  PURPOSE=""
  STARTED=0
  LAST_ACTIVE=0
  EXPIRES=0
  PID=""
  [ -f "$LEASE" ] || return 0
  LEASE_EXISTS=1
  while IFS='=' read -r k v; do
    case "$k" in
      owner) OWNER="$v" ;;
      owner_short) OWNER_SHORT="$v" ;;
      mode) MODE="$v" ;;
      purpose) PURPOSE="$v" ;;
      started) STARTED="$v" ;;
      last_active) LAST_ACTIVE="$v" ;;
      expires) EXPIRES="$v" ;;
      pid) PID="$v" ;;
    esac
  done < "$LEASE"
  [ "${LAST_ACTIVE:-0}" -gt 0 ] || LAST_ACTIVE="${STARTED:-0}"
}

lease_active() {
  load_lease
  [ "$LEASE_EXISTS" = 1 ] && [ "${EXPIRES:-0}" -gt "$(now)" ]
}

lease_activity_summary() {
  local cur held idle idle_str
  cur=$(now)
  held=$((cur - ${STARTED:-$cur}))
  [ "$held" -lt 0 ] && held=0
  idle=$((cur - ${LAST_ACTIVE:-${STARTED:-$cur}}))
  [ "$idle" -lt 0 ] && idle=0
  if [ "$idle" -lt 5 ]; then
    idle_str="刚刚活动"
  else
    idle_str="上次操作 $(fmt_dur "$idle") 前"
  fi
  printf '已持有 %s，%s，空闲兜底至 %s' "$(fmt_dur "$held")" "$idle_str" "$(fmt_hm "$EXPIRES")"
}

print_lease() {
  load_lease
  if [ "$LEASE_EXISTS" = 1 ] && [ "${EXPIRES:-0}" -gt "$(now)" ]; then
    printf '📱 相机前台被 #%s 持有中（%s）\n' \
      "$OWNER_SHORT" "$(lease_activity_summary)"
    printf '   目的：%s\n' "$PURPOSE"
    printf '   干完相机活请立刻 release；只读 adb 不用租约\n'
    if [ "$OWNER" = "$(owner_id)" ]; then
      printf '   ← 当前窗口（用完即刻 release）\n'
    fi
  else
    printf '📱 相机前台空闲（只读 adb 可直接用；改相机/点屏/装 APK 先 acquire，用完即刻 release）'
    if [ "$LEASE_EXISTS" = 1 ]; then
      printf '（上一个租约已空闲超时：%s）' "$(fmt_hm "$EXPIRES")"
    fi
    printf '\n'
  fi
}

write_lease() {
  local o="$1" m="$2" p="$3" started="${4:-}" s e t
  s=$(now)
  [ -n "$started" ] || started="$s"
  e=$((s + SAFETY_MIN * 60))
  p=${p//$'\n'/ }
  t=$(mktemp "${LEASE}.tmp.XXXXXX")
  {
    printf 'owner=%s\n' "$o"
    printf 'owner_short=%s\n' "$(short_id "$o")"
    printf 'mode=%s\n' "$m"
    printf 'purpose=%s\n' "$p"
    printf 'started=%s\n' "$started"
    printf 'last_active=%s\n' "$s"
    printf 'expires=%s\n' "$e"
    printf 'pid=%s\n' "$$"
  } > "$t"
  mv -f "$t" "$LEASE"
}

parse_minutes() {
  case "${1:-}" in
    ''|*[!0-9]*) echo "--minutes 必须是整数" >&2; exit 2 ;;
  esac
  if [ "$1" -lt 0 ] || [ "$1" -gt 240 ]; then
    echo "--minutes 范围 0–240" >&2
    exit 2
  fi
}

print_install() {
  [ -f "$INSTALL_LOG" ] || return 0
  printf '📦 手机上装的是：\n'
  sed 's/^/   /' "$INSTALL_LOG"
}

cmd_status() {
  print_lease
  print_install
}

cmd_acquire() {
  local mode="camera" minutes="" purpose="未说明"
  while [ "$#" -gt 0 ]; do
    case "$1" in
      --mode) mode="${2:-}"; shift 2 ;;
      --minutes) minutes="${2:-}"; shift 2 ;;
      --purpose) purpose="${2:-}"; shift 2 ;;
      -h|--help) usage; exit 0 ;;
      *) echo "未知参数：$1" >&2; usage; exit 2 ;;
    esac
  done
  case "$mode" in
    camera|shot|test) ;;
    *) echo "--mode 只能是 camera、shot 或 test" >&2; exit 2 ;;
  esac
  [ -n "$minutes" ] && parse_minutes "$minutes"

  (
    flock -w 5 9 || { echo "租约文件忙，稍后再试" >&2; exit 1; }
    load_lease
    if [ "$LEASE_EXISTS" = 1 ] && [ "${EXPIRES:-0}" -gt "$(now)" ]; then
      if [ "$OWNER" = "$(owner_id)" ]; then
        write_lease "$OWNER" "$MODE" "$PURPOSE" "$STARTED"
        echo "当前窗口已持有相机前台租约（干完活请立刻 release）："
        print_lease
        exit 0
      fi
      echo "拿不到：相机前台正被 #$OWNER_SHORT 持有中（$(lease_activity_summary)）" >&2
      echo "   目的：$PURPOSE" >&2
      exit 1
    fi
    # 不 force-stop：只借协调权，相机保持原状
    write_lease "$(owner_id)" "$mode" "$purpose"
    echo "已借到相机前台（不设固定时长，干完活请立刻 release）："
    print_lease
  ) 9>"$GUARD"
}

cmd_renew() {
  local minutes=""
  while [ "$#" -gt 0 ]; do
    case "$1" in
      --minutes) minutes="${2:-}"; shift 2 ;;
      -h|--help) usage; exit 0 ;;
      *) echo "未知参数：$1" >&2; exit 2 ;;
    esac
  done
  [ -n "$minutes" ] && parse_minutes "$minutes"

  (
    flock -w 5 9 || { echo "租约文件忙，稍后再试" >&2; exit 1; }
    load_lease
    if [ "$LEASE_EXISTS" != 1 ] || [ "${EXPIRES:-0}" -le "$(now)" ]; then
      echo "没有有效租约，先 acquire" >&2
      exit 1
    fi
    if [ "$OWNER" != "$(owner_id)" ]; then
      echo "租约属于 #$OWNER_SHORT，不是当前窗口，不能刷新" >&2
      exit 1
    fi
    write_lease "$OWNER" "$MODE" "$PURPOSE" "$STARTED"
    echo "已刷新活动时间（提示：租约不设固定时长，用完请立刻 release）："
    print_lease
  ) 9>"$GUARD"
}

cmd_release() {
  local force=0 stop=0 quiet=0
  while [ "$#" -gt 0 ]; do
    case "$1" in
      --force) force=1; shift ;;
      --stop-camera|--stop) stop=1; shift ;;
      --quiet) quiet=1; shift ;;
      -h|--help) usage; exit 0 ;;
      *) echo "未知参数：$1" >&2; exit 2 ;;
    esac
  done

  (
    flock -w 5 9 || { echo "租约文件忙，稍后再试" >&2; exit 1; }
    load_lease
    if [ "$LEASE_EXISTS" != 1 ]; then
      if [ "$stop" = 1 ] && [ "$force" = 1 ]; then
        # 网关要求 camera 操作必须有租约；先落一张临时租约，停完立即删。
        write_lease "$(owner_id)" "camera" "release --force --stop-camera"
        if gateway_run --execute adb shell am force-stop "$CAMERA" >/dev/null 2>&1; then
          rm -f "$LEASE"
          [ "$quiet" = 1 ] || echo "没有租约；--force 已停相机"
        else
          rm -f "$LEASE"
          echo "停相机失败（网关拒绝或 ADB 出错）" >&2
          exit 1
        fi
      elif [ "$stop" = 1 ]; then
        echo "没有相机前台租约；未关相机（先 acquire，或加 --force）" >&2
        exit 1
      else
        [ "$quiet" = 1 ] || echo "没有相机前台租约（相机未动）"
      fi
      exit 0
    fi
    local expired=0
    [ "${EXPIRES:-0}" -le "$(now)" ] && expired=1
    if [ "$OWNER" != "$(owner_id)" ] && [ "$force" != 1 ] && [ "$expired" != 1 ]; then
      echo "租约属于 #$OWNER_SHORT，不是当前窗口；要强制释放加 --force" >&2
      exit 1
    fi
    if [ "$stop" = 1 ]; then
      # 过期或 --force 时先把租约刷成当前 owner，再让网关校验；停完统一删除。
      write_lease "$(owner_id)" "$MODE" "$PURPOSE" "$STARTED"
      if ! gateway_run --execute adb shell am force-stop "$CAMERA" >/dev/null 2>&1; then
        echo "停相机失败（网关拒绝或 ADB 出错）" >&2
        exit 1
      fi
    fi
    rm -f "$LEASE"
    if [ "$quiet" = 1 ]; then
      :
    elif [ "$stop" = 1 ]; then
      echo "已还相机前台（相机已停）"
    else
      echo "已还相机前台（相机未动）"
    fi
  ) 9>"$GUARD"
}

ensure_owner() {
  load_lease
  if [ "$LEASE_EXISTS" != 1 ]; then
    echo '没有相机前台租约。要动相机先：tools/phone.sh acquire --purpose "..."（干完即刻 release）' >&2
    return 2
  fi
  if [ "${EXPIRES:-0}" -le "$(now)" ]; then
    echo "租约因长时间无操作已自动失效（于 $(fmt_hm "$EXPIRES")），请重新 acquire。" >&2
    return 2
  fi
  if [ "$OWNER" != "$(owner_id)" ]; then
    echo "相机前台被 #$OWNER_SHORT 持有中（$(lease_activity_summary)）；不要抢。" >&2
    return 3
  fi
  return 0
}

touch_camera_lease() {
  (
    flock -w 5 9 || exit 0
    load_lease
    [ "$LEASE_EXISTS" = 1 ] || exit 0
    [ "$OWNER" = "$(owner_id)" ] || exit 0
    [ "${EXPIRES:-0}" -gt "$(now)" ] || exit 0
    write_lease "$OWNER" "$MODE" "$PURPOSE" "$STARTED"
  ) 9>"$GUARD"
}

adb_plan() {
  python3 "$GATEWAY" --check adb "$@"
}

adb_plan_camera() {
  # 解析失败必须让调用方退出：不能静默当成 camera=0 免租约执行。
  python3 -c 'import json,sys
raw = sys.stdin.read()
try:
    plan = json.loads(raw)
except Exception:
    sys.exit(2)
print("1" if plan.get("camera") else "0")'
}

gateway_run() {
  # 把 phone.sh 已解析出的 owner 传给网关；网关还会自行读租约校验 owner/expires。
  OMNICAM_LEASE="$LEASE" OMNICAM_LEASE_OWNER="$(owner_id)" python3 "$GATEWAY" "$@"
}

cmd_relabel() {
  ensure_owner || exit $?
  exec 8>"$CMD_LOCK"
  flock -w 60 8 || { echo "手机命令忙，稍后再试" >&2; exit 1; }
  ensure_owner || exit $?
  touch_camera_lease
  gateway_run --execute "$@"
}

record_install() {
  local apk="$1" sha size
  [ -f "$apk" ] || return 0
  sha=$(sha256sum "$apk" | cut -d' ' -f1)
  size=$(stat -c %s "$apk")
  {
    [ -n "${OMNICAM_TREE:-}" ] && printf 'tree=%s\n' "$OMNICAM_TREE"
    printf 'installed_at=%s\n' "$(date '+%F %T')"
    printf 'apk=%s\n' "$apk"
    printf 'sha256=%s\n' "$sha"
    printf 'size=%s\n' "$size"
    printf 'by=%s\n' "$(owner_id)"
    printf 'by_short=%s\n' "$(short_id "$(owner_id)")"
    load_lease
    [ "$LEASE_EXISTS" = 1 ] && printf 'purpose=%s\n' "$PURPOSE"
  } > "$INSTALL_LOG"
}

cmd_adb() {
  local force_camera=0 camera=0
  if [ "${1:-}" = "--camera" ]; then
    force_camera=1
    shift
  fi
  [ "$#" -gt 0 ] || { echo "adb 后面要跟参数" >&2; exit 2; }

  local plan cam_flag
  plan=$(adb_plan "$@") || exit $?
  if [ "$force_camera" = 1 ]; then
    cam_flag=1
  else
    cam_flag=$(printf '%s' "$plan" | adb_plan_camera) || {
      echo "无法解析网关计划，拒绝执行（避免绕过租约）" >&2
      exit 126
    }
  fi
  case "$cam_flag" in
    0|1) ;;
    *) echo "网关计划 camera 字段异常（$cam_flag），拒绝执行" >&2; exit 126 ;;
  esac
  if [ "$cam_flag" = 1 ]; then
    camera=1
  fi
  if [ "$camera" = 1 ]; then
    ensure_owner || exit $?
  fi

  exec 8>"$CMD_LOCK"
  flock -w 60 8 || { echo "手机命令忙（另一个 adb 正在跑），稍后再试" >&2; exit 1; }

  if [ "$camera" = 1 ]; then
    ensure_owner || exit $?
    touch_camera_lease
  fi
  local i apk="" rc out
  for i in "$@"; do apk="$i"; done
  if [ "${1:-}" = "install" ]; then
    # 只有真正成功（返回码 0 且输出 Success）才记录安装结果。
    if out=$(gateway_run --execute adb "$@" 2>&1); then
      rc=0
    else
      rc=$?
    fi
    printf '%s\n' "$out"
    if [ "$rc" -eq 0 ] && printf '%s' "$out" | grep -q 'Success'; then
      record_install "$apk"
    fi
    return "$rc"
  fi
  gateway_run --execute adb "$@"
}

cmd_force_stop() {
  ensure_owner || exit $?
  exec 8>"$CMD_LOCK"
  flock -w 60 8 || { echo "手机命令忙（另一个 adb 正在跑），稍后再试" >&2; exit 1; }
  ensure_owner || exit $?
  touch_camera_lease
  gateway_run --execute adb shell am force-stop "$CAMERA"
}

cmd_marker() {
  local name="${1:-}" state="${2:-}"
  # 参数个数必须先卡死：只取 $1/$2 会把 --check 之类的多余参数悄悄吞掉，
  # 于是"干跑"变成一次真实设备写入（独立审查 MUST-1）。
  if [ "$name" = "list" ]; then
    [ "$#" -eq 1 ] || { echo "用法：tools/phone.sh marker list（不接受额外参数）" >&2; exit 2; }
    python3 -c 'import importlib.util, sys
spec = importlib.util.spec_from_file_location("device_gateway", sys.argv[1])
m = importlib.util.module_from_spec(spec)
sys.modules["device_gateway"] = m
spec.loader.exec_module(m)
print("\n".join(sorted(m.MARKERS)))' "$GATEWAY"
    return $?
  fi
  if [ "$name" = "status" ]; then
    # 只读：列出 jiege 目录下所有 marker 的存在情况与标签。免租约。
    [ "$#" -eq 1 ] || { echo "用法：tools/phone.sh marker status（不接受额外参数）" >&2; exit 2; }
    gateway_run --execute adb shell su -c "ls -lnZ /data/user/0/com.oplus.camera/files/jiege"
    return $?
  fi
  [ "$#" -eq 2 ] || {
    echo "用法：tools/phone.sh marker <名字> on|off（或 marker list / marker status）" >&2
    exit 2
  }
  ensure_owner || exit $?
  exec 8>"$CMD_LOCK"
  flock -w 60 8 || { echo "手机命令忙（另一个 adb 正在跑），稍后再试" >&2; exit 1; }
  ensure_owner || exit $?
  touch_camera_lease
  gateway_run --execute marker "$name" "$state"
  case "$name" in
    no_pop) echo "注意：no_pop 只在下一次装机/重开时生效，现在补一条 tools/phone.sh force-stop 才会立刻断掉 POP。" >&2 ;;
  esac
}

cmd_setting() {
  local readonly=0
  case "\${1:-}" in
    --list|--get|-h|--help) readonly=1 ;;
  esac
  if [ "$#" -eq 3 ] && [ "$3" = "--dry-run" ]; then
    readonly=1
  fi
  if [ "$#" -lt 2 ]; then
    readonly=1
  fi
  if [ "$readonly" = 1 ]; then
    python3 "$ROOT/tools/module_setting.py" "$@"
    return $?
  fi
  # 子进程里的 phone.sh 也必须是同一个租约 owner（没有 DSH_SESSION_ID 时靠它）。
  local owner
  owner="$(owner_id)"
  export OMNICAM_OWNER="$owner"
  LEASE_CREATED=0
  load_lease
  if [ "$LEASE_EXISTS" = 1 ] && [ "${EXPIRES:-0}" -gt "$(now)" ] && [ "$OWNER" = "$(owner_id)" ]; then
    LEASE_CREATED=0
  else
    cmd_acquire --mode camera --purpose "改模块设置" || exit $?
    LEASE_CREATED=1
  fi
  cleanup_setting() {
    local st=$?
    if [ "$LEASE_CREATED" = 1 ]; then
      cmd_release --quiet >/dev/null 2>&1 || true
    fi
    exit "$st"
  }
  trap cleanup_setting EXIT
  python3 "$ROOT/tools/module_setting.py" "$@"
}

cmd_module_prefs_replace() {
  [ "$#" -eq 2 ] || {
    echo "用法：tools/phone.sh module-prefs-replace <镜像路径> <临时文件>" >&2
    exit 2
  }
  ensure_owner || exit $?
  exec 8>"$CMD_LOCK"
  flock -w 60 8 || { echo "手机命令忙（另一个 adb 正在跑），稍后再试" >&2; exit 1; }
  ensure_owner || exit $?
  touch_camera_lease
  gateway_run --execute module-prefs-replace "$1" "$2"
}

cmd_module_flag() {
  [ "$#" -eq 2 ] || {
    echo "用法：tools/phone.sh module-flag <hp|xpan> <on|off>" >&2
    exit 2
  }
  ensure_owner || exit $?
  exec 8>"$CMD_LOCK"
  flock -w 60 8 || { echo "手机命令忙（另一个 adb 正在跑），稍后再试" >&2; exit 1; }
  ensure_owner || exit $?
  touch_camera_lease
  gateway_run --execute module-flag "$1" "$2"
}

cmd_module_install() {
  [ "$#" -eq 1 ] || {
    echo "用法：tools/phone.sh module-install <zip 路径>" >&2
    exit 2
  }
  # 子进程里的 phone.sh 也必须是同一个租约 owner（没有 DSH_SESSION_ID 时靠它）。
  local owner
  owner="$(owner_id)"
  export OMNICAM_OWNER="$owner"
  LEASE_CREATED=0
  load_lease
  if [ "$LEASE_EXISTS" = 1 ] && [ "${EXPIRES:-0}" -gt "$(now)" ] && [ "$OWNER" = "$(owner_id)" ]; then
    LEASE_CREATED=0
  else
    cmd_acquire --mode camera --purpose "刷模块 zip" || exit $?
    LEASE_CREATED=1
  fi
  cleanup_module_install() {
    local st=$?
    if [ "$LEASE_CREATED" = 1 ]; then
      cmd_release --quiet >/dev/null 2>&1 || true
    fi
    exit "$st"
  }
  trap cleanup_module_install EXIT
  python3 "$ROOT/tools/module_install.py" "$1"
}

cmd_module_install_apply() {
  [ "$#" -eq 2 ] || {
    echo "用法：tools/phone.sh module-install-apply <远端 zip> <sha256>" >&2
    exit 2
  }
  ensure_owner || exit $?
  exec 8>"$CMD_LOCK"
  flock -w 60 8 || { echo "手机命令忙（另一个 adb 正在跑），稍后再试" >&2; exit 1; }
  ensure_owner || exit $?
  touch_camera_lease
  gateway_run --execute module-install "$1" "$2"
}

cmd_run() {
  local mode="shot" minutes="" purpose="临时任务"
  while [ "$#" -gt 0 ]; do
    case "$1" in
      --mode) mode="${2:-}"; shift 2 ;;
      --minutes) minutes="${2:-}"; shift 2 ;;
      --purpose) purpose="${2:-}"; shift 2 ;;
      --) shift; break ;;
      *) echo "run 需要 -- 分隔命令" >&2; usage; exit 2 ;;
    esac
  done
  [ "$#" -gt 0 ] || { echo "run 后面要跟命令" >&2; exit 2; }
  if [ "$1" = "install-stop" ] && [ "$#" -ne 2 ]; then
    echo "用法：run -- install-stop <APK>" >&2
    exit 2
  fi
  case "$mode" in
    camera|shot|test) ;;
    *) echo "--mode 只能是 camera、shot 或 test" >&2; exit 2 ;;
  esac
  [ -n "$minutes" ] && parse_minutes "$minutes"

  LEASE_CREATED=0
  load_lease
  if [ "$LEASE_EXISTS" = 1 ] && [ "${EXPIRES:-0}" -gt "$(now)" ] && [ "$OWNER" = "$(owner_id)" ]; then
    LEASE_CREATED=0
  else
    cmd_acquire --mode "$mode" --purpose "$purpose" || exit $?
    LEASE_CREATED=1
  fi

  cleanup_run() {
    local st=$?
    if [ "$LEASE_CREATED" = 1 ]; then
      cmd_release --quiet >/dev/null 2>&1 || true
    fi
    exit "$st"
  }
  trap cleanup_run EXIT
  case "${1:-}" in
    adb) shift; cmd_adb "$@" ;;
    force-stop) shift; cmd_force_stop "$@" ;;
    install-stop)
      # Run each action in its own shell so its command lock closes before the next action.
      (cmd_adb install -r "$2") || exit $?
      if ! (cmd_force_stop); then
        echo "APK 已安装，但相机未成功停止" >&2
        exit 1
      fi
      ;;
    *) echo "run 只允许：-- adb <白名单参数>、-- force-stop 或 -- install-stop <APK>" >&2; exit 126 ;;
  esac
}

cmd_shot() {
  local out="" purpose="截图" minutes=""
  while [ "$#" -gt 0 ]; do
    case "$1" in
      --purpose) purpose="${2:-}"; shift 2 ;;
      --minutes) minutes="${2:-}"; shift 2 ;;
      --out) out="${2:-}"; shift 2 ;;
      -h|--help) usage; exit 0 ;;
      -*) echo "未知参数：$1" >&2; exit 2 ;;
      *) out="$1"; shift ;;
    esac
  done
  [ -n "$minutes" ] && parse_minutes "$minutes"
  if [ -z "$out" ]; then
    out="$ROOT/artifacts/screenshots/phone-$(date +%Y%m%d-%H%M%S).png"
  fi

  LEASE_CREATED=0
  load_lease
  if [ "$LEASE_EXISTS" = 1 ] && [ "${EXPIRES:-0}" -gt "$(now)" ] && [ "$OWNER" = "$(owner_id)" ]; then
    LEASE_CREATED=0
  else
    cmd_acquire --mode shot --purpose "$purpose" || exit $?
    LEASE_CREATED=1
  fi

  cleanup_shot() {
    local st=$?
    if [ "$LEASE_CREATED" = 1 ]; then
      cmd_release --quiet >/dev/null 2>&1 || true
    fi
    exit "$st"
  }
  trap cleanup_shot EXIT

  exec 8>"$CMD_LOCK"
  flock -w 60 8 || { echo "手机命令忙（另一个 adb 正在跑），稍后再试" >&2; exit 1; }

  mkdir -p "$(dirname "$out")"
  gateway_run --execute adb exec-out screencap -p > "$out" 2>/dev/null || true
  if [ ! -s "$out" ]; then
    local tmp="/sdcard/omnicam_shot_$$.png"
    gateway_run --execute adb shell screencap -p "$tmp" >/dev/null || true
    gateway_run --execute adb pull "$tmp" "$out" >/dev/null || true
    gateway_run --execute adb shell rm -f "$tmp" >/dev/null 2>&1 || true
  fi
  [ -s "$out" ] || { echo "截图失败：$out" >&2; exit 1; }
  echo "截图：$out"
}

case "${1:-status}" in
  status) shift; cmd_status "$@" ;;
  acquire) shift; cmd_acquire "$@" ;;
  renew) shift; cmd_renew "$@" ;;
  release) shift; cmd_release "$@" ;;
  run) shift; cmd_run "$@" ;;
  shot) shift; cmd_shot "$@" ;;
  ui) shift; exec "$ROOT/tools/ui.py" "$@" ;;
  adb) shift; cmd_adb "$@" ;;
  relabel-file|restore-file) cmd_relabel "$@" ;;
  marker) shift; cmd_marker "$@" ;;
  setting) shift; cmd_setting "$@" ;;
  module-prefs-replace) shift; cmd_module_prefs_replace "$@" ;;
  module-flag) shift; cmd_module_flag "$@" ;;
  module-install) shift; cmd_module_install "$@" ;;
  module-install-apply) shift; cmd_module_install_apply "$@" ;;
  force-stop) shift; cmd_force_stop "$@" ;;
  help|-h|--help) usage ;;
  *) echo "未知命令：$1" >&2; usage; exit 2 ;;
esac
