#!/system/bin/sh
# OmniCam Hydrogen - 大师 X10 配置选择器（M1.0a / M1.0b / M1.1a / M1.1b，2026-12-06）
#
# 阶段：M1.0a（stock 归零）/ M1.0b（最小 XPAN 变体）/ M1.1a（候选封存）/ M1.1b（测试开关）。
# M1.0a 起停掉旧 service.sh「无论开关都 master_sat.sh on」的常挂。
#
#   master off + xpan off  -> stock：原厂 unit config（professional_case 全 var_camera）
#                                      feature 用无大师补丁的基线（HP 开=HP 表，HP 关=原厂表）
#   master off + xpan on   -> 最小 XPAN 变体：stock + xpan_mode 注册 / 80AC / xpan_case
#                                      （M1.0b；不继承 master_sat 的 professional_case，
#                                       不带大师身份；feature 仍是 HP/原厂基线）
#   master on  + xpan off  -> M1.1b ENABLED：unit/feature 保持 M1.0a stock，
#                                      algo 目标是 M1.1a 候选（只多 mode=master 两节）；
#                                      身份 tag 由 MasterModeUnlock 只写 2.0。
#   master on  + xpan on   -> REJECTED：master+xpan 本阶段不启用；XPAN 仍按最小变体，
#                                      不写身份、不挂候选，applied=not-enabled。
#   master on  + POP on    -> REJECTED：POP 持有 unit/feature，master 不启用。
#
# 只做 bind mount；不重建 mode_data.db，不清 POP/HP/XPAN/palette marker，不写任何分区。
# 唯一最后写者：本脚本只挂 payload/master_x10/* 的层；palette/POP/HP/sc_lut 的层不碰。
#
# M1.1b 回滚：off 置 config/master_x10_off，并在 files/jiege/master_x10_off 给相机侧留标记
#   （Java 的 masterActive() 立即答 false，即使设置还没关）；撤掉本脚本挂过的层（含候选），
#   回到 M1.0b 已验证的 stock / 最小 XPAN 变体。enable 清两个标记后按开关重新应用。
#   M1.0b 之前那套「off 回旧 XPAN + SAT」已退役：第 324 轮 A/B 证明它会卡死专业 RAW。
#
# usage: master_x10.sh apply [--request-master] | stock | off | enable | verify | status |
#        unit-source | feature-source | master-candidate
#   apply   按当前开关应用（stock / 最小 XPAN 变体 / master-only 候选）
#           --request-master 是脚本级测试开关：只让本脚本把 master 当作「已请求」，
#           不写设置、不写身份 tag；用于验证拒绝/启用路径
#   stock   仅在 master=off xpan=off 时强制 stock
#   off     回滚：撤本脚本的层 + 置相机侧回滚标记，回到 M1.0b stock / 最小 XPAN 变体
#   enable  清除两个回滚标记，重新按开关应用
#   verify  校验 requested/applied、挂载来源与哈希、候选挂载状态
#   status  打印 requested/applied、master 状态、回滚标记与候选信息
#   algo-owner  master enabled 时打印 master，否则 palette（palette.sh 用来跳过 algo bind）
#   unit-source / feature-source  给 xpan.sh 等复用，打印当前应挂的源文件
#   master-candidate  只读打印候选路径/哈希/是否被挂载
set -u

MODDIR=$(cd "${0%/*}/.." && pwd) || exit 1

# 手动 su 可能落在私有 mount namespace；挂载要在 init 的 namespace 里做。
cur_ns=$(readlink /proc/self/ns/mnt) || exit 1
init_ns=$(readlink /proc/1/ns/mnt) || exit 1
if [ "${M10A_GLOBAL:-}" != 1 ] && [ "$cur_ns" != "$init_ns" ]; then
  M10A_GLOBAL=1
  export M10A_GLOBAL
  exec nsenter -t 1 -m -- /system/bin/sh "$0" "$@"
fi

STOCK_UNIT=$MODDIR/payload/master_x10/stock/camera_unit_config
STOCK_FEAT=$MODDIR/payload/master_x10/stock/camera_unit_feature_config.protobuf
MASTER_SAT_UNIT=$MODDIR/payload/master_sat/camera_unit_config
MASTER_SAT_FEAT=$MODDIR/payload/master_sat/camera_unit_feature_config.protobuf
XPAN_UNIT=$MODDIR/payload/xpan/camera_unit_config
# M1.0b：XPAN 独立最小变体（stock + xpan 注册/80AC/xpan_case）。
XPAN_VARIANT_UNIT=$MODDIR/payload/master_x10/xpan/camera_unit_config
# M1.1a 大师配置候选（mode=master 捕获/预览节）；M1.1b 只在 master-only 启用时挂它。
MASTER_ALGO=$MODDIR/payload/master_x10/master/oplus_camera_algo_switch_config
# palette 的 algo 配置；master 关时必须把它恢复回目标（master 开时候选已包含同一 base）。
PALETTE_ALGO=$MODDIR/payload/palette/config/oplus_camera_algo_switch_config
HP_FEAT=$MODDIR/payload/hp/camera_unit_feature_config.protobuf

UNIT_T=/odm/etc/camera/config/camera_unit_config
FEAT_T=/odm/etc/camera/config/camera_unit_feature_config.protobuf
# 大师配置候选的挂载目标；M1.1b master enabled 时由 apply_master 挂上去。
ALGO_T=/odm/etc/camera/config/oplus_camera_algo_switch_config

LOG=$MODDIR/config/master_x10.log
APPLIED=$MODDIR/config/master_x10_applied
REQUEST=$MODDIR/config/master_x10_request
# 回滚开关：off 之后置位（applied=off），enable 清除。M1.1b 的 off 回 M1.0b stock/xpan，
# 不再是旧 SAT 路径；同时写相机侧 master_x10_off，让 Java 立即停写身份。
OFF_FLAG=$MODDIR/config/master_x10_off
CAM_JIEGE=/data/user/0/com.oplus.camera/files/jiege
# M1.1b：脚本 off 时给相机侧的回滚标记（Java masterActive() 读它，立即 fail-closed）。
X10_OFF_MARK=$CAM_JIEGE/master_x10_off
BUSY=/data/adb/ksu/bin/busybox

# M0 已核实的原厂/基线哈希。source 不匹配就拒绝挂载，不靠「大概」。
STOCK_UNIT_SIZE=21575
STOCK_UNIT_MD5=5f10a6203df498af86b8b48bcf341ff8
STOCK_UNIT_SHA=3280dc065b5d77bcbfcbd3531db1a5049df8e7428c38b4f43e06e5f6b3fca18c
STOCK_FEAT_SIZE=59641
STOCK_FEAT_MD5=0f5b9f3311eccb15d2310341dbc3768e
STOCK_FEAT_SHA=8c6240f6f150dd4295b353f0f42b6698cf246739945bc3fa0d05925be3f18ee8
HP_FEAT_SIZE=67495
HP_FEAT_MD5=676669f243b0c080eedfbe6a9e5096be
HP_FEAT_SHA=b47702158cf8b96ed44fbba7ebd4e1618b1972d280dc05b15c10c4a4526e594c
# M1.0b 最小 XPAN 变体（由 payload/master_x10/xpan/make_xpan_variant.py 生成）。
XPAN_VARIANT_SIZE=21776
XPAN_VARIANT_MD5=db362ed1c5b656af7d2c39a862e6f949
XPAN_VARIANT_SHA=c4c0ceb280a71d729dae17e07f470b4951e53b890f64e8fd162c28336ada58d5

# M1.1a 大师配置候选（payload/master_x10/master/oplus_camera_algo_switch_config，由
# make_master_candidate.py 生成）。只用于校验/上报；本阶段不挂载，所以它不参与
# expected_md5/expected_size 的挂载校验。
MASTER_ALGO_SIZE=163821
MASTER_ALGO_MD5=a4801915cf98fbb5dfae495051939b4f
MASTER_ALGO_SHA=d023bcdb8aa43498cc796efc27cc7404d6b651b5f3f7c930fe06cb2fe541fc56

log() {
  echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG" 2>/dev/null
}

fail() {
  log "FAIL: $*"
  echo "master_x10: $*" >&2
  exit 1
}

md5_of() { md5sum "$1" 2>/dev/null | cut -d' ' -f1; }
sha_of() { sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
size_of() { stat -c %s "$1" 2>/dev/null; }

# 目标路径最上面一层 bind 的 root（源路径）。没有挂载时输出空。
top_root() {
  awk -v t="$1" '$5 == t { r = $4 } END { if (r != "") print r }' /proc/self/mountinfo 2>/dev/null
}

prep() {
  chown root:root "$1" 2>/dev/null
  chmod 644 "$1" 2>/dev/null
  chcon u:object_r:vendor_configs_file:s0 "$1" 2>/dev/null
}

bind_one() {
  if $BUSY mount --bind "$1" "$2" 2>/dev/null; then return 0; fi
  mount --bind "$1" "$2"
}

# palette 在候选目标上再 bind 时，toybox 可能把挂载点落到候选源文件上
# （bind-on-bind），让 check_source 读到 161092 的 palette 配置而拒绝挂载。
# 挂候选前先清掉源路径上的这类残留；只清这一个已知源文件。
clear_src() {
  SRC_PATH=$1
  i=0
  while [ $i -lt 4 ]; do
    grep -q " $SRC_PATH " /proc/self/mountinfo 2>/dev/null || break
    umount "$SRC_PATH" 2>/dev/null || break
    log "cleared source mount: $SRC_PATH"
    i=$((i+1))
  done
}

expected_md5() {
  case "$1" in
    "$STOCK_UNIT") echo "$STOCK_UNIT_MD5" ;;
    "$STOCK_FEAT") echo "$STOCK_FEAT_MD5" ;;
    "$HP_FEAT") echo "$HP_FEAT_MD5" ;;
    "$XPAN_VARIANT_UNIT") echo "$XPAN_VARIANT_MD5" ;;
    "$MASTER_ALGO") echo "$MASTER_ALGO_MD5" ;;
    *) echo "" ;;
  esac
}

expected_size() {
  case "$1" in
    "$STOCK_UNIT") echo "$STOCK_UNIT_SIZE" ;;
    "$STOCK_FEAT") echo "$STOCK_FEAT_SIZE" ;;
    "$HP_FEAT") echo "$HP_FEAT_SIZE" ;;
    "$XPAN_VARIANT_UNIT") echo "$XPAN_VARIANT_SIZE" ;;
    "$MASTER_ALGO") echo "$MASTER_ALGO_SIZE" ;;
    *) echo "" ;;
  esac
}

check_source() {
  SRC=$1
  NAME=$2
  [ -f "$SRC" ] || fail "$NAME source missing: $SRC"
  SIZE=$(size_of "$SRC")
  MD5=$(md5_of "$SRC")
  WANT_SIZE=$(expected_size "$SRC")
  WANT_MD5=$(expected_md5 "$SRC")
  if [ -n "$WANT_SIZE" ] && [ "$SIZE" != "$WANT_SIZE" ]; then
    fail "$NAME source size $SIZE != $WANT_SIZE: $SRC"
  fi
  if [ -n "$WANT_MD5" ] && [ "$MD5" != "$WANT_MD5" ]; then
    fail "$NAME source md5 $MD5 != $WANT_MD5: $SRC"
  fi
  log "$NAME source ok: $SIZE B md5=$MD5 sha256=$(sha_of "$SRC")"
}

# 只卸已知的旧大师层（master_sat / xpan / master_x10）；POP/HP/palette 的层不碰。
known_master_root() {
  case "$1" in
    */payload/master_x10/*/camera_unit_config) return 0 ;;
    */payload/master_x10/*/camera_unit_feature_config.protobuf) return 0 ;;
    */payload/master_x10/*/oplus_camera_algo_switch_config) return 0 ;;
    */payload/master_sat/camera_unit_config) return 0 ;;
    */payload/master_sat/camera_unit_feature_config.protobuf) return 0 ;;
    */payload/xpan/camera_unit_config) return 0 ;;
    *) return 1 ;;
  esac
}

drop_master_layers() {
  T=$1
  i=0
  while [ $i -lt 4 ]; do
    ROOT=$(top_root "$T")
    [ -n "$ROOT" ] || return 0
    if known_master_root "$ROOT"; then
      umount "$T" 2>/dev/null || { log "drop failed: $ROOT"; return 1; }
      log "dropped master layer: $ROOT"
      i=$((i + 1))
    else
      return 0
    fi
  done
  return 0
}

# 只卸本脚本自己的层（回滚用）。
drop_own_layers() {
  T=$1
  i=0
  while [ $i -lt 4 ]; do
    ROOT=$(top_root "$T")
    [ -n "$ROOT" ] || return 0
    case "$ROOT" in
      */payload/master_x10/*)
        umount "$T" 2>/dev/null || { log "own drop failed: $ROOT"; return 1; }
        log "dropped own layer: $ROOT"
        i=$((i + 1))
        ;;
      *) return 0 ;;
    esac
  done
  return 0
}

# 挂一份源文件；已经是同一份 bind 时不重复叠层。
# BIND_FACTORY=1：目标内容等于源但当前没有 bind（开机原厂文件）时也 bind 一次，
# 让 stock 层的来源/哈希/回滚可见；BIND_FACTORY=0：原厂内容已正确就不叠多余层。
mount_variant() {
  SRC=$1
  T=$2
  NAME=$3
  BIND_FACTORY=${4:-0}
  check_source "$SRC" "$NAME"
  ROOT=$(top_root "$T")
  if [ -f "$T" ] && cmp -s "$SRC" "$T" 2>/dev/null && [ -n "$ROOT" ]; then
    log "$NAME already present ($(size_of "$T") B, root=$ROOT)"
    return 0
  fi
  drop_master_layers "$T" || return 1
  ROOT=$(top_root "$T")
  if [ -f "$T" ] && cmp -s "$SRC" "$T" 2>/dev/null; then
    if [ -n "$ROOT" ] || [ "$BIND_FACTORY" != 1 ]; then
      log "$NAME already correct ($(size_of "$T") B, root=${ROOT:-factory}, no bind needed)"
      return 0
    fi
  fi
  prep "$SRC"
  bind_one "$SRC" "$T" || { log "$NAME bind failed"; return 1; }
  SRC_MD5=$(md5_of "$SRC")
  DST_MD5=$(md5_of "$T")
  if [ -n "$SRC_MD5" ] && [ "$SRC_MD5" = "$DST_MD5" ]; then
    log "$NAME mounted $(size_of "$SRC") B md5=$SRC_MD5 root=$(top_root "$T")"
    return 0
  fi
  log "$NAME MISMATCH src=$SRC_MD5 target=$DST_MD5"
  return 1
}

verify_target() {
  T=$1
  EXPECT=$2
  NAME=$3
  [ -f "$T" ] || { log "$NAME target missing"; return 1; }
  [ -f "$EXPECT" ] || { log "$NAME expected missing: $EXPECT"; return 1; }
  WANT_MD5=$(md5_of "$EXPECT")
  GOT_MD5=$(md5_of "$T")
  WANT_SIZE=$(size_of "$EXPECT")
  GOT_SIZE=$(size_of "$T")
  if [ "$WANT_MD5" != "$GOT_MD5" ] || [ "$WANT_SIZE" != "$GOT_SIZE" ]; then
    log "$NAME verify FAIL expected=$WANT_MD5/$WANT_SIZE got=$GOT_MD5/$GOT_SIZE"
    return 1
  fi
  log "$NAME verify ok: $GOT_SIZE B md5=$GOT_MD5 root=$(top_root "$T")"
  return 0
}

# 请求状态：设置页/相机 marker。优先读模块设置（用户请求），读不到才看 marker。
master_want() {
  # 脚本级测试开关：apply --request-master 只改本脚本的「请求」判定，
  # 不写模块设置、不写身份 tag，用来验证 master-only / master+xpan 两条路径。
  if [ "${REQUEST_MASTER:-0}" = 1 ]; then echo on; return; fi
  PREFS=$(ls /data/misc/apexdata/*/prefs/local.zk.camera/module_settings.xml 2>/dev/null | head -1)
  [ -z "$PREFS" ] && PREFS=/data/user/0/local.zk.camera/shared_prefs/module_settings.xml
  if [ -f "$PREFS" ]; then
    if grep -q 'name="master_mode_unlock" value="true"' "$PREFS" 2>/dev/null; then
      echo on
    else
      echo off
    fi
    return
  fi
  [ -f "$CAM_JIEGE/master_mode" ] && echo on || echo off
}

xpan_want() {
  [ -f "$MODDIR/config/xpan" ] && echo on || echo off
}

state_of() {
  case "$(master_want)$(xpan_want)" in
    offoff) echo stock ;;
    onoff) echo master ;;
    offon) echo xpan ;;
    onon) echo master+xpan ;;
    *) echo unknown ;;
  esac
}

# 挂载维度：master-only（候选可用）→ master；XPAN 开 → 最小 XPAN 变体；其余 → stock。
# master+xpan / POP / 回滚 都按 XPAN 或 stock 处理（拒绝 master 挂载）。
mount_state() {
  if master_enabled; then echo master; return; fi
  case "$(xpan_want)" in
    on) echo xpan ;;
    *) echo stock ;;
  esac
}

# master 请求（不管是否启用）。四组合解析在这里用到，master=true 必须被识别出来。
master_requested() {
  case "$(state_of)" in
    master|master+xpan) return 0 ;;
    *) return 1 ;;
  esac
}

# M1.1b：大师真正启用 = master 请求 + XPAN 关 + POP 关 + 未回滚。
# 这里是唯一的「打开大师」开关；master+xpan / POP / 回滚 都不启用，也不回 alias。
master_enabled() {
  [ -f "$OFF_FLAG" ] && return 1
  [ "$(state_of)" = master ] || return 1
  [ ! -f "$MODDIR/config/pop" ] || return 1
  return 0
}

# 未启用原因（日志/status 用）。
reject_reason() {
  if [ -f "$OFF_FLAG" ]; then echo "rollback flag set"; return; fi
  if [ "$(state_of)" = master+xpan ]; then echo "master+xpan not enabled in M1.1b"; return; fi
  if [ -f "$MODDIR/config/pop" ]; then echo "POP owns unit/feature"; return; fi
  echo "not enabled"
}

# applied 回执：master 请求但未启用（master+xpan / POP / 回滚）只能记 not-enabled。
expected_applied() {
  if [ -f "$OFF_FLAG" ]; then echo off; return; fi
  if master_requested && ! master_enabled; then echo not-enabled; return; fi
  echo "$(mount_state)"
}

# 候选取代是否被挂到 ALGO_T 上。
candidate_mounted() {
  ROOT=$(top_root "$ALGO_T")
  case "$ROOT" in
    */payload/master_x10/master/*) return 0 ;;
    *) return 1 ;;
  esac
}

assert_candidate_not_mounted() {
  if candidate_mounted; then
    log "master candidate is mounted at $ALGO_T (root=$(top_root "$ALGO_T")) — M1.1b forbids it while not enabled"
    return 1
  fi
  return 0
}

assert_candidate_mounted() {
  if ! candidate_mounted; then
    log "master candidate is NOT mounted at $ALGO_T (root=$(top_root "$ALGO_T")) — M1.1b requires it while enabled"
    return 1
  fi
  return 0
}

# 相机侧回滚标记：off 置位（Java 立即停写身份），enable 删除。
# master 开时 palette.sh 会跳过 algo bind（候选已含 palette base）；master 关时
# 由这里把 palette 的 algo 配置恢复回目标，避免目标露出 factory 文件。
palette_on() {
  [ -f "$MODDIR/config/palette_on" ] && [ ! -f "$MODDIR/config/palette_off" ]
}

restore_palette_algo() {
  palette_on || return 0
  [ -f "$PALETTE_ALGO" ] || return 0
  ROOT=$(top_root "$ALGO_T")
  case "$ROOT" in
    */payload/palette/config/oplus_camera_algo_switch_config) return 0 ;;
    */payload/master_x10/*) return 1 ;;
  esac
  prep "$PALETTE_ALGO"
  bind_one "$PALETTE_ALGO" "$ALGO_T" || return 1
  log "palette algo restored: $(size_of "$PALETTE_ALGO") B md5=$(md5_of "$PALETTE_ALGO")"
  return 0
}

set_rollback_marker() {
  [ -d "$CAM_JIEGE" ] || return 0
  printf '1\n' > "$X10_OFF_MARK" 2>/dev/null || return 1
  chmod 644 "$X10_OFF_MARK" 2>/dev/null
  return 0
}

clear_rollback_marker() {
  rm -f "$X10_OFF_MARK" 2>/dev/null
  return 0
}

candidate_report() {
  echo "path: $MASTER_ALGO"
  if [ -f "$MASTER_ALGO" ]; then
    SIZE=$(size_of "$MASTER_ALGO")
    MD5=$(md5_of "$MASTER_ALGO")
    echo "size: $SIZE (expected $MASTER_ALGO_SIZE)"
    echo "md5: $MD5 (expected $MASTER_ALGO_MD5)"
    echo "sha256: $(sha_of "$MASTER_ALGO") (expected $MASTER_ALGO_SHA)"
    if [ "$SIZE" = "$MASTER_ALGO_SIZE" ] && [ "$MD5" = "$MASTER_ALGO_MD5" ]; then
      echo "hash: ok"
    else
      echo "hash: MISMATCH"
    fi
  else
    echo "missing"
  fi
  echo "target: $ALGO_T root=$(top_root "$ALGO_T")"
  if candidate_mounted; then
    if master_enabled; then echo "mounted: yes (master active)"; else echo "mounted: yes (VIOLATION: master not enabled)"; fi
  else
    if master_enabled; then echo "mounted: no (VIOLATION: master enabled without candidate)"; else echo "mounted: no"; fi
  fi
  if master_enabled; then
    echo "master: enabled (M1.1b identity 2.0 only + sealed candidate)"
  elif master_requested; then
    echo "master: not-enabled ($(reject_reason))"
  else
    echo "master: off"
  fi
}

unit_source() {
  # POP 开时 unit 归 pop.sh 的 retro_camera_case 链（M1.0a/b 只验 POP 关）。
  # XPAN+POP 仍走实施前的旧 XPAN payload，避免最小变体盖掉 POP 的注册。
  if [ -f "$MODDIR/config/pop" ]; then
    case "$(xpan_want)" in
      on) if [ -f "$XPAN_UNIT" ]; then echo "$XPAN_UNIT"; else echo "$MASTER_SAT_UNIT"; fi ;;
      *) echo "$MASTER_SAT_UNIT" ;;
    esac
    return
  fi
  # M1.1b：master 不改变 unit（unit/feature 保持 M1.0a stock）；只有 XPAN 换最小变体。
  case "$(mount_state)" in
    xpan) echo "$XPAN_VARIANT_UNIT" ;;
    *) echo "$STOCK_UNIT" ;;
  esac
}

feature_source() {
  # stock 与最小 XPAN 变体都用 M1.0a 的无大师基线：POP 开着时 feature 归 POP，不动；
  # HP 开着时用 HP 表（原厂 + 已验收的哈苏超清 live/filter/beauty，无大师补丁）；
  # 两者都关才用纯原厂表。M1.1b 的 master 不改变 feature（unit/feature 保持 M1.0a stock）。
  if [ -f "$MODDIR/config/pop" ]; then
    echo ""
    return
  fi
  if [ -f "$MODDIR/config/hp" ] && [ -f "$HP_FEAT" ]; then
    echo "$HP_FEAT"
  else
    echo "$STOCK_FEAT"
  fi
}

apply_stock() {
  log "stock: apply (requested master=$(master_want) xpan=$(xpan_want))"
  # M1.1b：master 关/被拒时撤掉 ALGO_T 上的候选层，露出 palette 的 algo 配置。
  drop_own_layers "$ALGO_T" || return 1
  # POP 开着时 unit/feature 归 POP 的 retro_camera_case/feature 链，M1.0a 不覆盖
  # POP 状态；这里保持旧路径（pop.sh -> master_sat），不能用原厂 stock unit 盖掉 POP。
  if [ -f "$MODDIR/config/pop" ]; then
    log "stock: POP is on, leaving unit/feature to POP (M1.0a covers POP off only)"
    echo pop-legacy > "$APPLIED"
    return 0
  fi
  restore_palette_algo || return 1
  mount_variant "$STOCK_UNIT" "$UNIT_T" "stock unit" 1 || return 1
  FEAT_SRC=$(feature_source)
  if [ -z "$FEAT_SRC" ]; then
    log "stock feature: POP owns it, left alone"
  else
    mount_variant "$FEAT_SRC" "$FEAT_T" "stock feature" 0 || return 1
  fi
  echo stock > "$APPLIED"
  return 0
}

apply_xpan() {
  log "xpan: apply minimal XPAN variant (requested master=$(master_want) xpan=$(xpan_want))"
  # M1.1b：master+xpan 被拒 / master 关时都撤候选层；XPAN 只要它的 unit/feature。
  drop_own_layers "$ALGO_T" || return 1
  # POP 开着时 unit/feature 归 POP 的 retro_camera_case 链；M1.0b 只验收 POP 关，
  # 这里保持实施前的旧路径，不用最小变体盖掉 POP。
  if [ -f "$MODDIR/config/pop" ]; then
    log "xpan: POP is on, keeping the pre-M1.0b legacy XPAN path"
    apply_legacy xpan || return 1
    echo pop-legacy > "$APPLIED"
    return 0
  fi
  restore_palette_algo || return 1
  mount_variant "$XPAN_VARIANT_UNIT" "$UNIT_T" "xpan unit" 1 || return 1
  FEAT_SRC=$(feature_source)
  if [ -z "$FEAT_SRC" ]; then
    log "xpan feature: POP owns it, left alone"
  else
    mount_variant "$FEAT_SRC" "$FEAT_T" "xpan feature" 0 || return 1
  fi
  echo xpan > "$APPLIED"
  return 0
}

apply_master() {
  log "master: apply M1.1b (identity 2.0 only + sealed candidate; unit/feature stay M1.0a stock)"
  if [ -f "$MODDIR/config/pop" ]; then
    log "master: POP is on; refusing master mount in M1.1b"
    return 1
  fi
  # unit/feature 不引入 master 变体：身份 + algo 候选是本阶段唯一的变量。
  mount_variant "$STOCK_UNIT" "$UNIT_T" "master unit" 1 || return 1
  FEAT_SRC=$(feature_source)
  if [ -z "$FEAT_SRC" ]; then
    log "master feature: POP owns it, left alone"
  else
    mount_variant "$FEAT_SRC" "$FEAT_T" "master feature" 0 || return 1
  fi
  # M1.1a 候选：唯一允许带 mode=master 两节的 algo 配置；哈希在 check_source 里钉死。
  # 先清掉 palette 可能留在候选源上的 bind-on-bind，避免读到 161092 而误判。
  clear_src "$MASTER_ALGO"
  mount_variant "$MASTER_ALGO" "$ALGO_T" "master algo" 1 || return 1
  echo master > "$APPLIED"
  return 0
}

apply_legacy() {
  STATE=$1
  log "legacy state $STATE: POP is on, keeping the pre-M1.0b master_sat path"
  sh "$MODDIR/bin/master_sat.sh" on || { echo "failed-$STATE" > "$APPLIED"; return 1; }
  echo legacy > "$APPLIED"
  return 0
}

do_verify() {
  STATE=$(state_of)
  APPLIED_VAL=$(cat "$APPLIED" 2>/dev/null)
  [ -n "$APPLIED_VAL" ] || { log "verify: no applied receipt"; return 1; }
  # M1.1b：master enabled 时候选必须在；off / master+xpan / POP / 回滚 不允许它在。
  if [ -f "$OFF_FLAG" ] || ! master_enabled; then
    assert_candidate_not_mounted || return 1
  else
    assert_candidate_mounted || return 1
  fi
  if [ "$APPLIED_VAL" = pop-legacy ]; then
    log "verify: POP owns unit/feature, skipped"
    return 0
  fi
  WANT_APPLIED=$(expected_applied)
  if [ "$APPLIED_VAL" != "$WANT_APPLIED" ]; then
    log "verify: applied=$APPLIED_VAL, want $WANT_APPLIED (state=$STATE)"
    return 1
  fi
  verify_target "$UNIT_T" "$(unit_source)" "$(mount_state) unit" || return 1
  if master_enabled; then
    verify_target "$ALGO_T" "$MASTER_ALGO" "master algo" || return 1
  fi
  FEAT_SRC=$(feature_source)
  if [ -z "$FEAT_SRC" ]; then
    log "verify: feature left to POP"
  else
    verify_target "$FEAT_T" "$FEAT_SRC" "$(mount_state) feature" || return 1
  fi
  log "verify: ok (state=$STATE mount=$(mount_state) applied=$APPLIED_VAL candidate=$(candidate_mounted && echo yes || echo no))"
  return 0
}

case "${1:-}" in
  apply)
    REQUEST_MASTER=0
    [ "${2:-}" = --request-master ] && REQUEST_MASTER=1
    : > "$LOG" 2>/dev/null
    touch "$LOG" 2>/dev/null
    STATE=$(state_of)
    echo "$STATE" > "$REQUEST"
    log "apply: requested master=$(master_want) xpan=$(xpan_want) state=$STATE rollback_flag=$([ -f "$OFF_FLAG" ] && echo on || echo off) test_request=${REQUEST_MASTER:-0}"
    if master_requested; then
      if master_enabled; then
        log "master: ENABLED in M1.1b (identity 2.0 only + sealed candidate; unit/feature stay M1.0a stock; master+xpan NOT enabled)"
      elif [ "$STATE" = master+xpan ]; then
        log "master: REJECTED (master+xpan not enabled in M1.1b; XPAN mount stays; no identity tag, no candidate)"
        echo "master_x10: master+xpan not enabled in M1.1b (XPAN only; no identity/candidate)" >&2
      elif [ -f "$OFF_FLAG" ]; then
        log "master: NOT ENABLED (rollback flag set; run $0 enable to re-arm)"
        echo "master_x10: rollback flag set; master stays off until enable" >&2
      else
        log "master: NOT ENABLED (POP owns unit/feature in M1.1b; no identity, no candidate)"
        echo "master_x10: master not enabled with POP in M1.1b" >&2
      fi
    fi
    if [ -f "$OFF_FLAG" ]; then
      set_rollback_marker || log "apply: could not write camera rollback marker"
      log "apply: rollback flag is set; staying on the M1.1b rollback state (mount=$(mount_state))"
    fi
    case "$(mount_state)" in
      stock) apply_stock || fail "stock apply failed" ;;
      xpan) apply_xpan || fail "xpan apply failed" ;;
      master) apply_master || fail "master apply failed" ;;
      *) fail "unknown mount state: $(mount_state)" ;;
    esac
    # POP 路径在 apply_stock/apply_xpan 里写 pop-legacy，不要覆盖。
    if [ "$(cat "$APPLIED" 2>/dev/null)" != pop-legacy ]; then
      expected_applied > "$APPLIED"
    fi
    do_verify || fail "verify after apply failed"
    log "apply: done (state=$STATE applied=$(cat "$APPLIED" 2>/dev/null))"
    ;;
  stock)
    [ ! -f "$OFF_FLAG" ] || fail "rollback flag is set (run: $0 enable)"
    if [ "$(state_of)" != stock ]; then
      fail "stock requested but master/xpan is not off (state=$(state_of) master=$(master_want) xpan=$(xpan_want))"
    fi
    : > "$LOG" 2>/dev/null
    touch "$LOG" 2>/dev/null
    echo stock > "$REQUEST"
    apply_stock || fail "stock apply failed"
    if [ "$(cat "$APPLIED" 2>/dev/null)" != pop-legacy ]; then
      echo stock > "$APPLIED"
    fi
    do_verify || fail "verify after stock failed"
    log "stock: done"
    ;;
  off)
    : > "$LOG" 2>/dev/null
    touch "$LOG" 2>/dev/null
    STATE=$(state_of)
    log "off: rollback M1.1b (requested state=$STATE master=$(master_want) xpan=$(xpan_want))"
    touch "$OFF_FLAG" || fail "could not set rollback flag"
    set_rollback_marker || log "off: could not write camera rollback marker (candidate drop still fail-closed)"
    drop_own_layers "$UNIT_T" || fail "drop unit layer failed"
    drop_own_layers "$FEAT_T" || fail "drop feature layer failed"
    # master 候选层：只撤 payload/master_x10/* 的层，palette 的 algo 层不动。
    drop_own_layers "$ALGO_T" || fail "drop master candidate layer failed"
    echo "$STATE" > "$REQUEST"
    if [ -f "$MODDIR/config/pop" ]; then
      # POP 的 retro_camera_case/feature 链由 pop.sh 持有；不在这里覆盖。
      echo pop-legacy > "$APPLIED"
      log "off: POP owns unit/feature, left alone"
    else
      case "$(mount_state)" in
        stock) apply_stock || { echo failed-off > "$APPLIED"; fail "stock restore failed"; } ;;
        xpan) apply_xpan || { echo failed-off > "$APPLIED"; fail "xpan restore failed"; } ;;
      esac
      expected_applied > "$APPLIED"
    fi
    do_verify || fail "verify after off failed"
    log "off: done (back to M1.0b stock/xpan; candidate kept sealed; camera marker set; mode_data.db untouched)"
    ;;
  enable)
    rm -f "$OFF_FLAG" || fail "could not clear rollback flag"
    clear_rollback_marker
    : > "$LOG" 2>/dev/null
    touch "$LOG" 2>/dev/null
    STATE=$(state_of)
    echo "$STATE" > "$REQUEST"
    log "enable: rollback flags cleared (module + camera), state=$STATE"
    if master_requested; then
      if master_enabled; then
        log "master: ENABLED in M1.1b (identity 2.0 only + sealed candidate)"
      else
        log "master: NOT ENABLED ($(reject_reason))"
      fi
    fi
    case "$(mount_state)" in
      stock) apply_stock || fail "stock apply failed" ;;
      xpan) apply_xpan || fail "xpan apply failed" ;;
      master) apply_master || fail "master apply failed" ;;
    esac
    if [ "$(cat "$APPLIED" 2>/dev/null)" != pop-legacy ]; then
      expected_applied > "$APPLIED"
    fi
    do_verify || fail "verify after enable failed"
    log "enable: done ($STATE)"
    ;;
  verify)
    do_verify || exit 1
    ;;
  status)
    STATE=$(state_of)
    echo "requested: master=$(master_want) xpan=$(xpan_want) state=$STATE"
    echo "rollback flag: $([ -f "$OFF_FLAG" ] && echo on || echo off)"
    echo "rollback marker (camera): $([ -f "$X10_OFF_MARK" ] && echo present || echo absent)"
    echo "request receipt: $(cat "$REQUEST" 2>/dev/null)"
    echo "applied receipt: $(cat "$APPLIED" 2>/dev/null)"
    if master_enabled; then
      if candidate_mounted; then
        echo "master: enabled (candidate mounted; M1.1b identity 2.0 only)"
      else
        echo "master: REQUESTED BUT CANDIDATE NOT MOUNTED (run apply; identity fail-closed)"
      fi
    elif master_requested; then
      echo "master: NOT ENABLED in M1.1b ($(reject_reason))"
    else
      echo "master: off"
    fi
    for pair in "unit:$UNIT_T" "feature:$FEAT_T"; do
      NAME=${pair%%:*}
      T=${pair#*:}
      if [ -f "$T" ]; then
        echo "$NAME: $(size_of "$T") B md5=$(md5_of "$T") sha256=$(sha_of "$T") root=$(top_root "$T")"
      else
        echo "$NAME: missing"
      fi
    done
    echo "expected unit: $(unit_source)"
    FEAT_SRC=$(feature_source)
    echo "expected feature: ${FEAT_SRC:-<POP owns>}"
    echo "mount state: $(mount_state)"
    if [ -f "$MASTER_ALGO" ]; then
      echo "master candidate: $(size_of "$MASTER_ALGO") B md5=$(md5_of "$MASTER_ALGO") mounted=$(candidate_mounted && echo yes || echo no)"
    else
      echo "master candidate: missing"
    fi
    ;;
  algo-owner)
    if master_enabled; then echo master; else echo palette; fi
    ;;
  unit-source)
    unit_source
    ;;
  feature-source)
    feature_source
    ;;
  master-candidate)
    candidate_report
    ;;
  *)
    echo "usage: $0 apply [--request-master]|stock|off|enable|verify|status|unit-source|feature-source|master-candidate" >&2
    exit 2
    ;;
esac
