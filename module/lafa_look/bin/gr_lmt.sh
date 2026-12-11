#!/system/bin/sh
# 理光 GR 专属 LMT 目录 staging（第 82 轮 · B 步）
#
# 背景：原厂理光模式预览/成片都读共享的 /odm/etc/camera/basictone/lmt/LMTLut0..5，
# 而这 6 张 64³ 表同时被大师/专业的取景器借用；两边需求相反（大师预览要补偿表，
# 理光要原厂表），于是只能来回换表，谁先谁后就决定谁不正常。
# Muse 的做法是给理光一个**自己的**目录：把 /odm 的 lmt 树整份复制到相机私有目录，
# 再让理光的读取路径指过去，这样两张表互不相干、根本不用切换。
# 这一步只建目录（复制 + 属主 + SELinux 标签），不改任何读取逻辑 —— 用户不可见。
#
# 约定：
#   - 必须开机早期跑（/odm 还没被 POP 整目录 bind、还没被大师表覆盖时），否则源不干净；
#   - 根 6 张 LMTLut0..5 如果发现源已被污染，用 /data/adb/lafa_stock_lmt 的干净副本；
#   - LMTPhotoLut* / SCLut* 和 Muse 一样跳过（调色板 LUT 留在共享树）；
#   - 目录属主 = 相机 app uid，644/755 + restorecon。
APP=/data/user/0/com.oplus.camera
OUT=${GR_OUT:-$APP/files/ricoh_gr/lmt}
SRC=${GR_SRC:-/odm/etc/camera/basictone/lmt}
STOCK=/data/adb/lafa_stock_lmt

# 原厂根表指纹（第 81 轮从只读 erofs 分区抄下来核对过，只比前 8 位）
want_md5() {
  case "$1" in
    0) echo ad7cd9e7 ;;
    1) echo 33c771b7 ;;
    2) echo f5254c6a ;;
    3) echo 12fc9bde ;;
    4) echo 5ef47059 ;;
    5) echo e705b5d0 ;;
  esac
}

md5_of() { md5sum "$1" 2>/dev/null | cut -c1-8; }

fail() {
  echo "gr lmt: $*" >&2
  exit 1
}

root_source() {
  local name="LMTLut$1"
  if [ "$(md5_of "$STOCK/$name")" = "$(want_md5 "$1")" ]; then
    echo "$STOCK/$name"
  else
    # The boot service runs this before any of our overlays cover the stock tree.
    echo "$SRC/$name"
  fi
}

PARENT=$(dirname "$OUT")
PREVIOUS="$OUT.previous"
SENSOR_LUT=Photo/Sensor0/LMTLut0

# Recover if boot was interrupted while replacing the directory.
if [ ! -e "$OUT" ] && [ -d "$PREVIOUS" ]; then
  mv -T "$PREVIOUS" "$OUT" || fail "cannot restore previous directory"
fi
[ -s "$SRC/$SENSOR_LUT" ] || fail "missing source $SRC/$SENSOR_LUT"

# Check all six tables. Older versions could leave a partial copy with a valid LMTLut0.
cache_ready() {
  local n=0 source table
  cmp -s "$SRC/$SENSOR_LUT" "$OUT/$SENSOR_LUT" || return 1
  while [ "$n" -lt 6 ]; do
    source=$(root_source "$n")
    table="$OUT/LMTLut$n"
    [ -s "$table" ] && cmp -s "$source" "$table" || return 1
    n=$((n + 1))
  done
}

if cache_ready; then
  rm -rf "$PREVIOUS" || fail "cannot clean previous directory"
  echo "gr lmt: already staged at $OUT"
  exit 0
fi

APP_UID=$(stat -c %u "$APP") || fail "cannot read camera uid"
APP_GID=$(stat -c %g "$APP") || fail "cannot read camera gid"
mkdir -p "$PARENT" &&
  chown "$APP_UID:$APP_GID" "$PARENT" &&
  chmod 755 "$PARENT" &&
  restorecon "$PARENT" || fail "cannot prepare $PARENT"
STAGE=$(mktemp -d "$PARENT/.lmt.XXXXXX") || fail "cannot create staging directory"
trap 'rm -rf "$STAGE"' EXIT
trap 'exit 1' HUP INT TERM

n=0
while [ "$n" -lt 6 ]; do
  source=$(root_source "$n")
  [ -s "$source" ] && cp "$source" "$STAGE/LMTLut$n" ||
    fail "cannot copy $source"
  n=$((n + 1))
done

# Copy the remainder of the tree, keeping the same palette exclusions as before.
for f in "$SRC"/*; do
  [ -e "$f" ] || continue
  name=${f##*/}
  case "$name" in
    LMTPhotoLut*|SCLut*) continue ;;
    LMTLut0|LMTLut1|LMTLut2|LMTLut3|LMTLut4|LMTLut5) continue ;;
  esac
  cp -a "$f" "$STAGE/$name" || fail "cannot copy $f"
done

[ -s "$STAGE/$SENSOR_LUT" ] &&
  chown -R "$APP_UID:$APP_GID" "$STAGE" &&
  find "$STAGE" -type d -exec chmod 755 {} + &&
  find "$STAGE" -type f -exec chmod 644 {} + &&
  restorecon -R "$STAGE" || fail "cannot prepare the copied tables"

if [ -e "$OUT" ]; then
  rm -rf "$PREVIOUS" && mv -T "$OUT" "$PREVIOUS" || fail "cannot retain previous directory"
fi
if ! mv -T "$STAGE" "$OUT"; then
  if [ -d "$PREVIOUS" ]; then
    mv -T "$PREVIOUS" "$OUT" || fail "cannot restore previous directory"
  fi
  fail "cannot publish copied tables"
fi
rm -rf "$PREVIOUS" || fail "cannot clean previous directory"
echo "gr lmt: staged at $OUT (uid $APP_UID)"
