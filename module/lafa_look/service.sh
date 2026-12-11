#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/bin/lifecycle.sh"

# 脚本权限自愈（第 85 轮真机）：`ksud module install` 解压 zip 时不保留可执行位，
# 刷完包里所有 bin/*.sh 都是 644，于是下面每一个 `[ -x ... ]` 判断都失败 ——
# 表现是"开机后 SC 表、SAT 之类的开关功能全部静默不执行"，而 service.sh 自己照样跑（它被 sh 调用，
# 不需要可执行位）。每次开机先把权限补回来，代价是几十毫秒。
chmod 755 "$MODDIR"/*.sh "$MODDIR"/bin/*.sh 2>/dev/null

# 全局总开关（第 84 轮）：一键还原 / 卸载会写这个文件。开机时看到它就整个不跑，
# 保证「还原过 = 真的还原」，不会因为重启又挂回来。
if [ -f "$MODDIR/config/daemon_stop" ]; then
  echo "OmniCam Hydrogen: daemon_stop present, module inactive this boot" >&2
  exit 0
fi

# 诊断日志（第 86 轮）：默认常开、开机最先起，这样开机阶段的相机日志也留得住。
# 用户什么都不用点；出问题时 App 里「导出日志」会把 /data/adb/lafa_logs 一起打包。
# 关掉：touch config/logs_off 后重启。详见 bin/logs.sh 顶部注释。
[ -x "$MODDIR/bin/logs.sh" ] && sh "$MODDIR/bin/logs.sh" start >/dev/null 2>&1

# Wait for /odm camera files and a settled boot.
i=0
while [ $i -lt 120 ]; do
  [ -f /odm/etc/camera/basictone/lmt/Photo/Sensor0/LMTLut0 ] && [ "$(getprop sys.boot_completed)" = "1" ] && break
  sleep 2; i=$((i+1))
done

lock_module || exit 1
[ ! -f "$MODDIR/config/daemon_stop" ] || { unlock_module; exit 0; }

# 暗片护栏（第 271 轮）：**默认关 = 原厂逻辑**。
# 开：touch config/darkfix（或 sh bin/darkfix.sh on）→ 把 HybridRaw 基准帧钉在 EV0 帧 0，
# 修掉「夜间 9 帧计划里长曝光帧（下标 8）被当成 EV0 候选 → 落盘线性帧 → 照片全黑」。
# 关：rm config/darkfix（或 sh bin/darkfix.sh off）→ 清空属性，回到原厂"挑最清晰帧"。
# 属性是 persist.*（会跨重启），所以关掉时必须主动清空，否则关不掉。
# 代价：钉死会失去全场景的"挑最清晰 EV0 帧"，白天也会降级。细节见 bin/darkfix.sh。
[ -x "$MODDIR/bin/darkfix.sh" ] && sh "$MODDIR/bin/darkfix.sh" apply >/dev/null 2>&1

# 不做版本检测（第 84 轮决定）：测试员就是要测不同系统/相机版本下哪些功能可用，
# 所以任何版本都照常挂载。安全性由「卸载即还原 + 重启即恢复」保证，见 uninstall.sh /
# bin/restore.sh：/odm 是只读分区，模块只做内存 bind，重启就没了。

# 2026-11-13（续四十七）：清掉「孤儿延迟拍照任务」目录。
# APS 的延迟作业（capture_defer）参数只活在内存里，进程一退就没了；可
# /data/vendor/camera_process/<user>/job_<..> 目录会留在磁盘上。下次开相机时 APS 会尝试恢复它，
# 找不到参数就把空参数对象塞给 APS 工作线程，工作线程随即在 pthread_mutex_lock 上段错误
# （fault addr 0x4348），相机进程被带走 —— 用户看到的就是「拍完点成片、返回时相机没了」。
# 判据：目录超过 10 分钟没动过即视为孤儿（相机正常收尾时会在几秒内自己删掉）。
for CAMUSER in /data/vendor/camera_process/*; do
  [ -d "$CAMUSER" ] || continue
  for JOB in "$CAMUSER"/job_*; do
    [ -d "$JOB" ] || continue
    if [ -n "$(find "$JOB" -maxdepth 0 -mmin +10 2>/dev/null)" ]; then
      rm -rf "$JOB" 2>/dev/null && echo "cleaned stale aps job: $JOB"
    fi
  done
done

# 理光 GR 专属 LMT 目录（第 82 轮 · B 步）。必须在 apply.sh / pop.sh 之前跑：那之前 /odm
# 还是原厂 erofs（没有被 LOOK 挂载、POP 整目录 bind、大师表盖住），拷贝出来的 41MB lmt 树才干净。
# 这一步只建目录、不改任何读取路径，所以对用户不可见；真正的重定向留到下一步。
sh "$MODDIR/bin/gr_lmt.sh" >/dev/null

# Retire the old ordinary-photo colour selection on upgrade.
mkdir -p "$MODDIR/config"
echo stock > "$MODDIR/config/current"
echo stock > "$MODDIR/config/applied"
echo stock > "$MODDIR/config/request"
rm -f /data/user/0/com.oplus.camera/files/lafa_request /data/user/0/com.oplus.camera/files/lafa_applied

# POP still needs the writable LUT directory.
sh "$MODDIR/bin/mslut.sh" >/dev/null 2>&1

# 原厂根 LMT 的干净副本（2026-11-14 第 82 轮）。POP 会把 /odm/etc/camera/basictone 整目录 bind 走，
# 之后 /data/adb/pop 那份也被我们挂过大师表，不能再当"原厂"。开 POP 之前先从 /odm 抄一份，
# master_lmt.sh off 用它把原厂表 bind 回 6 个根槽（叠层撤不干净时也能保证内容对）。
STOCK_DIR=/data/adb/lafa_stock_lmt
if [ ! -f "$STOCK_DIR/LMTLut0" ] && [ -f /odm/etc/camera/basictone/lmt/LMTLut0 ]; then
  mkdir -p "$STOCK_DIR"
  for n in 0 1 2 3 4 5; do
    S=/odm/etc/camera/basictone/lmt/LMTLut$n
    [ -f "$S" ] || continue
    cp "$S" "$STOCK_DIR/LMTLut$n" && chmod 644 "$STOCK_DIR/LMTLut$n"
    chcon u:object_r:vendor_configs_file:s0 "$STOCK_DIR/LMTLut$n" 2>/dev/null
  done
fi

# 重刷模块会清空 config/ 下的现场开关（zip 只带 config/current）。这里按应用设置把「应该开着」的
# 开关补回来，避免出现「设置页显示开着、模块其实关着」的静默不一致——2026-12-01 第 262 轮就是
# 因此让主摄满画幅的 HAL 表一直没挂（wide21.sh 读到的是关）。只补不删：要关仍以 flag 文件为准。
restore_app_flags() {
  local prefs key flag pair
  prefs=$(ls /data/misc/apexdata/*/prefs/local.zk.camera/module_settings.xml 2>/dev/null | head -1)
  [ -z "$prefs" ] && prefs=/data/user/0/local.zk.camera/shared_prefs/module_settings.xml
  [ -f "$prefs" ] || return 0
  for pair in xpan_mode:xpan palette:palette_on hasselblad_hp:hp; do
    key=${pair%%:*}
    flag=${pair#*:}
    [ -f "$MODDIR/config/$flag" ] && continue
    grep -q "name=\"$key\" value=\"true\"" "$prefs" 2>/dev/null && touch "$MODDIR/config/$flag"
  done
}
restore_app_flags

# POP (retroCamera) config layers. Dying without them is worse than not having POP: the mode row
# lives in the camera's private mode_data.db, so the app keeps listing POP while the configs are
# gone, and entering it freezes the viewfinder. `touch config/pop` turns this on; to turn it off,
# remove that flag and run tools/pop_rollback.sh (it also drops the mode_data.db row).
[ -f "$MODDIR/config/pop" ] && sh "$MODDIR/bin/pop.sh" >/dev/null 2>&1
# pop.sh 内部已经跑过 hp.sh（它要先把 HP 的 feature 补进去）。POP 开着时这里**不能**再跑一次
# hp.sh：那会在 SAT 的 feature 之上再 bind 一层，toybox 的 bind-on-bind 会顺带把挂载点落到
# payload 源文件上，把 SAT 的 feature 盖成 HP 版（2026-11-12 续四十二实测）。
if [ ! -f "$MODDIR/config/pop" ] && [ -f "$MODDIR/config/hp" ]; then
  sh "$MODDIR/bin/hp.sh" >/dev/null 2>&1
fi
hp_want() {
  if [ -f "$MODDIR/config/hp" ]; then echo on; else echo off; fi
}
hp_record() {
  if sh "$MODDIR/bin/hp.sh" verify "$1" > "$MODDIR/config/hp.log" 2>&1; then
    echo "$1" > "$MODDIR/config/hp_applied"
  else
    echo "failed-$1" > "$MODDIR/config/hp_applied"
  fi
}
# POP 总开关的"已应用"回执（第 88 轮）：守护进程比较 config/pop 与这个值，变了就调
# bin/pop_on.sh / bin/pop_off.sh。开机这一段已经按标记挂过（或没挂）POP，所以这里直接对齐。
[ -f "$MODDIR/config/pop" ] && echo on > "$MODDIR/config/pop_applied" || echo off > "$MODDIR/config/pop_applied"

# XPAN 开关的前提（第 128 轮）：payload 不在就自动把标记删掉 —— 门控开了但 native 没注册，
# 结果就是「入口在、进去冻住」。对应脚本 bin/xpan.sh 负责切换与重建模式库。
if [ -f "$MODDIR/config/xpan" ] &&
    [ ! -f "$MODDIR/payload/master_x10/xpan/camera_unit_config" ] &&
    [ ! -f "$MODDIR/payload/xpan/camera_unit_config" ]; then
  rm -f "$MODDIR/config/xpan" 2>/dev/null
  echo "OmniCam Hydrogen: xpan payload missing, flag cleared" >&2
fi

# 大师 X10 M1.0a/b/M1.1a：唯一最后写者。大师关 + XPAN 关时挂原厂 stock unit（professional_case
# 全 var_camera）；大师关 + XPAN 开时挂最小 XPAN 变体（stock + xpan 注册，不继承大师 SAT）；
# 大师开在 M1.1a 未启用：master 请求由 master_x10 记 not-enabled，不挂 master_sat，也不挂
# 配置候选（payload/master_x10/master/ 只封存）。旧 pop.sh 末尾会调 master_sat.sh，
# 所以 POP 切换后也必须再调一次 master_x10，确保它是最后写者。
# pop.sh / hp.sh 会整文件重挂 unit / feature，所以必须放在它们之后；脚本幂等。
[ -x "$MODDIR/bin/master_x10.sh" ] && sh "$MODDIR/bin/master_x10.sh" apply >/dev/null 2>&1
# Verify the final feature table, which can be supplied by SAT rather than HP.
hp_record "$(hp_want)"
# 开机重新核对现有回执，未完成的切换交给守护进程。
sh "$MODDIR/bin/xpan.sh" verify >/dev/null 2>&1

# BasicTone SC 表（第 60 轮）：大师效果栏「饱和度」的实际载体。默认常开；
# touch config/sc_lut_off 关掉（饱和度就退回原厂那种几乎看不出变化的幅度）。
if [ -x "$MODDIR/bin/sc_lut.sh" ]; then
  if [ -f "$MODDIR/config/sc_lut_off" ]; then
    sh "$MODDIR/bin/sc_lut.sh" off >/dev/null 2>&1
  else
    sh "$MODDIR/bin/sc_lut.sh" on >/dev/null 2>&1
  fi
fi

# Palette chain (X9U/QTI): libs + camera configs + basictone merge + SDK dex. Must run after
# POP/HP/master_sat/SC binds so the merge copies the final live basictone. Fail-safe.
palette_want() {
  if [ -f "$MODDIR/config/palette_on" ] && [ ! -f "$MODDIR/config/palette_off" ]; then
    echo on
  else
    echo off
  fi
}
GALLERY=/data/user/0/com.coloros.gallery3d
GALLERY_IPU=$GALLERY/files/jiege_ipu
GALLERY_JAR=$MODDIR/payload/ipu/com.oplus.camera.unit.sdk.jar
GALLERY_SDK=$GALLERY_IPU/com.oplus.camera.unit.sdk.jar
GALLERY_READY=$GALLERY_IPU/ready
palette_apply() {
  # A new gallery process must not load the SDK while its underlying mounts are changing.
  if [ -e "$GALLERY_READY" ]; then rm -f "$GALLERY_READY" || return 1; fi
  sh "$MODDIR/bin/palette.sh" apply > "$MODDIR/config/palette.log" 2>&1
}

# MF-1 fix: palette_apply mounts palette/config/oplus_camera_algo_switch_config
# unconditionally when its top layer is not palette. That covers the M1.1b master
# candidate. Re-run the single writer after every palette_apply so master_x10 is
# the last writer (boot and daemon); otherwise the switch stays "on" while the
# candidate is gone and the identity is fail-closed.
master_x10_apply() {
  [ -x "$MODDIR/bin/master_x10.sh" ] || return 0
  sh "$MODDIR/bin/master_x10.sh" apply >/dev/null 2>&1
}
PALETTE_APP=/data/user/0/com.oplus.camera/files
PALETTE_FAILED=
if [ "$(palette_want)" = off ] || [ -d "$PALETTE_APP" ]; then
  palette_apply || PALETTE_FAILED=$(palette_want)
else
  # The early libraries are ready, but the app's encrypted files may still be locked.
  rm -f "$MODDIR/config/palette_applied"
fi
# MF-1: palette_apply can cover the master candidate; master_x10 must be the last writer.
master_x10_apply

# Gallery colour palette (17.10.7): the same X10 camera unit SDK (one classes.dex) goes into the
# gallery's private dir, where the gallery hook replaces its SDK class loader with one over it. The
# editor renders through the /odm shim and the basictone palette tables this script mounts, so stage
# only while the palette chain is on; palette off (or files/jiege/no_gallery_palette in the gallery
# data dir) leaves the stock editor. Root-owned 0444, SELinux category taken from the dir.
gallery_want() {
  local applied stamp
  if [ "$1" = on ] && [ -z "$PALETTE_FAILED" ] &&
      [ -d "$GALLERY/files" ] && [ -s "$GALLERY_JAR" ] &&
      read -r applied stamp 2>/dev/null < "$MODDIR/config/palette_applied" &&
      [ "$applied" = on ]; then
    echo on
  else
    echo off
  fi
}
stage_gallery() {
  local owner label staged=$GALLERY_IPU/.jar.$$ ready_stage
  if [ "$1" != on ]; then
    rm -rf "$GALLERY_IPU"
    return
  fi
  owner=$(stat -c %u "$GALLERY") || return 1
  mkdir -p "$GALLERY_IPU" && rm -f "$GALLERY_READY" || return 1
  if ! cmp -s "$GALLERY_JAR" "$GALLERY_SDK"; then
    cp -f "$GALLERY_JAR" "$staged" && mv -f "$staged" "$GALLERY_SDK" ||
      { rm -f "$staged"; return 1; }
  fi
  chown 0:0 "$GALLERY_SDK" &&
    chmod 0444 "$GALLERY_SDK" &&
    chown "$owner:$owner" "$GALLERY_IPU" && chmod 0711 "$GALLERY_IPU" || return 1
  restorecon "$GALLERY_IPU" >/dev/null 2>&1
  # A root-owned file gets no MLS categories from restorecon; take the directory's.
  label=$(ls -dZ "$GALLERY_IPU" | awk '{print $1}')
  chcon "$label" "$GALLERY_SDK" || return 1
  ready_stage=$(mktemp "$GALLERY_IPU/.ready.XXXXXX") || return 1
  if ! printf '1\n' > "$ready_stage" || ! chmod 0444 "$ready_stage" ||
      ! chcon "$label" "$ready_stage" || ! mv -f "$ready_stage" "$GALLERY_READY"; then
    rm -f "$ready_stage"
    return 1
  fi
}
if ! stage_gallery "$(gallery_want "$(palette_want)")"; then
  rm -rf "$GALLERY_IPU"
  echo "gallery palette staging failed" >&2
fi

# Muse colour assets are private to the camera. Stage before optional late-boot work.
sh "$MODDIR/bin/master_color.sh" || echo "master colour staging failed" >&2

# 21mm 主摄满幅·HAL 半（第七十三轮）：换镜头点 [SATSwitchRatio] 0.9186 -> 0.875。
# post-fs-data.sh 已经先挂过一次（那时 HAL 还没起来）；这里再兜一次，顺便处理「关掉开关」的情况。
sh "$MODDIR/bin/wide21.sh" auto >/dev/null 2>&1

# The module is enabled again only after boot-time setup.
rm -f "$CAMERA_PAUSE" || echo "OmniCam: could not resume camera patches" >&2
unlock_module

# Apply camera mode and feature switches in the global mount namespace.
(
  CAM_DIR=/data/user/0/com.oplus.camera/files
  STOP=$MODDIR/config/daemon_stop
  # In a subshell $$ is the parent PID. Read the background shell's actual PID for diagnostics only.
  read -r daemon_pid rest </proc/self/stat
  printf '%s\n' "$daemon_pid" > "$MODDIR/config/daemon_pid" 2>/dev/null
  # 大师模式：6 张 64³ 表只对 professional（大师/专业）的预览是对的。GR 等模式读的是同一批
  # 槽位，挂着就会把它们的预览和成片一起压灰（第八十一轮）。所以跟着相机当前模式实时换表，
  # 不再杀相机：普通模式撤表、进大师/专业挂表（挂载对预览实时生效）。
  # 当前模式由相机进程在切换前写进 jiege/live_mode（LiveMode.java）。
  MASTER_MARK=$CAM_DIR/jiege/master_mode
  LIVE_MODE=$CAM_DIR/jiege/live_mode
  # 相机侧读得到的状态回执：LiveMode.awaitApplied() 会卡住模式切换，直到这里写好。
  MASTER_ECHO=$CAM_DIR/jiege/master_applied
  master_apply() {
    local wanted=$1 state
    if sh "$MODDIR/bin/master_lmt.sh" "$wanted" > "$MODDIR/config/master_lmt.log" 2>&1; then
      state=$wanted
    else
      state=failed-$wanted
    fi
    printf '%s\n' "$state" > "$MODDIR/config/master_applied"
    printf '%s\n' "$state" > "$MASTER_ECHO" 2>/dev/null
  }
  master_want() {
    [ -f "$MASTER_MARK" ] || { echo off; return; }
    case "$(cat "$LIVE_MODE" 2>/dev/null)" in
      professional|xpan) echo on ;;
      *) echo off ;;
    esac
  }
  lock_module || exit 1
  [ ! -f "$STOP" ] || { unlock_module; exit 0; }
  mkdir -p "$CAM_DIR/jiege"
  MW=$(master_want)
  master_apply "$MW"
  unlock_module
  XPAN_FAILED=
  PALETTE_DIRTY=0
  GAL_FAILED=
  while true; do
    # 一键还原 / 卸载写过 daemon_stop 就退出，不再重挂任何东西
    [ -f "$STOP" ] && break
    # 模块目录没了（KernelSU 卸载完成）也必须退出：否则下面读不到 hp_applied，
    # 每一轮都判定"开关变了"，会无限 am force-stop 相机，相机再也打不开。
    [ -d "$MODDIR" ] || break
    lock_module || break
    [ ! -f "$STOP" ] || { unlock_module; break; }
    # Palette is off by default; the capture hook keys off this marker and the app data dir
    # only shows up after the first unlock, so recreate it once CE storage is available.
    if [ -d "$CAM_DIR" ] && [ ! -e "$CAM_DIR/jiege/palette_capture_off" ] &&
        { [ ! -f "$MODDIR/config/palette_on" ] || [ -f "$MODDIR/config/palette_off" ]; }; then
      mkdir -p "$CAM_DIR/jiege" 2>/dev/null
      echo 1 > "$CAM_DIR/jiege/palette_capture_off" 2>/dev/null
      chmod 644 "$CAM_DIR/jiege/palette_capture_off" 2>/dev/null
    fi
    MW=$(master_want)
    MWA=$(cat "$MODDIR/config/master_applied" 2>/dev/null)
    # A failed request is retried on the next state change or reboot, not every 50 ms.
    if [ "$MW" != "$MWA" ] && [ "failed-$MW" != "$MWA" ]; then
      master_apply "$MW"
    fi
    # POP 总开关（第 88 轮）：设置页只写/删 config/pop，挂载与模式库由这里按脚本做。
    # 关闭时 pop_off.sh 会连相机私有库里的 retroCamera 行一起清掉，否则模式栏留一个
    # 「进去就冻住」的 POP。两个方向都会自己停一次相机，这里不再重复 am force-stop。
    HP_RECHECK=0
    POP=$( [ -f "$MODDIR/config/pop" ] && echo on || echo off )
    POPA=$(cat "$MODDIR/config/pop_applied" 2>/dev/null)
    if [ "$POP" != "$POPA" ]; then
      if [ "$POP" = "on" ]; then
        sh "$MODDIR/bin/pop_on.sh" >/dev/null 2>&1
      else
        sh "$MODDIR/bin/pop_off.sh" >/dev/null 2>&1
      fi
      echo "$POP" > "$MODDIR/config/pop_applied"
      # 唯一最后写者：pop_on/off.sh 内部仍会调 master_sat.sh；这里立刻让 master_x10
      # 按 master/xpan 状态补回 stock / 最小 XPAN / 旧路径，避免旧脚本成为最后写者。
      [ -x "$MODDIR/bin/master_x10.sh" ] && sh "$MODDIR/bin/master_x10.sh" apply >/dev/null 2>&1
      HP_RECHECK=1
      PALETTE_DIRTY=1
    fi
    HP=$(hp_want)
    HPA=$(cat "$MODDIR/config/hp_applied" 2>/dev/null)
    if [ "$HP" != "$HPA" ] && [ "failed-$HP" != "$HPA" ]; then
      if [ -f "$MODDIR/config/pop" ]; then
        sh "$MODDIR/bin/pop.sh" >/dev/null 2>&1
      else
        sh "$MODDIR/bin/hp.sh" >/dev/null 2>&1
      fi
      # 唯一最后写者：HP 或 POP 重挂 unit/feature 之后，都由 master_x10 按状态补。
      # pop.sh 末尾也会调 master_sat.sh，所以 POP 开时同样要在这里再收口一次。
      [ -x "$MODDIR/bin/master_x10.sh" ] && sh "$MODDIR/bin/master_x10.sh" apply >/dev/null 2>&1
      HP_RECHECK=1
      am force-stop com.oplus.camera >/dev/null 2>&1
      PALETTE_DIRTY=1
    fi
    # XPAN 开关（第 128 轮）：设置页只写/删 config/xpan；切 unit 配置、停相机、删模式库
    # 都由 bin/xpan.sh 做（开=重建成 24 项含 xpan，关=23 项）。放在 POP/HP 之后，
    # 这样它们重挂 unit 时 master_x10 已经能选对版本。
    XPAN=$( [ -f "$MODDIR/config/xpan" ] && echo on || echo off )
    XPANA=$(cat "$MODDIR/config/xpan_applied" 2>/dev/null)
    # 同一请求失败后等开关变化，避免每 50 ms 再停一次相机。
    [ "$XPAN" = "$XPAN_FAILED" ] || XPAN_FAILED=
    if [ "$XPAN" != "$XPANA" ] && [ -z "$XPAN_FAILED" ]; then
      sh "$MODDIR/bin/xpan.sh" "$XPAN" --requested >/dev/null 2>&1 || XPAN_FAILED=$XPAN
      HP_RECHECK=1
      PALETTE_DIRTY=1
    fi
    [ "$HP_RECHECK" != 1 ] || hp_record "$HP"
    # A failed request is retried after the flag changes, on boot, or when another
    # mode refreshes the shared mounts. Do not repeatedly stop the camera.
    PAL=$(palette_want)
    PALA=$(awk 'NR==1 { print $1 }' "$MODDIR/config/palette_applied" 2>/dev/null) || PALA=
    [ "$PALETTE_FAILED" = "$PAL" ] || PALETTE_FAILED=
    if [ "$PAL" = off ] || [ -d "$PALETTE_APP" ]; then
      if [ "$PALA" != "$PAL" ] && [ "$PALA" != "failed-$PAL" ] && [ -z "$PALETTE_FAILED" ]; then
        # Stop the camera before changing library mounts so it can load the new set.
        if am force-stop com.oplus.camera >/dev/null 2>&1 && palette_apply; then
          PALETTE_FAILED=
        else
          PALETTE_FAILED=$PAL
        fi
        master_x10_apply
        PALETTE_DIRTY=0
      elif [ "$PALETTE_DIRTY" = 1 ]; then
        if palette_apply; then PALETTE_FAILED=; else PALETTE_FAILED=$PAL; fi
        master_x10_apply
        PALETTE_DIRTY=0
      fi
    fi
    # Gallery SDK staging follows the palette chain and the gallery's CE data dir (absent before
    # the first unlock). Only publish when needed, and discard an incomplete or obsolete stage.
    GAL_WANT=$(gallery_want "$PAL")
    [ "$GAL_FAILED" = "$GAL_WANT" ] || GAL_FAILED=
    if [ -z "$GAL_FAILED" ]; then
      if [ "$GAL_WANT" = on ]; then
        if [ ! -f "$GALLERY_READY" ] || [ ! -s "$GALLERY_SDK" ]; then
          stage_gallery on || { GAL_FAILED=on; rm -rf "$GALLERY_IPU"; }
        fi
      elif [ -d "$GALLERY_IPU" ]; then
        stage_gallery off || GAL_FAILED=off
      fi
    fi
    unlock_module
    sleep 0.05
  done
) >/dev/null 2>&1 &
