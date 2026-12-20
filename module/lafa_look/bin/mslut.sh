#!/system/bin/sh
# Keep a writable camera LUT directory for the POP payload and restore the eight retired filter names.
# The stock files in /odm remain read-only; service.sh runs this before applying the POP payload.
#
# M1.2-C: this script is the single writer of the meishe merge directory and of the bind. Labels are
# applied file by file inside $MS_MERGE only (never chcon -R/restorecon -R, never a real /odm path).
MODDIR=$(cd "${0%/*}/.." && pwd)
MS_DIR=/odm/etc/camera/meishe_lut
MS_MERGE=$MODDIR/meishe_lut
MOUNTINFO=${OMNICAM_MOUNTINFO:-/proc/self/mountinfo}

[ -d "$MS_DIR" ] || exit 1
mkdir -p "$MS_MERGE" || exit 1

# The stock set: copied once, then kept. The camera's own files are never modified.
if [ ! -f "$MS_MERGE/.stock_copied" ]; then
  for f in "$MS_DIR"/*; do
    b=${f##*/}
    [ -f "$MS_MERGE/$b" ] || cp -f "$f" "$MS_MERGE/$b" 2>/dev/null
  done
  touch "$MS_MERGE/.stock_copied"
fi

# POP fish-eye base layer (M5 item 5). Stock lafa has no fisheyelayer.rgba.bin; the payload
# candidate is an 864x648 RGBA layer, not a 17^3 LUT, so pop.sh's 14855-byte header rewrite
# ignores it. The repo's 2 MiB tracked-file cap splits the exact bytes into two payload parts;
# concatenate them into the merge dir. A stock layer of the same name always wins, including
# one that appears after an OTA. A marker lets a later module without the payload remove the
# layer we staged instead of leaving it behind after a rollback. Stock stays read-only; the
# merge dir is what gets bound below (its files are labelled per file further down).
FISHEYE_LAYER=fisheyelayer.rgba.bin
FISHEYE_PARTS="$MODDIR/payload/fisheye"
FISHEYE_MARK="$MS_MERGE/.fisheye_payload"
stage_payload_layer() {
  if cat "$FISHEYE_PARTS/$FISHEYE_LAYER.part0" "$FISHEYE_PARTS/$FISHEYE_LAYER.part1" \
      > "$MS_MERGE/$FISHEYE_LAYER.tmp" 2>/dev/null; then
    if mv -f "$MS_MERGE/$FISHEYE_LAYER.tmp" "$MS_MERGE/$FISHEYE_LAYER" 2>/dev/null; then
      : > "$FISHEYE_MARK"
    else
      rm -f "$MS_MERGE/$FISHEYE_LAYER.tmp" 2>/dev/null
    fi
  else
    rm -f "$MS_MERGE/$FISHEYE_LAYER.tmp" 2>/dev/null
  fi
}
remove_payload_layer() {
  rm -f "$MS_MERGE/$FISHEYE_LAYER" "$FISHEYE_MARK" 2>/dev/null
}
ms_is_bound() {
  src=$(awk -v t="$MS_DIR" '$5 == t { r = $4 } END { if (r != "") print r }' "$MOUNTINFO" 2>/dev/null)
  [ -n "$src" ] || return 1
  [ "$src" = "$MS_MERGE" ] && return 0
  case "$src" in
    /adb/*)
      tail=${src#/adb/}
      [ -n "$tail" ] || return 1
      case "$MS_MERGE" in
        */"$tail") return 0 ;;
      esac
      ;;
  esac
  return 1
}
if ms_is_bound; then
  # The merge dir is already visible; it may hold a stock copy and the underlying
  # stock tree is not readable through the bind. Only our own marker proves the
  # layer is ours to refresh or remove; without it, leave the visible layer alone.
  if [ -f "$FISHEYE_MARK" ]; then
    if [ -f "$FISHEYE_PARTS/$FISHEYE_LAYER.part0" ] &&
       [ -f "$FISHEYE_PARTS/$FISHEYE_LAYER.part1" ]; then
      stage_payload_layer
    elif [ ! -f "$FISHEYE_PARTS/$FISHEYE_LAYER.part0" ] &&
         [ ! -f "$FISHEYE_PARTS/$FISHEYE_LAYER.part1" ]; then
      remove_payload_layer
    fi
  fi
elif [ -f "$MS_DIR/$FISHEYE_LAYER" ]; then
  if cmp -s "$MS_DIR/$FISHEYE_LAYER" "$MS_MERGE/$FISHEYE_LAYER" 2>/dev/null ||
     cp -f "$MS_DIR/$FISHEYE_LAYER" "$MS_MERGE/$FISHEYE_LAYER" 2>/dev/null; then
    rm -f "$FISHEYE_MARK" 2>/dev/null
  fi
elif [ -f "$FISHEYE_PARTS/$FISHEYE_LAYER.part0" ] &&
     [ -f "$FISHEYE_PARTS/$FISHEYE_LAYER.part1" ]; then
  stage_payload_layer
elif [ -f "$FISHEYE_PARTS/$FISHEYE_LAYER.part0" ] ||
     [ -f "$FISHEYE_PARTS/$FISHEYE_LAYER.part1" ]; then
  : # an incomplete payload keeps the previous verified layer until repaired
elif [ -f "$FISHEYE_MARK" ]; then
  remove_payload_layer
fi
# These exact names have no stock equivalents. Old installs may also have POP fallback copies.
for look in film_fuji_c200 film_gold200 film_gr_posi film_portra400 hncs_5550 leica_m9_5550 \
            x10_hu_po x10_qing_tou; do
  name=lafa_${look}.bin
  rm -f "$MS_MERGE/$name" "/data/adb/pop/meishe_lut/$name"
done

chmod 644 "$MS_MERGE"/* 2>/dev/null
chown root:root "$MS_MERGE"/* 2>/dev/null
# Per-file labels on the merge directory (the bind source). No recursive pass: a wrong -R is how the
# 2026-12-07 tag incident happened (AGENTS.md §九); every entry here is a file this script copied.
find "$MS_MERGE" -type d -exec chcon u:object_r:vendor_configs_file:s0 {} + 2>/dev/null
find "$MS_MERGE" -type f -exec chcon u:object_r:vendor_configs_file:s0 {} + 2>/dev/null

# The previous bind (a re-run, or an OTA that rebooted) has to go first: binds do not stack.
i=0
while [ $i -lt 4 ]; do
  umount "$MS_DIR" 2>/dev/null || break
  i=$((i+1))
done
if mount --bind "$MS_MERGE" "$MS_DIR"; then
  echo "mslut merged: $(ls "$MS_DIR"/*.bin 2>/dev/null | wc -l) luts"
else
  echo "mslut bind failed"
  exit 1
fi
