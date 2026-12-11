#!/system/bin/sh
# Deploy Muse's engine data and look tables into the camera's private directory.
MODDIR=$(cd "${0%/*}/.." && pwd)
APP=/data/user/0/com.oplus.camera
SRC=$MODDIR/payload/master_color
ROOT=$APP/files/jiege/mastercolor
[ -d "$APP/files" ] && [ -f "$SRC/hncs_engine.bin" ] && [ -f "$SRC/scene.bin" ] || exit 1
APP_UID=$(stat -c %u "$APP") || exit 1
STAMP=$(grep '^versionCode=' "$MODDIR/module.prop") || exit 1

# Keep the selection and invalidate baked tables only when their input data changes.
if [ "$(cat "$ROOT/stamp" 2>/dev/null)" != "$STAMP" ] ||
    ! cmp -s "$SRC/hncs_engine.bin" "$ROOT/hncs_engine.bin" ||
    ! cmp -s "$SRC/scene.bin" "$ROOT/scene.bin" ||
    ! diff -rq "$SRC/looks" "$ROOT/looks" >/dev/null 2>&1; then
  STAGE=$ROOT.new
  rm -rf "$STAGE"
  mkdir -p "$STAGE/live" || exit 1
  cp -R "$SRC/." "$STAGE/" || exit 1
  if [ -f "$ROOT/look" ]; then cp "$ROOT/look" "$STAGE/" || exit 1; fi
  echo "$STAMP" > "$STAGE/stamp" || exit 1
  chown -R "$APP_UID:$APP_UID" "$STAGE" || exit 1
  chmod 0771 "$STAGE" "$STAGE/live" || exit 1
  rm -rf "$ROOT"
  mv "$STAGE" "$ROOT" || exit 1
fi
restorecon -R "$ROOT" 2>/dev/null || true
