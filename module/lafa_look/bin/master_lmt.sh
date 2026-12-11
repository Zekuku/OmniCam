#!/system/bin/sh
# OmniCam Hydrogen - master (大师) preview fix.
#
# Why: with the master mode version tag on, the camera's professional/master preview runs the
# BasicTone LMT pass and reads the 64-cube master tables (lmt/LMTLut0..5). On lafa the preview is an
# SDR 8-bit surface (func_support_hdr_transform = false, no EDR), so applying those capture-encoded
# tables to the display-encoded preview lifts the whole frame (white veil, clipped highlights).
#
# Round 38 (2026-11-13, 第五十八轮·续四十八): colour-chart measurement settled what this table can
# do on this ROM. Compared patch by patch against a master still (same chart, same frame):
#     identity table      dE 52.4   (too bright by 12.3 %)
#     display table       dE 62.8
#     chart table         dE 65.5   (chroma boost backfires)
#     luma-only table     dE 42.9   <- default now
# The luma-only cube is reproduced by T(A) to within 2.6/255 over all 12 patches, i.e. the table
# consumes the screen's own Display-P3 code values - no sRGB/P3 conversion in between. Its chroma
# part barely takes effect (asked x2.2, delivered x1.18), so only the luma curve is worth using.
# 2026-11-13: 手机里只保留这一张表（Zeku 要求清掉其余实验表）。要回退到"完全不改"或做 A/B，
# 把仓库里 artifacts/master-gamma/generated/ 下的表 push 回 payload/master/ 再用 `file` 挂：
#   master_lmt.sh file $MODDIR/payload/master/identity64.lmt     # 完全不动
#   master_lmt.sh file $MODDIR/payload/master/master64_display.lmt
#   master_lmt.sh file $MODDIR/payload/master/master64_chart.lmt
#
# usage: master_lmt.sh on|off|file <64cube.lmt>
MODDIR=$(cd "${0%/*}/.." && pwd)
BUSY=/data/adb/ksu/bin/busybox
# 默认挂"只校亮度"表（2026-11-13 续四十八）：用色卡逐格量过，它比恒等表更接近成片
#   （ΔE 52.4 → 42.9，白 39.9 → 32.0，中灰 12.0 → 2.4，没有任何一格变差）。
#   其他表都留在 payload/master 里，可用 `file` 参数挂回来对照。
SRC="$MODDIR/payload/master/master64_luma.lmt"
N=6
# 原厂表的干净副本（2026-11-14 第 82 轮）：POP 的整目录 bind 让 /data/adb/pop/basictone/lmt 也被
# 我们挂过大师表，那里已经不能当"原厂"用了。off 现在从这个目录把原厂表 bind 回去。
STOCK_DIR=/data/adb/lafa_stock_lmt

apply() {
  local target=$1 i=0
  while [ $i -lt 4 ]; do
    umount "$target" 2>/dev/null || break
    i=$((i+1))
  done
}

# 2026-11-13: /odm/etc/camera/basictone 是 POP 的整目录 bind，所以往 /odm/.../LMTLutN 上再 bind 时，
# toybox 会顺带在源路径 /data/adb/pop/basictone/lmt/LMTLutN 上也挂一层。留着它有两个坏处：
# 下一轮 pop.sh 重建 basictone 时会把我们的表当成原厂表，而且 umount 时容易连带把 /odm 那层一起
# 干掉（实测出现过）。所以每次挂之前先把这个残留清掉。
clear_src() {
  SRC_PATH=$1
  i=0
  while [ $i -lt 4 ]; do
    grep -q " $SRC_PATH " /proc/self/mountinfo 2>/dev/null || break
    umount "$SRC_PATH" 2>/dev/null || break
    i=$((i+1))
  done
}

case "$1" in
  on)
    [ -s "$SRC" ] || { echo "missing or empty $SRC" >&2; exit 1; }
    chown root:root "$SRC"; chmod 644 "$SRC"
    chcon u:object_r:vendor_configs_file:s0 "$SRC" 2>/dev/null
    OK=0
    N=0
    while [ $N -lt 6 ]; do
      T=/odm/etc/camera/basictone/lmt/LMTLut$N
      if [ -f "$T" ]; then
        apply "$T"
        if $BUSY mount --bind "$SRC" "$T" && cmp -s "$SRC" "$T"; then
          OK=$((OK+1))
        else
          echo "master lmt: slot $N could not be verified" >&2
        fi
      fi
      N=$((N+1))
    done
    echo "master lmt mounted $OK/6: ${SRC##*/}"
    [ "$OK" -eq "$N" ]
    ;;
  file)
    # bake 试验：把任意一张 64^3 表挂到六个槽位（2026-11-10，显示域重烘）。
    SRC=$2
    [ -f "$SRC" ] || { echo "missing $SRC"; exit 1; }
    chown root:root "$SRC"; chmod 644 "$SRC"
    chcon u:object_r:vendor_configs_file:s0 "$SRC" 2>/dev/null
    OK=0
    N=0
    while [ $N -lt 6 ]; do
      T=/odm/etc/camera/basictone/lmt/LMTLut$N
      if [ -f "$T" ]; then
        apply "$T"
        if $BUSY mount --bind "$SRC" "$T"; then OK=$((OK+1)); fi
      fi
      N=$((N+1))
    done
    echo "master lmt file mounted $OK/6: $SRC"
    ;;
  off)
    OK=0
    N=0
    while [ $N -lt 6 ]; do
      T=/odm/etc/camera/basictone/lmt/LMTLut$N
      STOCK=$STOCK_DIR/LMTLut$N
      if [ -s "$STOCK" ] && [ -f "$T" ]; then
        if ! cmp -s "$STOCK" "$T"; then
          apply "$T"
          # An unmount may already expose the stock table. Otherwise bind the verified backup.
          if ! cmp -s "$STOCK" "$T"; then
            $BUSY mount --bind "$STOCK" "$T" || echo "master lmt: slot $N bind failed" >&2
          fi
        fi
        if cmp -s "$STOCK" "$T"; then
          OK=$((OK+1))
        else
          echo "master lmt: slot $N is not stock" >&2
        fi
      else
        echo "master lmt: missing target or stock backup for slot $N" >&2
      fi
      N=$((N+1))
    done
    echo "master lmt off (stock $OK/6)"
    [ "$OK" -eq "$N" ]
    ;;
  *)
    echo "usage: $0 on|off|file <64cube.lmt>"
    exit 1
    ;;
esac
