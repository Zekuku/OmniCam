#!/usr/bin/env bash
# 旧 POP 流光测试绕过租约并拼接远端 shell，先停用，待拆成结构化操作后恢复。
set -u
echo "DEVICE_GUARD_DISABLED_LEGACY: 此旧测试绕过租约并拼接远端 shell，已停用。" >&2
echo "请用 tools/phone.sh 的 acquire/ui/shot/结构化 input 分步执行。" >&2
exit 126
