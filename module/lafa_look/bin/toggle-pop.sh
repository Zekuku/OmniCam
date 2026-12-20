#!/system/bin/sh
# OmniCam Hydrogen — POP 总开关的唯一手工入口（M1 / 模块锁顺序 M4.8）
#
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/toggle-pop.sh on'
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/toggle-pop.sh off'
#   su -M -c 'sh /data/adb/modules/lafa_look/bin/toggle-pop.sh status'
#
# 约定（docs/pop-mode-port-plan.md §5.1）：
#   - 期望 flag `config/pop` 只由模块 App 或本脚本改；pop_on/off 只执行迁移。
#   - 回执 `config/pop_applied` 只由 pop_on/off 在成功后写 on/off，失败写 failed-on/failed-off，
#     原因在 `config/pop_detail`。
#   - on/off 会停一次相机；status 只读，不碰挂载、不拿锁。
#
# M4.8 修订（模块锁顺序）：on/off 先拿模块锁，再写/删期望 flag，最后用 --locked 调子脚本。
# 旧顺序（先写 flag，再让 pop_on/off 自己去 flock）会给 service.sh 的守护进程留一个窗口：
# 它可能在这几十毫秒里先拿到锁、看到 flag 变了就自己迁移一遍 —— 重复迁移、双停相机，最坏是
# toggle 等锁超时写出 failed-on，而守护进程那次其实已经成功。持锁后再改 flag，守护进程只会在
# 迁移结束后拿到锁，看到 pop == pop_applied，什么都不做。进程退出即释放锁。
set -u

MODDIR=${OMNICAM_MODDIR:-}
[ -n "$MODDIR" ] || MODDIR=$(cd "${0%/*}/.." 2>/dev/null && pwd)
[ -d "${MODDIR:-}/bin" ] || MODDIR=/data/adb/modules/lafa_look

CAM=${OMNICAM_CAMERA_DATA:-/data/user/0/com.oplus.camera}
MOUNTINFO=${OMNICAM_MOUNTINFO:-/proc/self/mountinfo}
DB=$CAM/databases/mode_data.db
FLAG=$MODDIR/config/pop
# 内部启用标记（模块私有、不在 config/ 里）：只有成功 on 过才存在，restore_app_flags 靠它判断
# 「这台设备曾经真的开成过 POP」，而不是只看设置里的偏好。
ENABLE=/data/adb/pop/enable
BASIC=/odm/etc/camera/basictone
FLUT=/odm/etc/camera/filters_lut

# 与 pop_on.sh / pop_off.sh / 守护进程共用 lifecycle.sh 的同一把模块锁。
lock_or_exit() {
  if [ ! -f "$MODDIR/bin/lifecycle.sh" ]; then
    echo "lifecycle.sh missing" >&2
    exit 1
  fi
  . "$MODDIR/bin/lifecycle.sh" 2>/dev/null || { echo "lifecycle.sh unreadable" >&2; exit 1; }
  lock_module || { echo "module lock timeout" >&2; exit 1; }
  if [ ! -f "$MODDIR/module.prop" ] || [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]; then
    echo "module unavailable" >&2
    exit 1
  fi
  if [ -f "$MODDIR/config/daemon_stop" ]; then
    echo "module stopped (config/daemon_stop)" >&2
    exit 1
  fi
}

case "${1:-status}" in
  on)
    lock_or_exit
    mkdir -p "$MODDIR/config" 2>/dev/null || { echo "config dir unavailable" >&2; exit 1; }
    was=off
    [ -f "$FLAG" ] && was=on
    echo on > "$FLAG" || { echo "cannot write $FLAG" >&2; exit 1; }
    applied=$(head -n 1 "$MODDIR/config/pop_applied" 2>/dev/null)
    if [ "$was" = on ] && [ "$applied" = on ]; then
      # 已经成功应用过（flag 与回执都是 on）：不重复迁移（不停相机、不重建模式库），
      # 只补内部启用标记 —— 上一次 toggle 在 pop_on 成功后、写 enable 前被中断时缺的就是它。
      rc=0
    else
      sh "$MODDIR/bin/pop_on.sh" --locked
      rc=$?
    fi
    if [ "$rc" = 0 ]; then
      # M1.2-A：内部启用标记只在迁移成功后写。设置里的 pop_mode 会被 service.sh 的
      # restore_app_flags 当成「用户想开」，没有这个标记就不许在开机/重刷后把 POP 放回来。
      if ! { mkdir -p /data/adb/pop 2>/dev/null && printf 'on\n' > "$ENABLE" 2>/dev/null; }; then
        echo "cannot arm $ENABLE (POP will not be restored after reboot)" >&2
        exit 1
      fi
    else
      # 开失败：pop_on.sh 已经 recover_to_off（撤层 + 删模式库行）。这里把期望 flag 一起撤掉，
      # 否则重启时 service.sh 会按残留 flag 再挂一遍，用户看到的是「报错了却又能用」。
      # 回执 failed-on + pop_detail 保留原因，守护进程随后按 off 收敛并清掉 detail。
      rm -f "$FLAG" 2>/dev/null
      rm -f "$ENABLE" 2>/dev/null
    fi
    exit "$rc"
    ;;
  off)
    lock_or_exit
    previous=off
    [ -f "$FLAG" ] && previous=on
    armed=no
    [ -f "$ENABLE" ] && armed=yes
    # 先清启用标记再删期望 flag：任何中断都只会落在「flag 在、enable 不在」，
    # 不会出现 pref=true + enable + 无 flag 被 restore_app_flags 误恢复的场景。
    rm -f "$ENABLE" 2>/dev/null
    if ! rm -f "$FLAG"; then
      echo "cannot remove $FLAG" >&2
      if [ "$armed" = yes ]; then
        mkdir -p /data/adb/pop 2>/dev/null && printf 'on\n' > "$ENABLE" 2>/dev/null
      fi
      exit 1
    fi
    sh "$MODDIR/bin/pop_off.sh" --locked
    rc=$?
    if [ "$rc" != 0 ] && [ "$previous" = on ]; then
      # 关失败：把「想开」的期望态与启用标记放回去，交给守护进程按 pop_on 收敛，
      # 不让设备停在「flag 没了、层还挂着」的半状态。
      mkdir -p "$MODDIR/config" 2>/dev/null && echo on > "$FLAG" 2>/dev/null
      if [ "$armed" = yes ]; then
        mkdir -p /data/adb/pop 2>/dev/null && printf 'on\n' > "$ENABLE" 2>/dev/null
      fi
    fi
    exit "$rc"
    ;;
  status)
    want=off
    [ -f "$FLAG" ] && want=on
    applied=$(cat "$MODDIR/config/pop_applied" 2>/dev/null)
    [ -n "${applied:-}" ] || applied=unknown
    detail=$(cat "$MODDIR/config/pop_detail" 2>/dev/null)
    mps=$(awk '{ print $5 }' "$MOUNTINFO" 2>/dev/null)
    basic=no
    flut=no
    printf '%s\n' "$mps" | grep -Fxq "$BASIC" && basic=yes
    printf '%s\n' "$mps" | grep -Fxq "$FLUT" && flut=yes
    row=no
    [ -f "$DB" ] && grep -aq retroCamera "$DB" 2>/dev/null && row=yes
    enable=absent
    [ -f "$ENABLE" ] && enable=present
    echo "POP expected=$want applied=$applied enable=$enable layers(basictone=$basic filters_lut=$flut) mode_row=$row"
    [ -z "${detail:-}" ] || echo "detail: $detail"
    exit 0
    ;;
  *)
    echo "usage: toggle-pop.sh on|off|status" >&2
    exit 2
    ;;
esac
