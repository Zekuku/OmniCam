#!/system/bin/sh
# 暗片探针（第 266 轮，Zeku 要求「你正常拍，触发了自动抓日志」）
#
# 做两件事：
#   1) 常驻 logcat 环形缓冲（4MB x 5，自动轮转），只丢在内存/磁盘上，不刷屏；
#   2) 盯着 /sdcard/DCIM/Camera 的新照片：等它最终片落定（大小稳定、不是 hdrStat:-1 的临时片），
#      一旦 MakerNote 命中暗片签名 hdrStat=1，就把「照片 + 当时的环形日志 + 环境快照」存成一份证据包。
#
# 判据（第 263/265/266 轮实测）：暗片 = "hdrStat":"1" + lightUp:0 + cvtm:-1，
# 正常片 = hdrStat:2；临时片 = hdrStat:-1（必须跳过，不能误判）。
#
# 用法：su -c 'sh /data/local/tmp/omnicam-darkprobe/probe.sh start|stop|status'
DIR=/data/local/tmp/omnicam-darkprobe
LOG=$DIR/ring.log
CAM=/sdcard/DCIM/Camera
PID=$DIR/probe.pid
LAST=$DIR/last_seen

start_logcat() {
  pkill -f "logcat -v threadtime -b all -r" 2>/dev/null
  nohup logcat -v threadtime -b all -r 4096 -n 5 -f "$LOG" >/dev/null 2>&1 &
  echo $! > "$DIR/logcat.pid"
}

watch() {
  last=""
  while true; do
    newest=$(ls -t $CAM/IMG*.heic $CAM/IMG*.jpg 2>/dev/null | head -1)
    if [ -n "$newest" ] && [ "$newest" != "$last" ]; then
      last="$newest"
      echo "$(date '+%F %T') new file: $newest" >> $DIR/watch.log
      # 等最终片：大小连续 3 次不变，最多 240s（临时片会被替换）
      prev=0; stable=0; waited=0
      while [ $waited -lt 240 ]; do
        sleep 5; waited=$((waited+5))
        cur=$(stat -c %s "$newest" 2>/dev/null || echo 0)
        if [ "$cur" = "$prev" ] && [ "$cur" -gt 0 ]; then
          # 大小稳定后还要确认不是临时片（hdrStat:-1）
          if ! grep -aq '"hdrStat":"-1"' "$newest" 2>/dev/null; then
            stable=$((stable+1))
            [ $stable -ge 2 ] && break
          else
            stable=0
          fi
        else
          stable=0
        fi
        prev=$cur
      done
      if grep -aq '"hdrStat":"1"' "$newest" 2>/dev/null; then
        ts=$(date '+%Y%m%d-%H%M%S')
        hit=$DIR/hit-$ts
        mkdir -p "$hit"
        cp "$newest" "$hit/" 2>/dev/null
        for i in "" .1 .2 .3 .4; do
          [ -f "$LOG$i" ] && cat "$LOG$i" >> "$hit/logcat.txt"
        done
        {
          echo "file=$newest"
          echo "captured_at=$ts"
          echo "size=$(stat -c %s "$newest")"
          dumpsys window 2>/dev/null | grep -m1 mCurrentFocus
          echo "--- props"
          getprop 2>/dev/null | grep -iE 'camera|hybridraw|odt' | head -40
        } > "$hit/context.txt" 2>/dev/null
        echo "$(date '+%F %T') DARK HIT -> $hit (photo + $(du -h "$hit/logcat.txt" 2>/dev/null | cut -f1) log)" >> $DIR/watch.log
      fi
    fi
    sleep 2
  done
}

case "$1" in
  start)
    mkdir -p $DIR
    start_logcat
    # 杀掉旧 watcher
    [ -f "$DIR/watch.pid" ] && kill "$(cat "$DIR/watch.pid")" 2>/dev/null
    nohup sh "$0" watch >/dev/null 2>&1 &
    echo $! > "$DIR/watch.pid"
    echo "probe started: logcat pid=$(cat $DIR/logcat.pid 2>/dev/null) watch pid=$(cat $DIR/watch.pid)"
    ;;
  stop)
    [ -f "$DIR/watch.pid" ] && kill "$(cat "$DIR/watch.pid")" 2>/dev/null
    [ -f "$DIR/logcat.pid" ] && kill "$(cat "$DIR/logcat.pid")" 2>/dev/null
    rm -f $DIR/watch.pid $DIR/logcat.pid
    echo "probe stopped"
    ;;
  watch) watch ;;
  status)
    echo "dir: $DIR"
    ls -l $DIR 2>/dev/null | head -12
    echo "--- logcat:"; pgrep -af 'logcat -v threadtime' | head -2
    echo "--- watcher:"; pgrep -af 'probe.sh watch' | head -2
    echo "--- hits:"; ls -d $DIR/hit-* 2>/dev/null | tail -5
    echo "--- watch.log tail:"; tail -5 $DIR/watch.log 2>/dev/null
    ;;
  *) echo "usage: $0 start|stop|status"; exit 2 ;;
esac
