#!/system/bin/sh
# OmniCam Hydrogen - keep POP (retroCamera) in place across reboots.
#
# POP needs four things mounted at once (docs/HANDOFF.md 8.9):
#   /odm/etc/camera/config/camera_unit_config                    retro_camera_mode entry
#   /odm/etc/camera/config/camera_unit_feature_config.protobuf    the retro_camera feature record
#   /odm/etc/camera/basictone                                     stock tree + setting_Retro/
#   /odm/etc/camera/filters_lut                                   4 placeholder *_3dlut_light.cube
#
# Without them the camera still lists POP (the row lives in its private mode_data.db) but cannot
# build the preview use case: the viewfinder freezes and the mode switch stops working. That is
# exactly what happened on 2026-10-28 after a reboot that dropped the manual mounts.
#
# Sources live in /data/adb/pop (persistent):
#   camera_unit_config, camera_unit_feature_config.protobuf, setting_Retro/SimTool_Master.ini,
#   basictone/ (rebuilt from the stock tree when missing), filters_lut/
#
# M1.2-C: every write happens in a module/camera private dir. /odm stays read-only (it is an erofs
# image); the camera-visible /odm/etc/camera/meishe_lut that mslut.sh binds is only ever read, so
# a LUT rewrite is done on the bind source and then proven through the mounted path (rewrote=N).
# SELinux labels are applied per file inside the allowed staging roots; never chcon -R/restorecon -R.
#
# Runs from service.sh, i.e. already in the global mount namespace. A manual run needs `su -M`.
set -u
MODDIR=$(cd "${0%/*}/.." && pwd)
POP=/data/adb/pop
UNIT=$POP/camera_unit_config
FEATURE=$POP/camera_unit_feature_config.protobuf
RETRO=$POP/setting_Retro/SimTool_Master.ini
BASIC=$POP/basictone
FLUT=$POP/filters_lut
APP=/data/user/0/com.oplus.camera
MLIB=$MODDIR/payload/algo/libmsnativefilter.so.bin
MLIB_TARGET=/odm/lib64/libmsnativefilter.so
MOUNTINFO=${OMNICAM_MOUNTINFO:-/proc/self/mountinfo}
# The camera reads /odm/etc/camera/meishe_lut; mslut.sh binds it to this module-private directory.
# POP stages LUTs on the bind *source* (SEEN) and never through the mount point (M1.2-C).
MS_TARGET=/odm/etc/camera/meishe_lut
SEEN=$MODDIR/meishe_lut

# ---- SELinux labels (M1.2-C) -----------------------------------------------------------------
# Labels are applied file by file inside an explicit allow-list of staging roots. Recursive
# relabeling (chcon -R / restorecon -R) is forbidden: on 2026-12-07 a recursive pass touched paths
# outside the target and the device had to be reflashed (AGENTS.md §九).
label_staging() {
  case "$1" in
    "$BASIC"|"$FLUT"|"$SEEN"|"$MODDIR/meishe_lut") ;;
    *) echo "pop: refusing to label '$1' (not a module staging root)" >&2; return 1 ;;
  esac
  [ -d "$1" ] || return 0
  find "$1" -type d -exec chcon u:object_r:vendor_configs_file:s0 {} + 2>/dev/null
  find "$1" -type f -exec chcon u:object_r:vendor_configs_file:s0 {} + 2>/dev/null
}

restore_camera_tree() {
  case "$1" in
    "$APP/files/pop_port"|"$APP/files/odm"|"$APP/files/jiege") ;;
    *) echo "pop: refusing restorecon on '$1' (not a camera-private staging root)" >&2; return 1 ;;
  esac
  [ -d "$1" ] || return 0
  find "$1" -type d -exec restorecon {} + 2>/dev/null
  find "$1" -type f -exec restorecon {} + 2>/dev/null
}

# 自举（第 84 轮，2026-11-16）：新手机上空没有 /data/adb/pop，这里从模块自带的
# payload/pop_seed 把它建出来，测试员不用再手工放种子。全部是「从原厂抄 + 补我们的
# 那几样」，所以和原厂内容一致；只在缺文件时补，已存在的不覆盖。
SEED=$MODDIR/payload/pop_seed
mkdir -p "$POP" 2>/dev/null
[ -f "$UNIT" ]    || cp -f "$SEED/camera_unit_config" "$UNIT" 2>/dev/null
[ -f "$FEATURE" ] || cp -f "$SEED/camera_unit_feature_config.protobuf" "$FEATURE" 2>/dev/null
[ -f "$RETRO" ]   || { mkdir -p "$POP/setting_Retro"; cp -f "$SEED/setting_Retro/SimTool_Master.ini" "$RETRO" 2>/dev/null; }

# filters_lut：原厂 165 个 + 我们补的 4 个占位 cube（原厂没有这 4 个，缺了 POP 滤镜不显示）。
# 必须先从 /odm 抄原厂的（此时还没 bind），再补 4 个。源只读、目标在 /data/adb/pop。
if [ ! -d "$FLUT" ]; then
  mkdir -p "$FLUT" 2>/dev/null
  cp -a /odm/etc/camera/filters_lut/. "$FLUT"/ 2>/dev/null
  cp -f "$SEED"/filters_lut_extra/*.cube "$FLUT"/ 2>/dev/null
fi

[ -f "$UNIT" ] && [ -f "$FEATURE" ] || { echo "pop: configs missing"; exit 1; }
[ -d "$FLUT" ] || { echo "pop: filters_lut missing"; exit 1; }

# ---- meishe_lut bind (M1.2-C) -----------------------------------------------------------------
# POP must not stage LUTs in the camera-visible path when that path is a plain /odm dir: the write
# silently does nothing on the read-only erofs image. Require the mountinfo source of the target to
# be our staging dir; try one prepare (a module installed without a reboot has no bind yet), then
# fail closed so pop_on.sh writes failed-on instead of leaving a v3/v4 LUT that renders black.
ms_source() {
  awk -v t="$MS_TARGET" '$5 == t { r = $4 } END { if (r != "") print r }' "$MOUNTINFO" 2>/dev/null
}
ms_bind_ok() {
  src=$(ms_source)
  [ -n "$src" ] || return 1
  [ "$src" = "$SEEN" ] && return 0
  # KernelSU reports /data mounts with an /adb prefix in mountinfo (lifecycle.sh owned_mounts does
  # the same mapping), so compare the module-relative tail as well as the literal source.
  case "$src" in
    /adb/*)
      tail=${src#/adb/}
      [ -n "$tail" ] || return 1
      case "$SEEN" in
        */"$tail") return 0 ;;
      esac
      ;;
  esac
  return 1
}
if [ ! -d "$SEEN" ] || ! ms_bind_ok; then
  [ -x "$MODDIR/bin/mslut.sh" ] && sh "$MODDIR/bin/mslut.sh" >/dev/null 2>&1
fi
if ! ms_bind_ok; then
  echo "pop: meishe_lut bind source is '$(ms_source)', expected $SEEN"
  exit 1
fi

# Binds stack, so drop a previous run FIRST: rebuilding basictone while the old bind is still up
# would copy the bind into itself and wipe the stock tables.
drop() {
  i=0
  while [ $i -lt 4 ]; do
    umount "$1" 2>/dev/null || break
    i=$((i+1))
  done
}

drop /odm/etc/camera/config/camera_unit_config
drop /odm/etc/camera/config/camera_unit_feature_config.protobuf
rm -f "$MODDIR/config/hp_mounted"
drop /odm/etc/camera/basictone
drop /odm/etc/camera/filters_lut
drop "$MLIB_TARGET"

# basictone: copy the stock tree once and add setting_Retro/ (the stock has no _Retro).
if [ ! -f "$BASIC/.built" ]; then
  rm -rf "$BASIC"
  mkdir -p "$BASIC" || exit 1
  cp -a /odm/etc/camera/basictone/. "$BASIC"/ 2>/dev/null
  mkdir -p "$BASIC/setting_Retro"
  cp -a /odm/etc/camera/basictone/setting/. "$BASIC/setting_Retro"/ 2>/dev/null
  touch "$BASIC/.built"
fi
# The stock setting/ tree brings its own SimTool_Master.ini (LMT/ODT/Merge on, Vig 2.0), which
# applied a second tone map on top of the already display-encoded preview -> grossly overexposed.
# Always overwrite it with the POP master (LMT=0/ODT=0/Merge=0/Vig=1.0).
cp -f "$RETRO" "$BASIC/setting_Retro/SimTool_Master.ini" 2>/dev/null
# Still capture's BasicTonePhoto (7.006.424) reads SimTool_Photo_Master.ini, not SimTool_Master.ini.
# Keep it on the same 32-cubed POP tables and switches so the four master-mode sliders are
# consumed by capture with the same SC/CWCM tables as preview (16-cubed stock tables are ~flat).
if cp -f "$SEED/setting_Retro/SimTool_Photo_Master.ini" "$BASIC/setting_Retro/SimTool_Photo_Master.ini" 2>/dev/null; then
  chmod 0644 "$BASIC/setting_Retro/SimTool_Photo_Master.ini" 2>/dev/null
else
  echo "pop: still master ini staging failed" >&2
fi
label_staging "$BASIC"
label_staging "$FLUT"
chcon u:object_r:vendor_configs_file:s0 "$UNIT" "$FEATURE" 2>/dev/null

# 四层必须全部挂上（M1 / S11）：缺任何一层都会留下「入口在、配置缺」的半挂载洞，
# 所以这里一律 fail-fast，由 pop_on.sh 走失败恢复（停相机 → 精确重建模式库 → 撤层）。
mount --bind "$UNIT"    /odm/etc/camera/config/camera_unit_config || { echo "pop: unit bind failed"; exit 1; }
mount --bind "$FEATURE" /odm/etc/camera/config/camera_unit_feature_config.protobuf || { echo "pop: feature bind failed"; exit 1; }
mount --bind "$BASIC"   /odm/etc/camera/basictone || { echo "pop: basictone bind failed"; exit 1; }
mount --bind "$FLUT"    /odm/etc/camera/filters_lut || { echo "pop: filters_lut bind failed"; exit 1; }

# ---- POP 厂商滤镜库（Opus 补丁版）----------------------------------------------------------
# Opus 的 libmsnativefilter.so 补丁版（旧 lafa/Muse 17.0.1.200 库 + 软焦/流光/鱼眼补丁）提供
# Soft Focus Enable/Thresh、LightFlow 和 Fish Eye；lafa 原库没有这些实现。只在 POP 开启时挂，
# 没有 payload 的旧模块/测试夹具保持原四层行为。源文件按原厂 /odm/lib64 标签单文件设置。
if [ -f "$MLIB" ]; then
  chown root:root "$MLIB" 2>/dev/null
  chmod 0644 "$MLIB" 2>/dev/null
  chcon u:object_r:same_process_hal_file:s0 "$MLIB" 2>/dev/null
  mount --bind "$MLIB" "$MLIB_TARGET" || { echo "pop: library bind failed"; exit 1; }
fi

# ---- POP filter LUTs -------------------------------------------------------------------------
# The film filters resolve to MS-LUT files the camera's meicam (1.5.0-GR.2) can only read as v1.
# The ones shipped for the newer filters are v3/v4, and a LUT it cannot load makes the filter
# render a black frame (black viewfinder and an all-zero still). Rewrite version=1 and the v3/v4
# header word for the plain 17^3 files (14855 B).

# Round 54 (2026-11-06): every POP filter reads ONE table on all three paths (viewfinder, still,
# live), like Muse. The still thread opens the filter's LUT path as a single file, so the whole
# recipe is baked into that file with tools/pop_lut_chain.py (polaroid_sdr.mslut and
# ccd_promist_neutral.bin are the vendor's own pre-composed files; portra/positive a_1 now carry
# the composed a_1->d_1 chain); APK-side PopLutUnify sends the preview to the same file. The old
# *_preview.bin copies are dead and are removed below. Keep a one-time backup of whatever was
# there before so it can be rolled back (inside the staging dir only).
PAYLOAD_LUT=$MODDIR/payload/pop_lut
if [ -d "$PAYLOAD_LUT" ] && [ -d "$SEEN" ]; then
  for f in "$PAYLOAD_LUT"/*; do
    [ -f "$f" ] || continue
    b=${f##*/}
    if [ -f "$SEEN/$b" ] && ! cmp -s "$f" "$SEEN/$b" 2>/dev/null; then
      [ -f "$SEEN/$b.stock" ] || cp -f "$SEEN/$b" "$SEEN/$b.stock" 2>/dev/null
    fi
    cp -f "$f" "$SEEN/$b" 2>/dev/null
  done
fi

# Older installs staged the Muse LUTs by hand under /data/adb/pop/meishe_lut; still copy anything
# not shipped above (the payload is authoritative, this is only a fallback). All /data/adb/pop.
POPLUT=/data/adb/pop/meishe_lut
if [ -d "$POPLUT" ] && [ -d "$SEEN" ]; then
  for f in "$POPLUT"/*.bin "$POPLUT"/polaroid_sdr.mslut; do
    [ -f "$f" ] || continue
    b=${f##*/}
    [ -f "$SEEN/$b" ] || cp -f "$f" "$SEEN/$b" 2>/dev/null
  done
fi

# Round 54: the viewfinder no longer reads the *_preview.bin copies (they existed only for the old
# preview/still split, docs/HANDOFF.md 8.9 第二十三/五十四轮). Drop stale copies so a reboot
# converges on the single-table set; nothing reads them, so a failed rm is harmless.
rm -f "$SEEN"/*_preview.bin 2>/dev/null
rm -f "$POPLUT"/*_preview.bin 2>/dev/null

# Rewrite the header on the staging files, then prove it through the camera-visible path.
# rewrote=N is printed even when N is 0 (a stock merge can already be all v1); the readback is only
# required for the files this run actually changed, so a no-op run never fakes a success.
rewrote=0
lut_fail=0
rewritten=
if [ -d "$SEEN" ]; then
  for f in "$SEEN"/*.bin; do
    [ -f "$f" ] || continue
    [ "$(stat -c %s "$f" 2>/dev/null)" = "14855" ] || continue
    v=$(od -An -tu4 -j8 -N4 "$f" 2>/dev/null | tr -d ' ')
    flag=$(od -An -tu4 -j24 -N4 "$f" 2>/dev/null | tr -d ' ')
    # Only version==1 AND flag==0 counts as compliant: a half-finished rewrite (v1, flag≠0) must be
    # healed on the next run instead of being skipped forever as "already v1".
    [ "$v" = "1" ] && [ "$flag" = "0" ] && continue
    # Every file reaching here is a must-rewrite candidate, so a failed dd is a failure: counting it
    # as "nothing to do" would print rewrote=0 and let a black-filter LUT through with exit 0.
    if ! printf '\001\000\000\000' | dd of="$f" bs=1 seek=8 conv=notrunc 2>/dev/null ||
       ! printf '\000\000\000\000' | dd of="$f" bs=1 seek=24 conv=notrunc 2>/dev/null; then
      lut_fail=$((lut_fail + 1))
      continue
    fi
    rewrote=$((rewrote + 1))
    rewritten="$rewritten ${f##*/}"
  done
  label_staging "$SEEN"
fi
for b in $rewritten; do
  rf=$MS_TARGET/$b
  if [ ! -f "$rf" ]; then
    echo "pop: readback missing $MS_TARGET/$b"
    exit 1
  fi
  rv=$(od -An -tu4 -j8 -N4 "$rf" 2>/dev/null | tr -d ' ')
  rflag=$(od -An -tu4 -j24 -N4 "$rf" 2>/dev/null | tr -d ' ')
  if [ "$rv" != "1" ] || [ "$rflag" != "0" ]; then
    echo "pop: readback mismatch $b version=$rv flag=$rflag"
    exit 1
  fi
done
echo "pop: meishe luts rewrote=$rewrote${rewritten:+ rewritten:${rewritten}}"
[ "$lut_fail" = 0 ] || { echo "pop: lut rewrite failed for $lut_fail candidate(s)"; exit 1; }

# ---- POP Polaroid frame watermark ------------------------------------------------------------
# The camera's watermark engine builds the "retro pld" style from
# /odm/etc/camera/pld_watermark/pld/pld.json, which this ROM does not ship (and /odm is a read-only
# erofs, so it cannot be created there). PopResources points RETRO_LIMIT_RES_PATH at the camera's
# own files dir instead; stage the payload there so the engine finds it.
APP_UID=$(stat -c %u "$APP" 2>/dev/null)

# 1349: early APK builds staged a copy of SimTool_Photo_Master.ini under files/pop_port; the APK
# no longer reads that directory. Remove the stale second source so the module's $BASIC copy is
# the only SimTool_Photo_Master.ini POP uses.
rm -f "$APP/files/pop_port/setting_Retro/SimTool_Photo_Master.ini" 2>/dev/null
rmdir "$APP/files/pop_port/setting_Retro" 2>/dev/null

# ---- POP BasicTone CWCM 表（M4.3）-------------------------------------------------------------
# 本机原厂 CWCM32Lut0..8 是三通道曲线完全相同的可分离灰度 tone curve，色温/色调键只会改亮度；
# Find X9 Ultra (PMA110) 对应表才是真彩色 3D LUT。模块 payload 持有 32³/16³ 两套表，开机按需
# stage 到相机私有目录；APK 的 libc 路径重定向只在 live_mode=retroCamera 时把 /odm 的
# CWCM{16,32}Lut0..8 读指向这里，其它模式仍读原厂表（不在 /odm 或 mount 上做全局替换）。
CWCM_DEST="$APP/files/jiege/cwcm_color"
if [ -d "$MODDIR/payload/pop_cwcm" ] && [ -d "$APP/files" ]; then
  mkdir -p "$CWCM_DEST" 2>/dev/null
  cwcm_staged=0
  for f in "$MODDIR/payload/pop_cwcm"/CWCM16Lut* "$MODDIR/payload/pop_cwcm"/CWCM32Lut*; do
    [ -f "$f" ] || continue
    b=${f##*/}
    if cp -f "$f" "$CWCM_DEST/$b" 2>/dev/null; then
      [ -n "$APP_UID" ] && chown "$APP_UID:$APP_UID" "$CWCM_DEST/$b" 2>/dev/null
      chmod 0644 "$CWCM_DEST/$b" 2>/dev/null
      restorecon "$CWCM_DEST/$b" 2>/dev/null
      cwcm_staged=$((cwcm_staged + 1))
    fi
  done
  [ -n "$APP_UID" ] && chown "$APP_UID:$APP_UID" "$CWCM_DEST" 2>/dev/null
  chmod 0755 "$CWCM_DEST" 2>/dev/null
  restorecon "$CWCM_DEST" 2>/dev/null
  echo "pop: cwcm tables staged -> $cwcm_staged files"
fi

# ---- POP BasicTone SC32 表（Reno 17 Pro / PND110）---------------------------------------------
# lafa 原厂 SC32Lut 的光感/自然饱和度轴很弱（成片几乎无变化）。Reno 17 Pro PND110 17.0.2.302
# 的 9 张表与 lafa 同格式（32³ float32，SC4 逐字节相同），但对比轴中灰变化约 ×1.35、饱和轴
# 约 ×1.44，实测成片光感/自然饱和度与预览都正常。模块持有原表，开机 stage 到相机私有目录；
# APK 的 libc 重定向只在 live_mode=retroCamera 时把 SC32Lut* 读指向这里，其它模式仍读原厂
# / sc_lut 表，不动 /odm、不改挂载。
SC32_DEST="$APP/files/jiege/pop_sc32_reno"
SC32_NEW="$SC32_DEST.new"
SC32_OLD="$SC32_DEST.old"
if [ -d "$MODDIR/payload/pop_sc32_reno" ] && [ -d "$APP/files" ]; then
  # Stage into a fresh directory, then swap. A crash or an incomplete payload must never leave a
  # mixed Reno/safe table set: the APK chooses the directory once per file, and the preview gate
  # treats SC32Lut0 as the completion sentinel.
  rm -rf "$SC32_NEW" 2>/dev/null
  # Recover a previous crash that left only the backup after the old dir was moved away.
  if [ ! -d "$SC32_DEST" ] && [ -d "$SC32_OLD" ]; then
    mv "$SC32_OLD" "$SC32_DEST" 2>/dev/null
  fi
  rm -rf "$SC32_OLD" 2>/dev/null
  if mkdir -p "$SC32_NEW" 2>/dev/null; then
    sc32_staged=0
    for i in 0 1 2 3 4 5 6 7 8; do
      f="$MODDIR/payload/pop_sc32_reno/SC32Lut$i"
      b="SC32Lut$i"
      [ -f "$f" ] || continue
      if cp -f "$f" "$SC32_NEW/$b" 2>/dev/null && [ "$(stat -c %s "$SC32_NEW/$b" 2>/dev/null)" = 393216 ]; then
        [ -n "$APP_UID" ] && chown "$APP_UID:$APP_UID" "$SC32_NEW/$b" 2>/dev/null
        chmod 0644 "$SC32_NEW/$b" 2>/dev/null
        restorecon "$SC32_NEW/$b" 2>/dev/null
        sc32_staged=$((sc32_staged + 1))
      fi
    done
    [ -n "$APP_UID" ] && chown "$APP_UID:$APP_UID" "$SC32_NEW" 2>/dev/null
    chmod 0755 "$SC32_NEW" 2>/dev/null
    restorecon "$SC32_NEW" 2>/dev/null
    if [ "$sc32_staged" -eq 9 ]; then
      sc32_old_ok=0
      if [ -d "$SC32_DEST" ]; then
        if mv "$SC32_DEST" "$SC32_OLD" 2>/dev/null; then
          sc32_old_ok=1
        else
          echo "pop: cannot move old reno sc32 dir; keeping it" >&2
        fi
      fi
      if [ ! -e "$SC32_DEST" ] && mv "$SC32_NEW" "$SC32_DEST" 2>/dev/null; then
        rm -rf "$SC32_OLD" 2>/dev/null
        restorecon "$SC32_DEST" 2>/dev/null
        echo "pop: reno sc32 tables staged -> $sc32_staged files"
      else
        [ "$sc32_old_ok" = 1 ] && mv "$SC32_OLD" "$SC32_DEST" 2>/dev/null
        rm -rf "$SC32_NEW" 2>/dev/null
        echo "pop: reno sc32 tables swap failed; kept previous" >&2
      fi
    else
      rm -rf "$SC32_NEW" 2>/dev/null
      echo "pop: reno sc32 tables incomplete -> $sc32_staged/9; kept previous" >&2
    fi
  else
    echo "pop: cannot create reno sc32 staging dir" >&2
  fi
fi

# OFF by default (touch config/pop_frame to try it): staging the assets makes the camera take the
# framed-watermark path for every POP capture, and in testing that also killed the livephoto clip
# (both filters, 0 frames). Turn it on only when the frame path itself is being worked on.
if [ -f "$MODDIR/config/pop_frame" ] && [ -d "$MODDIR/payload/pld_watermark" ] && [ -d "$APP/files" ]; then
  DEST="$APP/files/pop_port/pld_watermark"
  # Muse stages the same payload a second time under files/odm: the camera's
  # MasterWatermarkJsonReader builds getFilesDir() + "/odm/etc/camera/pld_watermark/..." and that
  # mirror is the path it actually reads. Staging only files/pop_port leaves the retro style table
  # empty and the engine falls back to realme_brand_imprint (the 11-02 failure).
  ODM_DEST="$APP/files/odm/etc/camera/pld_watermark"
  mkdir -p "$DEST" "$ODM_DEST" 2>/dev/null
  cp -a "$MODDIR/payload/pld_watermark/." "$DEST"/ 2>/dev/null
  cp -a "$MODDIR/payload/pld_watermark/." "$ODM_DEST"/ 2>/dev/null
  [ -n "$APP_UID" ] && chown -R "$APP_UID:$APP_UID" "$APP/files/pop_port" "$APP/files/odm" 2>/dev/null
  find "$APP/files/pop_port" "$APP/files/odm" -type d -exec chmod 0755 {} \; 2>/dev/null
  find "$APP/files/pop_port" "$APP/files/odm" -type f -exec chmod 0644 {} \; 2>/dev/null
  restore_camera_tree "$APP/files/pop_port"
  restore_camera_tree "$APP/files/odm"
  echo "pop: pld watermark staged -> $(ls "$DEST/pld" 2>/dev/null | wc -l) files (pop_port), $(ls "$ODM_DEST/pld" 2>/dev/null | wc -l) files (files/odm)"
fi

# ---- POP UI assets (guide images / capsule animations / mode title / background) --------------
# Muse ships these in payload/apk_resources; the camera looks them up through ApkResources.uri
# (root = APS_CFG_PATH + "apk_resources/img/"). PopResources redirects guide images and retro
# animations to this staged copy. Keep it independent of config/pop_frame: the frame stays off,
# the UI assets are wanted.
if [ -d "$MODDIR/payload/apk_resources" ] && [ -d "$APP/files" ]; then
  UI_DEST="$APP/files/pop_port/apk_resources"
  mkdir -p "$UI_DEST" 2>/dev/null
  cp -a "$MODDIR/payload/apk_resources/." "$UI_DEST"/ 2>/dev/null
  [ -n "$APP_UID" ] && chown -R "$APP_UID:$APP_UID" "$APP/files/pop_port" 2>/dev/null
  find "$UI_DEST" -type d -exec chmod 0755 {} \; 2>/dev/null
  find "$UI_DEST" -type f -exec chmod 0644 {} \; 2>/dev/null
  restore_camera_tree "$APP/files/pop_port"
  echo "pop: ui assets staged -> $(find "$UI_DEST" -type f 2>/dev/null | wc -l) files"
fi

layers=$(awk -v a=/odm/etc/camera/config/camera_unit_config \
             -v b=/odm/etc/camera/config/camera_unit_feature_config.protobuf \
             -v c=/odm/etc/camera/basictone -v d=/odm/etc/camera/filters_lut \
  '{ if ($5 == a || $5 == b || $5 == c || $5 == d) n++ } END { print n + 0 }' "$MOUNTINFO" 2>/dev/null)
echo "pop: mounted ${layers:-0} layers, luts $(ls "$SEEN"/*.bin 2>/dev/null | wc -l)"

# 哈苏超清（config/hp）：POP 的 drop() 会把叠在 feature 上的层一起清掉，这里按开关补回去。
[ -x "$MODDIR/bin/hp.sh" ] && sh "$MODDIR/bin/hp.sh" >/dev/null 2>&1

# 大师模式：POP 的 basictone 是整目录 bind，会盖住 master_lmt.sh 挂的 6 张 64³ 文件。
# 只要相机侧还有 master_mode 标记，就在 POP 挂完之后把大师显示表重新补上，否则大师取景器
# 会退回原厂表（发白 / 偏色）。2026-11-12 Zeku 反馈后补。
MASTER_MARK=/data/user/0/com.oplus.camera/files/jiege/master_mode
[ -f "$MASTER_MARK" ] && [ -x "$MODDIR/bin/master_lmt.sh" ] \
  && sh "$MODDIR/bin/master_lmt.sh" on >/dev/null 2>&1

# ---- SAT 大师（默认常驻）--------------------------------------------------------------------
# pop.sh / hp.sh 会把 camera_unit_config 和 feature 整文件重挂，SAT 的两份必须最后叠，否则会被
# 盖回 POP/HP 版（大师又会退回单摄、实况也没了）。放在本脚本最后一行，任何重跑 pop.sh 的路径
# （开机、daemon、手动 su -M）都会自动补回。
[ -x "$MODDIR/bin/master_sat.sh" ] && sh "$MODDIR/bin/master_sat.sh" on >/dev/null 2>&1

# ---- BasicTone SC 表（大师效果栏的「饱和度」载体，第 60 轮）----------------------------------
# 和 master_lmt 一样：POP 的 basictone 是整目录 bind，会把 9 张 SC32Lut* 一起盖掉，
# 所以 POP 挂完要补回来，否则饱和度滑杆又退回「±5% = 看不见」。
[ ! -f "$MODDIR/config/sc_lut_off" ] && [ -x "$MODDIR/bin/sc_lut.sh" ] \
  && sh "$MODDIR/bin/sc_lut.sh" on >/dev/null 2>&1

# The recovery chain above is a set of optional `&&` helpers, so the script's own exit status must
# not inherit "helper not installed"; pop_on.sh decides success from this code alone.
exit 0
