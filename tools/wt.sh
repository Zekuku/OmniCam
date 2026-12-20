#!/usr/bin/env bash
# OmniCam 多窗口工作树：每个窗口一棵独立的源码树 + 独立编译产物，互不覆盖。
# 用法：tools/wt.sh help
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WT_ROOT="${OMNICAM_WT_ROOT:-$(dirname "$ROOT")/OmniCam-wt}"
BUILD_ROOT="$WT_ROOT/_builds"
BASE_BRANCH="${OMNICAM_WT_BASE:-main}"

usage() {
  cat <<'EOF'
OmniCam 多窗口工作树（每个窗口一份独立源码，装 APK 不会互相覆盖源码）

  tools/wt.sh add A             # 建工作树 ../OmniCam-wt/A，分支 wt/A，从 main 起
  tools/wt.sh list              # 列出所有工作树：分支、未提交改动、最近 APK
  tools/wt.sh build A           # 在 A 里编译，产物存 _builds/A-<commit>[-dirty].apk
  tools/wt.sh install A         # 编译并装到手机（自动借相机租约，记录装的是谁）
  tools/wt.sh sync A            # 把 main 的新提交合进 wt/A
  tools/wt.sh merge A           # 把 wt/A 合回 main（要求主树已提交干净）
  tools/wt.sh remove A          # 删掉工作树（分支保留）
  tools/wt.sh doctor            # 体检：主树有没有未提交源码导致新树编不过

为什么要它：
  - 两个窗口在同一个文件夹里改，`assembleDebug` 会把彼此未提交的改动一起编译进去；
  - 同一个包名 local.zk.camera，后装的 APK 会覆盖先装的，A 的测试就被打断了；
  - 每个窗口一棵树 + 一个分支，源码永远在 git 里，谁也不会被谁覆盖。

手机同一时刻只能跑一个 APK（同一个包名），所以上机仍要排队：
`tools/phone.sh status` 会显示当前装的是哪个窗口、哪个提交。
要两个功能同时在手机上，先 `merge` 出一个合并提交再装。

环境变量：OMNICAM_WT_ROOT（工作树根，默认 ../OmniCam-wt）、OMNICAM_WT_BASE（基线分支，默认 main）
EOF
}

die() { echo "错误：$*" >&2; exit 1; }

# 主树里有未跟踪的源码 = 新工作树（从 commit 起）会缺文件，编译必失败
preflight_untracked() {
  git -C "$ROOT" status --porcelain 2>/dev/null \
    | awk '$1=="??"{ $1=""; sub(/^ /,""); print }' \
    | grep -E '\.(java|kt|cpp|h|hpp|c|xml|json|lmt|sh)$' \
    | grep -vE '^(artifacts|symbols_work|OmniCam-Muse)/' || true
}
need_name() {
  [ "$#" -ge 1 ] && [ -n "$1" ] || { echo "要指定工作树名字，例如 A、B、beauty" >&2; exit 2; }
  case "$1" in
    *[!A-Za-z0-9._-]*) die "名字只能用字母、数字、点、下划线、连字符：$1" ;;
    .|..) die "名字不合法：$1" ;;
  esac
}

wt_path() { printf '%s/%s' "$WT_ROOT" "$1"; }
wt_branch() { printf 'wt/%s' "$1"; }

exists() { [ -d "$(wt_path "$1")/.git" ] || [ -f "$(wt_path "$1")/.git" ]; }

cmd_add() {
  need_name "${1:-}"
  local name="$1" path branch
  path="$(wt_path "$name")"
  branch="$(wt_branch "$name")"
  exists "$name" && die "工作树已存在：$path"
  [ -e "$path" ] && die "目录已存在但不是工作树：$path"

  local missing
  missing="$(preflight_untracked)"
  if [ -n "$missing" ]; then
    echo "⚠️ 主树有未跟踪的源码文件（$(printf '%s\n' "$missing" | wc -l) 个），它们不在任何提交里："
    printf '%s\n' "$missing" | head -8 | sed 's/^/     /'
    [ "$(printf '%s\n' "$missing" | wc -l)" -gt 8 ] && echo "     ..."
    echo "   新工作树从 commit 起，不含这些文件 → 很可能编译失败。"
    echo "   建议先在主树把它们提交（只 add 自己的文件），再建/同步工作树。"
    echo
  fi

  mkdir -p "$WT_ROOT" "$BUILD_ROOT"
  if git -C "$ROOT" show-ref --verify --quiet "refs/heads/$branch"; then
    git -C "$ROOT" worktree add "$path" "$branch"
  else
    git -C "$ROOT" worktree add -b "$branch" "$path" "$BASE_BRANCH"
  fi

  # 本机专属文件（.gitignore 里，工作树不会带过去）
  if [ -f "$ROOT/lafa-port/local.properties" ]; then
    cp "$ROOT/lafa-port/local.properties" "$path/lafa-port/local.properties"
  fi

  # 大块只读素材用软链，别每个树都复制几个 G
  local d exclude
  # --git-common-dir 会返回相对路径（".git"），从别的目录跑就会在 cwd 造出杂项目录。
  exclude="$(git -C "$ROOT" rev-parse --absolute-git-dir)/info/exclude"
  mkdir -p "$(dirname "$exclude")"
  grep -qx '# omnicam-wt symlinks' "$exclude" 2>/dev/null || printf '# omnicam-wt symlinks\n' >> "$exclude"
  for d in symbols_work OmniCam-Muse; do
    if [ -d "$ROOT/$d" ] && [ ! -e "$path/$d" ]; then
      ln -s "$ROOT/$d" "$path/$d"
    fi
    # .gitignore 里的 "/目录/" 只匹配目录，软链要单独按名字忽略
    grep -qx "$d" "$exclude" 2>/dev/null || printf '%s\n' "$d" >> "$exclude"
  done

  local dirty
  dirty=$(git -C "$ROOT" status --porcelain | wc -l)
  echo "✅ 已建工作树：$path"
  echo "   分支：$branch（从 $BASE_BRANCH 起）"
  if [ "$dirty" -gt 0 ]; then
    echo "   ⚠️ 主树还有 $dirty 个未提交改动，**没有**带进这棵树。"
    echo "      你需要的那部分，先在主树提交，再 tools/wt.sh sync $name。"
  fi
  echo
  echo "下一步："
  echo "  cd $path && ...改代码..."
  echo "  tools/wt.sh build $name"
  echo "  tools/wt.sh install $name"
}

cmd_list() {
  echo "工作树根：$WT_ROOT"
  echo
  git -C "$ROOT" worktree list | while read -r p _rest; do
    local name dirty apk
    if [ "$p" = "$ROOT" ]; then
      name="（主树）"
    elif [ "$(dirname "$p")" = "$WT_ROOT" ]; then
      name="$(basename "$p")"
    else
      name="$(basename "$p")"
    fi
    if [ -d "$p/.git" ] || [ -f "$p/.git" ]; then
      dirty=$(git -C "$p" status --porcelain 2>/dev/null | wc -l)
      apk=$(ls -1t "$BUILD_ROOT/$name"-*.apk 2>/dev/null | head -1 || true)
      printf '  %-12s %s\n' "$name" "$(git -C "$p" rev-parse --abbrev-ref HEAD 2>/dev/null)"
      printf '  %-12s 未提交 %s 项；最近产物 %s\n' "" "$dirty" "${apk:-无}"
    fi
  done
  echo
  local inst="/tmp/omnicam_phone.installed"
  if [ -f "$inst" ]; then
    echo "手机上现在装的是："
    sed 's/^/  /' "$inst"
  else
    echo "手机上现在装的是：（没有记录；下次用 tools/wt.sh install 或 phone.sh adb install 会自动记）"
  fi
}

build_tree() {
  local name="$1" path
  path="$(wt_path "$name")"
  exists "$name" || die "没有这个工作树：$path（先 tools/wt.sh add $name）"
  [ -d "$path/lafa-port" ] || die "工作树里没有 lafa-port：$path"

  echo "编译 $name ..."
  (
    cd "$path/lafa-port"
    export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk17}"
    export PATH="$JAVA_HOME/bin:$PATH"
    export ANDROID_HOME="${ANDROID_HOME:-$HOME/tools/android-sdk}"
    # gradle 缓存是共享的，两个窗口同时编译会互相卡，统一拿 build 锁
    flock -w 900 /tmp/omnicam_build.lock -c './gradlew :app:assembleDebug --no-daemon --console=plain'
  ) || {
    echo
    local miss
    miss="$(preflight_untracked)"
    if [ -n "$miss" ]; then
      echo "提示：主树有 $(printf '%s\n' "$miss" | wc -l) 个未跟踪源码没进 git，新工作树可能因缺文件编译失败。" >&2
      printf '%s\n' "$miss" | head -6 | sed 's/^/     /' >&2
    fi
    die "编译失败：$name"
  }

  local apk="$path/lafa-port/app/build/outputs/apk/debug/app-debug.apk"
  [ -f "$apk" ] || die "没找到编译产物：$apk"

  local sha dirty out meta
  sha=$(git -C "$path" rev-parse --short HEAD)
  dirty=$(git -C "$path" status --porcelain | wc -l)
  mkdir -p "$BUILD_ROOT"
  if [ "$dirty" -gt 0 ]; then
    out="$BUILD_ROOT/$name-$sha-dirty.apk"
  else
    out="$BUILD_ROOT/$name-$sha.apk"
  fi
  cp -f "$apk" "$out"
  meta="${out%.apk}.txt"
  {
    echo "tree=$name"
    echo "commit=$sha"
    echo "branch=$(git -C "$path" rev-parse --abbrev-ref HEAD)"
    echo "dirty=$dirty"
    echo "built=$(date '+%F %T')"
    printf 'sha256='; sha256sum "$out" | cut -d' ' -f1
  } > "$meta"
  echo "✅ 产物：$out"
  if [ "$dirty" -gt 0 ]; then
    echo "   ⚠️ 这棵树有 $dirty 个未提交改动，产物是 -dirty 版；要可复现就先 commit。"
  fi
  echo "$out"
}

cmd_build() {
  need_name "${1:-}"
  build_tree "$1" >/dev/null
  local apk
  apk=$(ls -1t "$BUILD_ROOT/$1"-*.apk | head -1)
  echo "✅ 产物：$apk"
  echo "   装到手机：tools/wt.sh install $1"
}

cmd_install() {
  need_name "${1:-}"
  local apk
  apk=$(build_tree "$1" | tail -1)
  [ -f "$apk" ] || die "没有产物：$apk"
  echo "装到手机：$apk"
  OMNICAM_TREE="$1" "$ROOT/tools/phone.sh" run --mode camera --purpose "装 $1 APK" -- install-stop "$apk"
  echo "✅ 已装 $1（相机已停，重开相机生效）"
}

cmd_sync() {
  need_name "${1:-}"
  local path
  path="$(wt_path "$1")"
  exists "$1" || die "没有这个工作树：$path"
  local dirty
  dirty=$(git -C "$path" status --porcelain | wc -l)
  if [ "$dirty" -gt 0 ]; then
    die "工作树 $1 还有 $dirty 个未提交改动，先提交再 sync"
  fi
  git -C "$path" merge "$BASE_BRANCH" --no-edit
  echo "✅ $1 已合入 $BASE_BRANCH 的最新提交"
}

cmd_merge() {
  need_name "${1:-}"
  local path branch dirty
  path="$(wt_path "$1")"
  branch="$(wt_branch "$1")"
  exists "$1" || die "没有这个工作树：$path"
  dirty=$(git -C "$path" status --porcelain | wc -l)
  [ "$dirty" -eq 0 ] || die "工作树 $1 还有 $dirty 个未提交改动，先提交再 merge"
  dirty=$(git -C "$ROOT" status --porcelain | wc -l)
  [ "$dirty" -eq 0 ] || die "主树还有 $dirty 个未提交改动；先提交或收进分支，否则合并不安全"
  git -C "$ROOT" checkout "$BASE_BRANCH"
  git -C "$ROOT" merge --no-ff "$branch" --no-edit
  echo "✅ $branch 已合回 $BASE_BRANCH"
  echo "   要装合并版：tools/phone.sh acquire --mode camera ... 然后从主树 build/install"
}

cmd_remove() {
  need_name "${1:-}"
  local path
  path="$(wt_path "$1")"
  exists "$1" || die "没有这个工作树：$path"
  local dirty
  dirty=$(git -C "$path" status --porcelain | wc -l)
  if [ "$dirty" -gt 0 ]; then
    die "工作树 $1 还有 $dirty 个未提交改动；先提交（分支 $(wt_branch "$1") 会保留）"
  fi
  git -C "$ROOT" worktree remove "$path"
  echo "✅ 已删工作树 $1（分支 $(wt_branch "$1") 仍保留）"
}

cmd_doctor() {
  echo "仓库：$ROOT"
  echo "HEAD：$(git -C "$ROOT" rev-parse --short HEAD) $(git -C "$ROOT" log -1 --format=%s)"
  echo
  local miss total
  miss="$(preflight_untracked)"
  total=$(printf '%s' "$miss" | grep -c . || true)
  if [ "$total" -eq 0 ]; then
    echo "✅ 没有未跟踪的源码文件；工作树从 HEAD 起应该能编译。"
  else
    echo "⚠️ 有 $total 个未跟踪源码没进 git："
    printf '%s\n' "$miss" | head -20 | sed 's/^/   /'
    echo
    echo "   其中如果有主代码（lafa-port/ 下）引用了却没提交的类，任何新工作树都会编译失败。"
    echo "   处理：在**主树**里把这些文件提交（只 add 自己的），然后 tools/wt.sh sync <名字>。"
  fi
  echo
  echo "工作树："
  git -C "$ROOT" worktree list | sed 's/^/   /'
}

case "${1:-list}" in
  add) shift; cmd_add "$@" ;;
  list|status) shift; cmd_list "$@" ;;
  build) shift; cmd_build "$@" ;;
  install) shift; cmd_install "$@" ;;
  sync) shift; cmd_sync "$@" ;;
  merge) shift; cmd_merge "$@" ;;
  remove|rm) shift; cmd_remove "$@" ;;
  doctor) shift; cmd_doctor "$@" ;;
  help|-h|--help) usage ;;
  *) echo "未知命令：$1" >&2; usage; exit 2 ;;
esac
