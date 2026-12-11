#!/usr/bin/env bash
# ============================================================
# 一键存档
# 用法：  ./save.sh                → 存档，备注自动写成"存档 2026-11-06 16:30"
#         ./save.sh "修好流光边缘"  → 存档，备注用你给的话
# 作用：把这个文件夹当前所有改动，拍成一张新的 Git 快照。
#       被 .gitignore 排除的大文件（照片、APK、编译缓存）不会进去。
# ============================================================
set -e
cd "$(dirname "$0")"

msg="${1:-存档 $(date '+%Y-%m-%d %H:%M')}"

git add -A

if git diff --cached --quiet; then
    echo "没有新改动，不用存档。"
    exit 0
fi

git commit -q -m "$msg"
echo "✅ 已存档：$msg"
echo
echo "最近 5 次存档："
git log --oneline -5
