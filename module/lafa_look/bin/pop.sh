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
# Runs from service.sh, i.e. already in the global mount namespace. A manual run needs `su -M`.
set -u
MODDIR=$(cd "${0%/*}/.." && pwd)
POP=/data/adb/pop
UNIT=$POP/camera_unit_config
FEATURE=$POP/camera_unit_feature_config.protobuf
RETRO=$POP/setting_Retro/SimTool_Master.ini
BASIC=$POP/basictone
FLUT=$POP/filters_lut

# 自举（第 84 轮，2026-11-16）：新手机上空没有 /data/adb/pop，这里从模块自带的
# payload/pop_seed 把它建出来，测试员不用再手工放种子。全部是「从原厂抄 + 补我们的
# 那几样」，所以和原厂内容一致；只在缺文件时补，已存在的不覆盖。
SEED=$MODDIR/payload/pop_seed
mkdir -p "$POP" 2>/dev/null
[ -f "$UNIT" ]    || cp -f "$SEED/camera_unit_config" "$UNIT" 2>/dev/null
[ -f "$FEATURE" ] || cp -f "$SEED/camera_unit_feature_config.protobuf" "$FEATURE" 2>/dev/null
[ -f "$RETRO" ]   || { mkdir -p "$POP/setting_Retro"; cp -f "$SEED/setting_Retro/SimTool_Master.ini" "$RETRO" 2>/dev/null; }

# filters_lut：原厂 165 个 + 我们补的 4 个占位 cube（原厂没有这 4 个，缺了 POP 滤镜不显示）。
# 必须先从 /odm 抄原厂的（此时还没 bind），再补 4 个。
if [ ! -d "$FLUT" ]; then
  mkdir -p "$FLUT" 2>/dev/null
  cp -a /odm/etc/camera/filters_lut/. "$FLUT"/ 2>/dev/null
  cp -f "$SEED"/filters_lut_extra/*.cube "$FLUT"/ 2>/dev/null
fi

[ -f "$UNIT" ] && [ -f "$FEATURE" ] || { echo "pop: configs missing"; exit 1; }
[ -d "$FLUT" ] || { echo "pop: filters_lut missing"; exit 1; }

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
chcon -R u:object_r:vendor_configs_file:s0 "$BASIC" "$FLUT" "$UNIT" "$FEATURE" 2>/dev/null

mount --bind "$UNIT"    /odm/etc/camera/config/camera_unit_config || { echo "pop: unit bind failed"; exit 1; }
mount --bind "$FEATURE" /odm/etc/camera/config/camera_unit_feature_config.protobuf || echo "pop: feature bind failed"
mount --bind "$BASIC"   /odm/etc/camera/basictone || echo "pop: basictone bind failed"
mount --bind "$FLUT"    /odm/etc/camera/filters_lut || echo "pop: filters_lut bind failed"

# ---- POP filter LUTs -------------------------------------------------------------------------
# The film filters resolve to MS-LUT files the camera's meicam (1.5.0-GR.2) can only read as v1.
# The ones shipped for the newer filters are v3/v4, and a LUT it cannot load makes the filter
# render a black frame (black viewfinder and an all-zero still). Rewrite version=1 and the v3/v4
# header word for the plain 17^3 files (14855 B).
SEEN=/odm/etc/camera/meishe_lut

# Round 54 (2026-11-06): every POP filter reads ONE table on all three paths (viewfinder, still,
# live), like Muse. The still thread opens the filter's LUT path as a single file, so the whole
# recipe is baked into that file with tools/pop_lut_chain.py (polaroid_sdr.mslut and
# ccd_promist_neutral.bin are the vendor's own pre-composed files; portra/positive a_1 now carry
# the composed a_1->d_1 chain); APK-side PopLutUnify sends the preview to the same file. The old
# *_preview.bin copies are dead and are removed below. Keep a one-time backup of whatever was
# there before so it can be rolled back.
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
# not shipped above (the payload is authoritative, this is only a fallback).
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
if [ -d "$SEEN" ]; then
  for f in "$SEEN"/*.bin; do
    [ -f "$f" ] || continue
    [ "$(stat -c %s "$f" 2>/dev/null)" = "14855" ] || continue
    v=$(od -An -tu4 -j8 -N4 "$f" 2>/dev/null | tr -d ' ')
    [ "$v" = "1" ] && continue
    printf '\001\000\000\000' | dd of="$f" bs=1 seek=8 conv=notrunc 2>/dev/null
    printf '\000\000\000\000' | dd of="$f" bs=1 seek=24 conv=notrunc 2>/dev/null
  done
  chcon -R u:object_r:vendor_configs_file:s0 "$SEEN" 2>/dev/null
fi

# ---- POP Polaroid frame watermark ------------------------------------------------------------
# The camera's watermark engine builds the "retro pld" style from
# /odm/etc/camera/pld_watermark/pld/pld.json, which this ROM does not ship (and /odm is a read-only
# erofs, so it cannot be created there). PopResources points RETRO_LIMIT_RES_PATH at the camera's
# own files dir instead; stage the payload there so the engine finds it.
APP=/data/user/0/com.oplus.camera
APP_UID=$(stat -c %u "$APP" 2>/dev/null)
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
  restorecon -R "$APP/files/pop_port" "$APP/files/odm" 2>/dev/null
  echo "pop: pld watermark staged -> $(ls "$DEST/pld" 2>/dev/null | wc -l) files (pop_port), $(ls "$ODM_DEST/pld" 2>/dev/null | wc -l) files (files/odm)"
fi

# ---- POP 流光「灼影」light leak --------------------------------------------------------------
# The app composites the stock leak texture on top of the filtered frame (meicam 1.5 has no
# LightFlow effect). The APK also carries a copy, so a missing staging only changes which copy is
# read; the staged one lets the look be replaced without reinstalling.
if [ -d "$MODDIR/payload/glow" ] && [ -d "$APP/files" ]; then
  GLOW="$APP/files/jiege/glow"
  mkdir -p "$GLOW" 2>/dev/null
  cp -f "$MODDIR/payload/glow/overlay.png" "$GLOW/overlay.png" 2>/dev/null
  [ -n "$APP_UID" ] && chown "$APP_UID:$APP_UID" "$GLOW" "$GLOW/overlay.png" 2>/dev/null
  chmod 0755 "$GLOW" 2>/dev/null
  chmod 0644 "$GLOW/overlay.png" 2>/dev/null
  restorecon -R "$GLOW" 2>/dev/null
  chcon -R u:object_r:vendor_configs_file:s0 "$MODDIR/payload/glow" 2>/dev/null
  echo "pop: glow overlay staged ($(stat -c %s "$GLOW/overlay.png" 2>/dev/null) bytes)"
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
  restorecon -R "$APP/files/pop_port" 2>/dev/null
  echo "pop: ui assets staged -> $(find "$UI_DEST" -type f 2>/dev/null | wc -l) files"
fi

echo "pop: mounted $(mount | grep -cE 'camera_unit_config|basictone|filters_lut') layers, luts $(ls "$SEEN"/*.bin 2>/dev/null | wc -l)"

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

