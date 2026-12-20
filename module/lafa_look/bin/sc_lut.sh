#!/system/bin/sh
# OmniCam Hydrogen - BasicTone SC 表（大师效果栏「饱和度」的载体），第 60 轮。
#
# 为什么需要它：
#   大师效果栏的「饱和度 / 对比度」值会进 `libCombineLut.so` 的 BasicTone：
#   logcat 里能看到 `BasicToneProcessNext() iSaturation,iContrast: -88_0` 和
#   `fuseSCLut() SC_coeff_...`。fuseSCLut 用下面 9 张 32³ 表做双线性插值，
#   断点是库内硬编码的 {-100, 0, 100}（sat × con 的 3×3 网格，SC0..2 = sat-100，SC3..5 = sat 0，
#   SC6..8 = sat+100）。
#   原厂这 9 张表的「饱和轴」几乎没有数据：实测 sat=-100 只把色度压到 ×0.948、+100 到 ×1.048，
#   整条滑杆 ±5%（≈4/255），所以滑到 -88 看起来毫无变化。「对比轴」倒是真的（暗部 ±25%）。
#
# 做法（tools/sc_lut_boost.py 生成 payload/sc_lut/）：
#   对每张表逐点把输出拆成 Rec.601 亮度 + 色度，只缩放色度，亮度曲线（对比/影调）一点不动：
#     out' = gray(out) + (out - gray(out)) * k
#     sat=-100 的表 k=1/1.6=0.625；sat=0 的三张 k=1.0（**SC3/4/5 与库存逐字节相同**，
#     所以值是 0 时画面和现在完全一样）；sat=+100 的表 k=1.6。
#   表格式：393216 B = 32³ × 3 平面 × float32 LE，平面顺序 B,G,R（已实测，SC4 是恒等表）。
#
# 结果（2026-11-14 实测）：饱和度 -100 时预览色度从 0.294 → 0.216（×0.74），肉眼可见；
# 改之前是 ×1.01（等于没变）。
# 2026-12-14 修复：旧 payload 的 +100 表因直接乘 1.6 出现 <0 / >1 的表值，POP「基础」拉正
# 自然饱和度会被 BasicTone 引擎变成品红/彩虹色块。payload 已用 tools/sc_lut_boost.py 按
# 保持亮度与色相的色域压缩重新生成（全表 [0,1]）；APK 侧 PopPort 在读取时也会做同样兜底。
#
# usage: sc_lut.sh on|off
set -u
MODDIR=$(cd "${0%/*}/.." && pwd)
DIR=$MODDIR/payload/sc_lut
BUSY=/data/adb/ksu/bin/busybox
STOCK_DIR=/data/adb/lafa_stock_sc
STATE=$MODDIR/config/sc_lut_applied

drop() {
  i=0
  while [ $i -lt 4 ]; do
    umount "$1" 2>/dev/null || break
    i=$((i+1))
  done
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

mkdir -p "$STOCK_DIR"
N=0
OK=0
while [ $N -lt 9 ]; do
  T=/odm/etc/camera/basictone/lmt/SC32Lut$N
  S=$STOCK_DIR/SC32Lut$N
  [ -f "$T" ] || { N=$((N+1)); continue; }
  case "${1:-}" in
    on)
      # 先把原厂表抄一份（只抄一次；已抄过就不动），off 用它把槽位盖回原厂内容。
      if [ ! -f "$S" ] && ! grep -q " $T " /proc/self/mountinfo; then
        cp "$T" "$S" && chmod 644 "$S"
        chcon u:object_r:vendor_configs_file:s0 "$S" 2>/dev/null
      fi
      SRC=$DIR/SC32Lut$N
      if [ -f "$SRC" ]; then
        prep "$SRC"
        drop "$SRC"            # bind 会顺带在源路径上叠一层，先清掉，免得下一次 off 抄到我们的表
        drop "$T"
        bind_one "$SRC" "$T" && OK=$((OK+1))
      fi
      ;;
    off)
      if [ -f "$S" ]; then
        prep "$S"
        drop "$T"
        bind_one "$S" "$T" && OK=$((OK+1))
      fi
      ;;
  esac
  N=$((N+1))
done
echo "${1:-}: $OK/9" > "$STATE" 2>/dev/null
echo "sc_lut ${1:-}: $OK/9"
