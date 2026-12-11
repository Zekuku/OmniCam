#!/system/bin/sh
# Keep a writable camera LUT directory for the POP payload and restore the eight retired filter names.
# The stock files in /odm remain read-only; service.sh runs this before applying the POP payload.
MODDIR=$(cd "${0%/*}/.." && pwd)
MS_DIR=/odm/etc/camera/meishe_lut
MS_MERGE=$MODDIR/meishe_lut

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
# These exact names have no stock equivalents. Old installs may also have POP fallback copies.
for look in film_fuji_c200 film_gold200 film_gr_posi film_portra400 hncs_5550 leica_m9_5550 \
            x10_hu_po x10_qing_tou; do
  name=lafa_${look}.bin
  rm -f "$MS_MERGE/$name" "/data/adb/pop/meishe_lut/$name"
done

chmod 644 "$MS_MERGE"/* 2>/dev/null
chown root:root "$MS_MERGE"/* 2>/dev/null
chcon -R u:object_r:vendor_configs_file:s0 "$MS_MERGE" 2>/dev/null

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
