#!/system/bin/sh
# OmniCam Hydrogen — POP 状态镜像（M1.3）
#
# 相机进程（app uid）读不到 /data/adb：POP 的期望态与回执必须由 root 侧镜像到相机私有目录。
# 本脚本是这份镜像唯一的写者，不是新的状态权威：
#   输入  $MODDIR/config/pop          期望（存在=on，不存在=off）
#         $MODDIR/config/pop_applied  真实回执（on / off / failed-on / failed-off）
#         $MODDIR/config/pop_detail   失败原因（只有 failed-* 时才要求非空）
#   输出  /data/user/0/com.oplus.camera/files/jiege/pop_state
#         expected=<on|off>
#         applied=<回执原文，可能为空>
#         detail=<原因原文，可能为空>
#
# 只由 pop_on.sh / pop_off.sh 在写完回执后调用，service.sh 开机复核后调用；不写 pop_applied，
# 不改变任何回执语义。原子写（同目录临时文件 + mv），root:root 0644：相机进程可读、不能改写
# （与 files/jiege/master_applied 的只读约定一致；现有 master_x10.sh 也用 0644）。
#
# 调用方约定（缺文件时行为完全不变）：
#   [ -x "$MODDIR/bin/pop_state.sh" ] && sh "$MODDIR/bin/pop_state.sh" >/dev/null 2>&1
set -u

MODDIR=${OMNICAM_MODDIR:-}
[ -n "$MODDIR" ] || MODDIR=$(cd "${0%/*}/.." 2>/dev/null && pwd)
[ -d "${MODDIR:-}/bin" ] || MODDIR=/data/adb/modules/lafa_look

CAM=${OMNICAM_CAMERA_DATA:-/data/user/0/com.oplus.camera}
DIR=$CAM/files/jiege
OUT=$DIR/pop_state

expected=off
[ -f "$MODDIR/config/pop" ] && expected=on
applied=$(head -n 1 "$MODDIR/config/pop_applied" 2>/dev/null | tr -d '\r')
detail=$(head -n 1 "$MODDIR/config/pop_detail" 2>/dev/null | tr -d '\r')

mkdir -p "$DIR" 2>/dev/null || exit 1

tmp=$OUT.$$
if ! {
  printf 'expected=%s\n' "$expected"
  printf 'applied=%s\n' "${applied:-}"
  printf 'detail=%s\n' "${detail:-}"
} > "$tmp" 2>/dev/null; then
  rm -f "$tmp" 2>/dev/null
  exit 1
fi
chmod 0644 "$tmp" 2>/dev/null
if ! mv -f "$tmp" "$OUT" 2>/dev/null; then
  rm -f "$tmp" 2>/dev/null
  exit 1
fi
exit 0
