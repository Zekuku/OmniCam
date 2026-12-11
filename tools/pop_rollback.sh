#!/usr/bin/env bash
# 旧 POP 回滚含 umount、递归删除和清日志，不能作为 AI 的通用回滚入口。
set -u
echo "DEVICE_GUARD_DISABLED_LEGACY: 此旧脚本会 umount、删除相机数据库并递归删除目录，已停用。" >&2
echo "请改用当前 HANDOFF 中经评审的固定模块恢复流程；不要恢复此脚本的 root shell。" >&2
exit 126
