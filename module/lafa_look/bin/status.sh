#!/system/bin/sh
# OmniCam Hydrogen - 挂载体检（第 85 轮）
#
# 回答两个问题，每个功能一行：
#   1) 该挂的挂上了没有（mountinfo 里有没有这个挂载点）
#   2) 挂上去的是不是我们要的那份（md5 对不对；设备号只能说明"有东西盖住"，说明不了内容）
#
# 输出格式：key<TAB>state<TAB>说明，state = ok | warn | bad
# App 主页「注入状态」卡片直接读它（local.jiege.ui.MountReport）；手动跑：
#   su -c 'sh /data/adb/modules/lafa_look/bin/status.sh'
#
# 为什么不在 App 里直接 stat /odm：
#   App 里的 su 会新建私有挂载命名空间（HANDOFF 8.9 第 208 条），在里面 mount 只对自己可见；
#   反过来，用哪个视图回答"相机看到什么"也得说清楚。这里统一按全局视图判：/proc/1/root 就是
#   init 的根目录，也就是 service.sh 做挂载的那个命名空间。读不到才退回本进程视图，并标一行
#   warning（#	 warn	...），免得把"看不见"当成"没挂"。

set -u
SELF=${0%/*}
case "$SELF" in
  */*) MODDIR=$(cd "$SELF/.." 2>/dev/null && pwd) ;;
  *)   MODDIR= ;;
esac
[ -n "${MODDIR:-}" ] || MODDIR=/data/adb/modules/lafa_look
[ -d "$MODDIR" ] || { echo "mod	bad	模块目录 $MODDIR 不存在"; exit 0; }

BUSY=/data/adb/ksu/bin/busybox
MD5=md5sum
STAT=stat
[ -x "$BUSY" ] && { MD5="$BUSY md5sum"; STAT="$BUSY stat"; }

# 全局视图根；空 = 退回本进程视图
ROOT=
[ -d /proc/1/root/odm/etc/camera ] && ROOT=/proc/1/root
MI=/proc/1/mountinfo
[ -r "$MI" ] || MI=/proc/self/mountinfo

say() { printf '%s\t%s\t%s\n' "$1" "$2" "$3"; }
# 把 /odm 路径映射到当前视图
p() { printf '%s%s' "$ROOT" "$1"; }
sum() { $MD5 "$1" 2>/dev/null | cut -d' ' -f1; }
# 这个 md5 是 looks/ 里的哪一张（认出来好说人话）
which_look() {
  for F in "$MODDIR"/looks/*.lmt; do
    [ -f "$F" ] || continue
    [ "$(sum "$F")" = "$1" ] && { B=${F##*/}; echo "${B%.lmt}"; return; }
  done
  echo ""
}
# mountinfo 第 5 段是挂载点，前后各一个空格
mounted() { grep -qF " $1 " "$MI" 2>/dev/null; }
strip() { tr -d ' \r\n'; }

if [ -z "$ROOT" ]; then
  printf '#\twarn\t%s\n' "读不到 /proc/1/root，以下按本进程视图判断（可能与相机看到的不同）"
fi

# 一键还原写过 daemon_stop：这时"什么都没挂"是正常状态，不该报红。
RESTORED=0
[ -f "$MODDIR/config/daemon_stop" ] && RESTORED=1

# ------------------------------------------------------------------ 守护进程
if [ -f "$MODDIR/config/daemon_stop" ]; then
  . "$MODDIR/bin/lifecycle.sh"
  if [ "$MI" = /proc/1/mountinfo ] && remaining=$(owned_mounts "$MI") && [ -z "$remaining" ]; then
    say daemon ok "已停用，本模块挂载已撤掉"
  else
    say daemon bad "已停用，但仍有挂载或无法验证"
  fi
else
  # The PID file is diagnostic only. Check that a service process actually exists.
  SCAN=
  for P in /proc/[0-9]*; do
    [ -r "$P/cmdline" ] || continue
    if tr '\000' '\n' < "$P/cmdline" 2>/dev/null | grep -Fxq "$MODDIR/service.sh"; then
      SCAN=${P#/proc/}
      break
    fi
  done
  if [ -n "$SCAN" ]; then
    say daemon ok "在跑（pid $SCAN）"
  else
    say daemon bad "没在跑：开机脚本没执行或已退出，之后的切换不会生效"
  fi
fi

# ------------------------------------------------------------------ 滤镜表（look）
CUR=$(cat "$MODDIR/config/current" 2>/dev/null | strip)
if [ -z "$CUR" ] || [ "$CUR" = "stock" ]; then
  N_M=0; N_T=0
  for S in 0 1 2 3; do
    for N in 0 1 2 3 4 5 6 7; do
      T=/odm/etc/camera/basictone/lmt/Photo/Sensor$S/LMTLut$N
      [ -f "$(p "$T")" ] || continue
      N_T=$((N_T+1))
      mounted "$T" && N_M=$((N_M+1))
    done
  done
  if [ "$N_M" = 0 ]; then
    say look ok "原厂：$N_T 个槽位都没挂载"
  else
    say look warn "设为原厂，但还挂着 $N_M/$N_T 个槽位（没撤干净）"
  fi
else
  SRC=$MODDIR/looks/$CUR.lmt
  if [ ! -f "$SRC" ]; then
    say look bad "配置里的 look「$CUR」在模块里找不到（looks/ 下没有这张表）"
  else
    WANT=$(sum "$SRC")
    N_M=0; N_T=0; MISS=
    for S in 0 1 2 3; do
      for N in 0 1 2 3 4 5 6 7; do
        T=/odm/etc/camera/basictone/lmt/Photo/Sensor$S/LMTLut$N
        [ -f "$(p "$T")" ] || continue
        N_T=$((N_T+1))
        if mounted "$T"; then N_M=$((N_M+1)); else MISS="$MISS LMTLut$N@S$S"; fi
      done
    done
    if [ "$N_M" = 0 ]; then
      if [ "$RESTORED" = 1 ]; then say look ok "已一键还原：一张都没挂（原厂表）"
      else say look bad "一张都没挂（守护进程没跑，或开机脚本没执行）"; fi
    elif [ "$N_M" -lt "$N_T" ]; then
      say look bad "只挂了 $N_M/$N_T：缺$(echo "$MISS" | cut -c1-50)"
    else
      T0=/odm/etc/camera/basictone/lmt/Photo/Sensor0/LMTLut0
      GOT=$(sum "$(p "$T0")")
      if [ "$GOT" = "$WANT" ]; then
        say look ok "$N_M/$N_T 已挂载，内容 = $CUR"
      else
        # 文件被换过（adb push / 重新烘表）而挂载还指着旧 inode，是这套模块最常见的"看着挂了其实旧"。
        IN_M=$($STAT -c %i "$(p "$T0")" 2>/dev/null)
        IN_S=$($STAT -c %i "$SRC" 2>/dev/null)
        OTHER=$(which_look "$GOT")
        if [ -n "$IN_M" ] && [ -n "$IN_S" ] && [ "$IN_M" != "$IN_S" ]; then
          say look bad "挂着的是旧版本：looks/$CUR.lmt 换过文件但没重挂（inode $IN_M ≠ $IN_S），选中一次或重起守护进程即可"
        elif [ -n "$OTHER" ]; then
          say look bad "挂着的是另一张表（$OTHER），不是 $CUR"
        else
          say look bad "挂着但内容不认识（跟 looks/ 里任何一张都对不上）"
        fi
      fi
    fi
  fi
fi

# ------------------------------------------------------------------ 大师 6 槽
M=$(cat "$MODDIR/config/master_applied" 2>/dev/null | strip)
case "$M" in
  on*)
    SRC=$MODDIR/payload/master/master64_luma.lmt
    if [ ! -f "$SRC" ]; then
      say master bad "payload/master/master64_luma.lmt 不在"
    else
      WANT=$(sum "$SRC"); N_M=0; N_T=0; BAD=
      for N in 0 1 2 3 4 5; do
        T=/odm/etc/camera/basictone/lmt/LMTLut$N
        [ -f "$(p "$T")" ] || continue
        N_T=$((N_T+1))
        if mounted "$T" && [ "$(sum "$(p "$T")")" = "$WANT" ]; then N_M=$((N_M+1)); else BAD="$BAD$N "; fi
      done
      if [ "$N_M" = "$N_T" ] && [ "$N_T" != 0 ]; then
        say master ok "$N_M/$N_T 已挂载，内容 = master64_luma"
      elif [ "$N_M" = 0 ]; then
        if [ "$RESTORED" = 1 ]; then say master ok "已一键还原：原厂表（未挂载）"
        else say master bad "应开但一个槽都没挂（守护进程没跑？）"; fi
      else
        say master bad "只对了 $N_M/$N_T（槽 $BAD 不匹配）"
      fi
    fi
    ;;
  off*)
    STOCK=/data/adb/lafa_stock_lmt
    N_M=0; N_T=0; WRONG=
    for N in 0 1 2 3 4 5; do
      T=/odm/etc/camera/basictone/lmt/LMTLut$N
      [ -f "$(p "$T")" ] || continue
      N_T=$((N_T+1))
      if mounted "$T"; then
        SW=$(sum "$STOCK/LMTLut$N")
        if [ -n "$SW" ] && [ "$(sum "$(p "$T")")" = "$SW" ]; then N_M=$((N_M+1)); else WRONG="$WRONG$N "; fi
      fi
    done
    if [ -n "$WRONG" ]; then
      say master bad "已设关，但槽 $WRONG 挂的不是原厂表"
    elif [ "$N_M" = 0 ]; then
      say master ok "原厂（$N_T 个槽都没挂载）"
    else
      say master ok "已盖回原厂（$N_M/$N_T 个槽挂原厂副本）"
    fi
    ;;
  failed-on)
    say master bad "未能应用大师色彩表（请查看模块日志）"
    ;;
  failed-off)
    say master bad "未能核对六槽均为原厂表（请查看模块日志）"
    ;;
  *)
    say master warn "还没记录状态（守护进程没跑过），当前可能不对"
    ;;
esac

# ------------------------------------------------------------------ 饱和度 SC 表
S=$(cat "$MODDIR/config/sc_lut_applied" 2>/dev/null | strip)
case "$S" in
  on*)
    DIR=$MODDIR/payload/sc_lut; WANT_OK=1; N_M=0; N_T=0
    for N in 0 1 2 3 4 5 6 7 8; do
      T=/odm/etc/camera/basictone/lmt/SC32Lut$N
      [ -f "$(p "$T")" ] || continue
      N_T=$((N_T+1))
      W=$(sum "$DIR/SC32Lut$N")
      if mounted "$T" && [ -n "$W" ] && [ "$(sum "$(p "$T")")" = "$W" ]; then N_M=$((N_M+1)); fi
    done
    if [ "$N_M" = "$N_T" ] && [ "$N_T" != 0 ]; then
      say sc ok "$N_M/$N_T 已挂载，内容 = 模块的 SC 表"
    elif [ "$N_M" = 0 ]; then
      if [ "$RESTORED" = 1 ]; then say sc ok "已一键还原：原厂表（未挂载）"
      else say sc bad "应开但一张都没挂（守护进程没跑？）"; fi
    else
      say sc bad "只有 $N_M/$N_T 张对（饱和度滑杆会退回原厂那种几乎没变化的幅度）"
    fi
    ;;
  off*)
    STOCK=/data/adb/lafa_stock_sc; N_M=0; N_T=0; WRONG=0
    for N in 0 1 2 3 4 5 6 7 8; do
      T=/odm/etc/camera/basictone/lmt/SC32Lut$N
      [ -f "$(p "$T")" ] || continue
      N_T=$((N_T+1))
      if mounted "$T"; then
        SW=$(sum "$STOCK/SC32Lut$N")
        [ -n "$SW" ] && [ "$(sum "$(p "$T")")" = "$SW" ] && N_M=$((N_M+1)) || WRONG=$((WRONG+1))
      fi
    done
    if [ "$WRONG" != 0 ]; then say sc bad "$WRONG 张槽位挂的不是原厂表"
    elif [ "$N_M" = 0 ]; then say sc ok "原厂（未挂载）"
    else say sc ok "已盖回原厂（$N_M/$N_T 张）"; fi
    ;;
  *)
    say sc warn "还没记录状态（守护进程没跑过）"
    ;;
esac

# ------------------------------------------------------------------ 滤镜 LUT 目录
T=/odm/etc/camera/meishe_lut
if mounted "$T"; then
  HAVE=$(ls "$(p "$T")"/lafa_*.bin 2>/dev/null | wc -l | strip)
  if [ "$HAVE" = 0 ]; then
    say luts ok "已挂载，旧色彩滤镜已移除"
  else
    say luts warn "已挂载，仍有 $HAVE 个旧色彩滤镜文件"
  fi
else
  if [ "$RESTORED" = 1 ]; then say luts ok "已一键还原：相机读原厂 LUT"
  else say luts bad "没挂载：POP 颜色表无法装入"
  fi
fi

# ------------------------------------------------------------------ 相机配置表（unit + feature）
# 谁最后挂上就是谁：pop.sh -> hp.sh -> master_sat.sh（SAT 常驻，最后挂）。这里不猜顺序，
# 直接把内容跟三个 payload 比一遍，命中哪个就说哪个；都不命中说明被别的东西盖了。
which_payload() {
  M=$1; shift
  for F in "$@"; do
    [ -f "$F" ] || continue
    [ "$(sum "$F")" = "$M" ] && { D=${F%/*}; echo "${D##*/}"; return; }
  done
  echo ""
}
FEATURE=/odm/etc/camera/config/camera_unit_feature_config.protobuf
UNIT=/odm/etc/camera/config/camera_unit_config

F_STATE=0; F_TEXT=
if mounted "$FEATURE"; then
  NAME=$(which_payload "$(sum "$(p "$FEATURE")")" \
    "$MODDIR/payload/master_sat/camera_unit_feature_config.protobuf" \
    "$MODDIR/payload/hp/camera_unit_feature_config.protobuf" \
    "$MODDIR/payload/master_x10/stock/camera_unit_feature_config.protobuf" \
    "$MODDIR/payload/pop_seed/camera_unit_feature_config.protobuf")
  if [ -n "$NAME" ]; then F_TEXT="feature=$NAME"; F_STATE=1; else F_TEXT="feature 内容不是模块的任何一份"; F_STATE=-1; fi
elif [ "$RESTORED" = 1 ]; then
  F_TEXT="feature=原厂（已还原）"; F_STATE=1
else
  F_TEXT="feature 没挂载"; F_STATE=-1
fi

U_STATE=0; U_TEXT=
if mounted "$UNIT"; then
  NAME=$(which_payload "$(sum "$(p "$UNIT")")" \
    "$MODDIR/payload/xpan/camera_unit_config" \
    "$MODDIR/payload/master_sat/camera_unit_config" \
    "$MODDIR/payload/master_x10/xpan/camera_unit_config" \
    "$MODDIR/payload/master_x10/stock/camera_unit_config" \
    "$MODDIR/payload/pop_seed/camera_unit_config")
  if [ -n "$NAME" ]; then U_TEXT="unit=$NAME"; U_STATE=1; else U_TEXT="unit 内容不是模块的任何一份"; U_STATE=-1; fi
elif [ "$RESTORED" = 1 ]; then
  U_TEXT="unit=原厂（已还原）"; U_STATE=1
else
  U_TEXT="unit 没挂载"; U_STATE=-1
fi

if [ "$F_STATE" = 1 ] && [ "$U_STATE" = 1 ]; then
  say config ok "$F_TEXT；$U_TEXT"
elif [ "$F_STATE" = -1 ] || [ "$U_STATE" = -1 ]; then
  say config bad "$F_TEXT；$U_TEXT"
else
  say config warn "$F_TEXT；$U_TEXT"
fi

# ------------------------------------------------------------------ XPAN 开关（第 128 轮）
XPAN_PAYLOAD="$MODDIR/payload/xpan/camera_unit_config"
if [ -f "$MODDIR/config/xpan" ]; then
  if [ ! -f "$XPAN_PAYLOAD" ]; then
    say xpan bad "开关开着，但 payload/xpan/camera_unit_config 不在"
  elif [ -f "$(p "$UNIT")" ] && [ "$(sum "$(p "$UNIT")")" = "$(sum "$XPAN_PAYLOAD")" ]; then
    say xpan ok "开关开着，unit 是 XPAN 版"
  else
    say xpan bad "开关开着，但 unit 不是 XPAN 版（进模式会冻）"
  fi
else
  if [ -f "$XPAN_PAYLOAD" ] && [ -f "$(p "$UNIT")" ] && [ "$(sum "$(p "$UNIT")")" = "$(sum "$XPAN_PAYLOAD")" ]; then
    say xpan warn "开关关着，但 unit 还是 XPAN 版（改一次开关或重启后回到 SAT 版）"
  else
    say xpan ok "未开启"
  fi
fi

# ------------------------------------------------------------------ POP 四件套
POP_TARGETS="/odm/etc/camera/config/camera_unit_config /odm/etc/camera/config/camera_unit_feature_config.protobuf /odm/etc/camera/basictone /odm/etc/camera/filters_lut"
if [ -f "$MODDIR/config/pop" ]; then
  MISS=
  for T in $POP_TARGETS; do mounted "$T" || MISS="$MISS ${T##*/}"; done
  if [ -n "$MISS" ]; then
    say pop bad "开关开着，但缺$MISS：进去会冻结、切不走"
  elif [ ! -f "$(p /odm/etc/camera/basictone/setting_Retro/SimTool_Master.ini)" ]; then
    say pop bad "四件套都在，但缺 setting_Retro/SimTool_Master.ini（预览会过曝）"
  else
    say pop ok "四件套 + POP 调色参数都在"
  fi
else
  # unit / feature 平时由 SAT 常驻挂着，不算 POP 的残留；只看 POP 自己的两处目录。
  N_M=0
  for T in /odm/etc/camera/basictone /odm/etc/camera/filters_lut; do
    mounted "$T" && N_M=$((N_M+1))
  done
  if [ "$N_M" = 0 ]; then say pop ok "未开启"; else say pop warn "开关关着，但 POP 的目录还挂着 $N_M 处（可能没撤干净）"; fi
fi

# ------------------------------------------------------------------ 21mm 换镜头点
T=/odm/etc/camera/CameraHWConfiguration.config
SRC=/data/adb/lafa_look/wide21/CameraHWConfiguration.config
WANT=$(MODDIR="$MODDIR" sh "$MODDIR/bin/wide21.sh" requested 2>/dev/null) || WANT=
if [ "$WANT" = on ]; then
  if mounted "$T"; then
    if [ -f "$SRC" ] && [ "$(sum "$(p "$T")")" = "$(sum "$SRC")" ]; then
      say wide21 ok "已挂载（换镜头点 0.875）"
    else
      say wide21 bad "挂着，但内容不是我们的表"
    fi
  else
    say wide21 bad "开关开着，但没挂载（HAL 读的还是原厂表）"
  fi
elif [ "$WANT" = off ]; then
  if mounted "$T"; then say wide21 warn "开关关着，但仍挂着（可能没撤干净）"; else say wide21 ok "未开启"; fi
else
  say wide21 warn "无法读取 21mm 开关"
fi

exit 0
