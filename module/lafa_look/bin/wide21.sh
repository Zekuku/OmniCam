#!/system/bin/sh
# 21mm 主摄满幅·HAL 半（第七十三轮）：把 [SATSwitchRatio] 的「超广角→主摄」换镜头点从
# 0.9186（22mm）挪到 0.875（21mm），让应用请求的 0.875 由主摄（5.0mm，满幅）来出。
#
# 用法： sh bin/wide21.sh on|off|status|requested
# 开关： config/wide21（有 = 开）；默认关。开机由 post-fs-data.sh 先挂一次，service.sh 再兜一次。
#
# /odm 是只读 erofs，永远不改原文件：把表复制到 /data/adb/lafa_look/wide21/ 改好，再 bind mount
# 到 /odm/etc/camera/CameraHWConfiguration.config（全局命名空间，HAL 进程才看得到）。
#
# 注意：HAL（vendor.qti.camera.provider-service_64）只在**自己启动时**读这份表；改完要重启 HAL：
#   su -c 'killall vendor.qti.camera.provider-service_64'
set -u

MODDIR=${MODDIR:-${0%/*}}
[ -d "$MODDIR/bin" ] || MODDIR=$(cd "$MODDIR/.." && pwd)
TARGET=/odm/etc/camera/CameraHWConfiguration.config
WORK=/data/adb/lafa_look/wide21
SRC=$WORK/CameraHWConfiguration.config
FLAG=$MODDIR/config/wide21
# 模块设置页里的那个开关（App 自己写；相机进程读的是 LSPosed 镜像，这里也读镜像，
# 否则会和「相机实际看到的值」对不上）
APPPREFS=$(ls /data/misc/apexdata/*/prefs/local.zk.camera/module_settings.xml 2>/dev/null | head -1)
[ -z "$APPPREFS" ] && APPPREFS=/data/user/0/local.zk.camera/shared_prefs/module_settings.xml
RATIO=${WIDE21_RATIO:-0.875}
# 第 310 轮：哈苏超清的成片 EXIF 焦距来自 [EquivalentFocalLengthIn35mmNonSAT] 里 opmode=-1 的两行
# （Mode[4] 主摄 / Mode[5] 长焦；用 31/41/61/67 标记值实测过，0x8009 的 professional 两行不参与）。
# 公式 eq = base × 请求倍率、DZ = eq ÷ 镜头原生 21 / 64.9，所以两点线性即可把四档钉住：
#   主摄 1.0 -> 21、第二点 -> 42；长焦 1.0 -> 65、1.8 -> 129.6（DZ 正好 1.9968）。
# 第二点的 x 必须和 App 实际发出的请求一致，否则 1.7 档会算偏：
#   台面上的 queue 包请求 2.0 -> 表写 2.0;  开了 hp_zoom17 的包请求 1.75 -> 表写 1.75。
# 现场实测（2026-12-05）：ft60 实验包**没有** marker 也请求 1.75，所以再给一个显式覆盖文件：
#   files/jiege/hp_wide2 内容就是倍率（如 "1.75"）。
HP17=/data/user/0/com.oplus.camera/files/jiege/hp_zoom17
HPW2=/data/user/0/com.oplus.camera/files/jiege/hp_wide2
WIDE2=2.0
if [ -f "$HP17" ]; then
  WIDE2=1.75
fi
if [ -f "$HPW2" ]; then
  v=$(tr -cd '0-9.\n' < "$HPW2" | head -1)
  case "$v" in ''|*[!0-9.]*) ;; *) WIDE2="$v" ;; esac
fi

# 开关：config/wide21 存在，或者模块设置里 wide_21mm_stop=true，
# 或者打开了「哈苏超清」——哈苏超清自己就要 0.9×（21mm）/ 2.7×（65mm）满幅，
# 这两档要的是同一张 HAL 表（换镜头点 0.875 + pointZoom 2.7），不能再去依赖普通模式那两个开关。
wide_wanted() {
  [ -f "$FLAG" ] && return 0
  [ -f "$APPPREFS" ] && grep -q 'name="wide_21mm_stop" value="true"' "$APPPREFS" 2>/dev/null
}

want() {
  wide_wanted && return 0
  [ -f "$APPPREFS" ] && grep -q 'name="hasselblad_hp" value="true"' "$APPPREFS" 2>/dev/null && return 0
  return 1
}

stage() {
  mkdir -p "$WORK" || return 1
  # 每次都从干净的 /odm 原表重做（第一次挂上以后 /odm 里看到的是我们自己的表）
  if [ -f "$WORK/stock.config" ]; then
    cp -f "$WORK/stock.config" "$SRC"
  else
    cp -f "$TARGET" "$SRC" || return 1
    cp -f "$TARGET" "$WORK/stock.config"
  fi
  photo42=0
  wide_wanted && photo42=1
  awk -v r="$RATIO" -v pz="${WIDE21_POINTZOOM:-1}" -v w2="${WIDE2:-2.0}" -v photo42="$photo42" '
    /^[ \t]*\[/ { sec = $0; gsub(/[ \t]/, "", sec); print; next }
    sec == "[SATSwitchRatio]" && /^[ \t]*#/ { print; next }
    sec == "[SATSwitchRatio]" && /CameraMinRatio[ \t]*=/ {
      split($0, parts, "="); head = parts[1]; body = parts[2]
      n = split(body, f, ";")
      out = ""
      for (i = 1; i <= n; i++) {
        v = f[i]; trimmed = v; gsub(/^[ \t]+|[ \t]+$/, "", trimmed)
        if (i == 2) v = " " r
        out = out (i > 1 ? ";" : "") v
      }
      print head "=" out; next
    }
    sec == "[SATSwitchRatio]" && /CameraSwitchRatio[ \t]*=/ {
      split($0, parts, "="); head = parts[1]; body = parts[2]
      n = split(body, f, ";")
      out = ""
      for (i = 1; i <= n; i++) {
        v = f[i]
        if (i == 1) v = " " r
        out = out (i > 1 ? ";" : "") v
      }
      print head "=" out; next
    }
    /^[ \t]*ratioRange[ \t]*=/ {
      split($0, parts, "="); head = parts[1]; body = parts[2]
      n = split(body, f, ";")
      if (n == 2) {
        if (sec == "[UltraWideStrategy]") { f[2] = " " r }
        else if (sec == "[WideStrategy]") { f[1] = " " r }
        else { print; next }
        print head "=" f[1] ";" f[2]; next
      }
      print; next
    }
    # 2026-12-01（第 263 轮）：0.875 换镜头点必须成套改。SAT 的「2SAT/3SAT 聚合分档」和策略子区间
    # 都以这个值为界；只改 [SATSwitchRatio] 会留下「0.875–0.9186 这一段：策略说主摄、聚合说超广角」
    # 的自相矛盾，HAL 的 SATLPMPolicy::GetCameraId 取不到镜头序号时直接 SIGABRT（相机闪退，
    # 伴随成片偶发变暗——劫持失败后走到没有提亮的旁路）。同一张表 11-29 也崩过，见 tombstone_04/17。
    (sec == "[UltraWideStrategy]" || sec == "[WideStrategy]" ||
     sec == "[SensorAggregationsFor3SATPhotoMode]" || sec == "[sensorAggregationsFor3SATNightMode]" ||
     sec == "[SensorAggregationsFor2SATPhotoMode]") &&
    /^[ \t]*(subStrategyRatioRangeList|zoomRange)/ {
      gsub(/0\.9186/, r); print; next
    }
    # 把自定义档位加进 HAL 的「点变焦」档位表。HAL 只对表里的比值
    # 做平滑过渡（[SatSmoothZoom]），不在表里就硬切。WIDE21_POINTZOOM=0 可关掉这项。
    sec == "[DivideZoomRatio]" && /^[ \t]*pointZoomRatio_Default[ \t]*=/ && pz == "1" {
      split($0, parts, "="); head = parts[1]; body = parts[2]
      n = split(body, f, ";"); cnt = 0; d1 = 0; d2 = 0; d42 = 0
      for (i = 1; i <= n; i++) {
        t = f[i]; gsub(/^[ \t]+|[ \t]+$/, "", t)
        num = t + 0
        if (!d1 && num > 0.875) { cnt++; g[cnt] = "0.875"; d1 = 1 }
        if (photo42 && !d42 && num >= 1.75) {
          if (num > 1.75) { cnt++; g[cnt] = "1.75" }
          d42 = 1
        }
        if (!d2 && num > 2.7) { cnt++; g[cnt] = "2.7"; d2 = 1 }
        cnt++; g[cnt] = t
      }
      out = ""
      for (i = 1; i <= cnt; i++) out = out (i > 1 ? "; " : " ") g[i]
      print head "=" out; next
    }
    # 第 310 轮：哈苏超清焦距表。只改 NonSAT 里 opmode=-1 的主摄/长焦两行，
    # 0x8009（professional）两行原样保留，免得动到大师/专业模式的 EXIF。
    sec == "[EquivalentFocalLengthIn35mmNonSAT]" && /^[ \t]*Mode\[/ {
      split($0, parts, "="); head = parts[1]; body = parts[2]
      n = split(body, f, ";")
      if (n < 6) { print; next }
      op = f[1]; gsub(/[ \t]/, "", op)
      cam = f[2]; gsub(/[ \t]/, "", cam)
      if (op != "-1") { print; next }
      if (cam == "0") {
        f[3] = " 1.0"; f[4] = " 21"; f[5] = " " w2; f[6] = " 42"
      } else if (cam == "3") {
        f[3] = " 1.0"; f[4] = " 65"; f[5] = " 1.8"; f[6] = " 129.6"
      } else { print; next }
      out = ""
      for (i = 1; i <= n; i++) out = out (i > 1 ? ";" : "") f[i]
      print head "=" out; next
    }
    { print }
  ' "$SRC" > "$WORK/staged.config" || return 1
  mv -f "$WORK/staged.config" "$SRC" || return 1
  chmod 644 "$SRC" 2>/dev/null
  chown root:root "$SRC" 2>/dev/null
  chcon u:object_r:vendor_configs_file:s0 "$SRC" 2>/dev/null
  return 0
}

mount_it() {
  # 必须先卸再 stage：SRC 在挂着的时候就是 bind mount 的源文件，直接 mv 覆盖会
  # 报 "Device or resource busy"，staging failed（第 310 轮实测踩到；原来顺序反了，
  # 导致开机挂上之后，运行期再跑一次 auto 永远失败）。
  umount "$TARGET" 2>/dev/null
  stage || { echo "wide21: staging failed"; return 1; }
  mount --bind "$SRC" "$TARGET" || { echo "wide21: mount failed"; return 1; }
  echo "wide21: mounted SAT switch at $RATIO (pointzoom=${WIDE21_POINTZOOM:-1}, wide2=${WIDE2:-2.0})"
}

umount_it() {
  i=0
  while [ $i -lt 3 ]; do
    umount "$TARGET" 2>/dev/null || break
    i=$((i + 1))
  done
  echo "wide21: unmounted (stock table)"
}

case "${1:-status}" in
  auto)
    if want; then mount_it || exit 1; else umount_it; fi
    ;;
  on)
    echo on > "$FLAG" 2>/dev/null
    mount_it
    ;;
  off)
    rm -f "$FLAG" 2>/dev/null
    umount_it
    ;;
  requested)
    if want; then echo on; else echo off; fi
    ;;
  status)
    if mount | grep -qF "$TARGET"; then echo "mount: bind ($SRC)"; else echo "mount: stock"; fi
    awk '/^[ \t]*\[SATSwitchRatio\]/{p=1} p{print} p&&/^[ \t]*$/{exit}' "$TARGET" 2>/dev/null | head -8
    ;;
  *)
    echo "usage: sh bin/wide21.sh on|off|status|requested"
    exit 2
    ;;
esac
