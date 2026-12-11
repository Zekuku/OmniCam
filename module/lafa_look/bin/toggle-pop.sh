#!/system/bin/sh
# OmniCam Hydrogen - 开关 POP（第 84 轮建立，第 88 轮改为即时生效）
#
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/toggle-pop.sh on'     打开
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/toggle-pop.sh off'    关闭
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/toggle-pop.sh status'
#
# 设置页「POP」总开关走的是同一条路：App 只写/删 config/pop，守护进程再调
# bin/pop_on.sh / bin/pop_off.sh。这里等于手工版的同一个入口，两条路行为一致：
#   on  —— 建标记 + 挂四层配置（缺模式行才重建库）
#   off —— 删标记 + 撤四层配置 + 清掉模式库里的 retroCamera 行
# 两个方向都会停一次相机，所以"改完重开相机"就生效，不用重启手机。
# 注意：必须 su -M（全局挂载命名空间），否则挂载只落在自己这个命名空间里。
set -u
MODDIR=$(cd "${0%/*}/.." 2>/dev/null && pwd)
# 兜底：$0 是相对路径/只有文件名时上面会失败，直接用固定模块路径（id 固定）
[ -d "${MODDIR:-}/bin" ] || MODDIR=/data/adb/modules/lafa_look
FLAG=$MODDIR/config/pop
case "${1:-status}" in
  on)
    sh "$MODDIR/bin/pop_on.sh"
    ;;
  off)
    sh "$MODDIR/bin/pop_off.sh"
    ;;
  status)
    [ -f "$FLAG" ] && echo "POP: on" || echo "POP: off"
    ;;
  *)
    echo "usage: toggle-pop.sh on|off|status"
    exit 2
    ;;
esac
