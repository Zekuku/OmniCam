#!/usr/bin/env python3
"""静态检查：host 侧工具不允许绕过 device_gateway/phone.sh 直接接触设备。

扫描 tools/ 全部子目录。Python 侧重点：
  - subprocess 的第一个命令是 adb/adb.exe（容器列表或单字符串）
  - shell=True / shell=1 / shell=<变量>（只允许字面 False）
  - os.popen、os.system、asyncio.create_subprocess_shell、getoutput/getstatusoutput
  - 裸 ADB 路径常量、名字以 _ADB 结尾的路径变量

Shell 侧重点：命令位置的裸 adb/adb.exe/fastboot。\"$PHONE\" adb ... 与
tools/phone.sh adb ... 是合法统一入口，不能误伤；case 标签 adb) 也不算命令。
"""
from __future__ import annotations

import ast
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
TOOLS = ROOT / "tools"
WHITELIST = {(TOOLS / "device_gateway.py").resolve()}
RAW_ADB_PATH = re.compile(r"/mnt/c/[^\s'\"]*adb\.exe")
ADB_ASSIGN = re.compile(r"(?i)(?:^|[^A-Za-z0-9_])(?:[A-Za-z_][A-Za-z0-9_]*_)?ADB(?:_[A-Za-z0-9_]+)?=")
ADB_VAR = re.compile(r"(?i)\$\{?ADB(?:_[A-Za-z0-9_]+)?\b")
ADB_NAME = re.compile(r"(?i)^(?:ADB|[A-Za-z0-9_]+_ADB)(?:_[A-Za-z0-9_]+)*$")
SHELL_COMMAND = re.compile(
    r"(?:^|[;&|()]|\$\()\s*"
    r"(?:(?:sudo|command|exec|env|if|then|elif|else|while|until|do|time|!)\s+)*"
    r"(adb(?:\.exe)?|fastboot)(?![A-Za-z0-9_.-])"
)
CASE_LABEL = re.compile(r"^\s*(?:adb(?:\.exe)?|fastboot)\s*[)|]")
FUNC_DEF = re.compile(r"^\s*(?:adb(?:\.exe)?|fastboot)\s*\(\)")
SUBPROCS = {"run", "Popen", "call", "check_call", "check_output"}
SHELL_ATTRS = {("os", "popen"), ("os", "system"), ("asyncio", "create_subprocess_shell")}
SHELL_NAMES = {"getoutput", "getstatusoutput"}


def _call_name(node: ast.Call) -> str:
    function = node.func
    if isinstance(function, ast.Attribute):
        return function.attr
    return getattr(function, "id", "")


def _attr_base(node: ast.Call) -> str:
    function = node.func
    if isinstance(function, ast.Attribute) and isinstance(function.value, ast.Name):
        return function.value.id
    return ""


def _first_literals(node: ast.Call) -> list[str]:
    candidates = list(node.args)
    for keyword in node.keywords:
        if keyword.arg in {"args", "executable"}:
            candidates.append(keyword.value)
    values: list[str] = []
    for first in candidates:
        if isinstance(first, (ast.List, ast.Tuple)):
            if not first.elts:
                continue
            first = first.elts[0]
        if isinstance(first, ast.Constant) and isinstance(first.value, str):
            values.append(first.value)
    return values


def _is_adb_program(value: str | None) -> bool:
    if not value:
        return False
    text = value.strip().replace("\\", "/")
    first = text.split()[0] if text.split() else ""
    base = first.rsplit("/", 1)[-1].lower()
    return base in {"adb", "adb.exe"}


def _shell_keyword_violation(node: ast.Call) -> str | None:
    for keyword in node.keywords:
        if keyword.arg != "shell":
            continue
        if isinstance(keyword.value, ast.Constant) and keyword.value.value is False:
            continue
        return "subprocess shell= is not literal False"
    return None


def python_violations(path: Path) -> list[str]:
    source = path.read_text(encoding="utf-8")
    try:
        tree = ast.parse(source)
    except SyntaxError as exc:
        return [f"{path.relative_to(ROOT)}:{exc.lineno} syntax error: {exc.msg}"]
    found: list[str] = []
    for node in ast.walk(tree):
        if isinstance(node, ast.Constant) and isinstance(node.value, str) \
                and RAW_ADB_PATH.search(node.value):
            found.append(f"{path.relative_to(ROOT)}:{node.lineno} raw ADB path constant")
        if isinstance(node, ast.Assign):
            names = [x.id for x in node.targets if isinstance(x, ast.Name)]
            if any(ADB_NAME.match(name) for name in names) and isinstance(node.value, ast.Constant) \
                    and isinstance(node.value.value, str):
                found.append(f"{path.relative_to(ROOT)}:{node.lineno} ADB path variable")
        if not isinstance(node, ast.Call):
            continue
        name = _call_name(node)
        if name in SUBPROCS:
            if any(_is_adb_program(value) for value in _first_literals(node)):
                found.append(f"{path.relative_to(ROOT)}:{node.lineno} subprocess launches adb directly")
            shell_problem = _shell_keyword_violation(node)
            if shell_problem:
                found.append(f"{path.relative_to(ROOT)}:{node.lineno} {shell_problem}")
        if (name, _attr_base(node)) in SHELL_ATTRS or name in {"popen", "create_subprocess_shell"}:
            found.append(f"{path.relative_to(ROOT)}:{node.lineno} {name}() shell entry")
        if name in SHELL_NAMES:
            found.append(f"{path.relative_to(ROOT)}:{node.lineno} {name}() shell entry")
        if name in {"system", "eval", "exec"}:
            found.append(f"{path.relative_to(ROOT)}:{node.lineno} {name}()")
    return found


def shell_violations(path: Path) -> list[str]:
    found: list[str] = []
    for line_number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        if CASE_LABEL.match(line) or FUNC_DEF.match(line):
            continue
        if ADB_ASSIGN.search(line) or ADB_VAR.search(line):
            found.append(f"{path.relative_to(ROOT)}:{line_number} direct ADB variable")
            continue
        if SHELL_COMMAND.search(line):
            found.append(f"{path.relative_to(ROOT)}:{line_number} bare adb/fastboot command")
    return found


def iter_files(suffix: str):
    for path in sorted(TOOLS.rglob(f"*{suffix}")):
        if "__pycache__" in path.parts:
            continue
        if path.resolve() in WHITELIST:
            continue
        yield path


def main() -> int:
    violations: list[str] = []
    for path in iter_files(".py"):
        violations.extend(python_violations(path))
    for path in iter_files(".sh"):
        violations.extend(shell_violations(path))
    phone = TOOLS / "phone.sh"
    phone_text = phone.read_text(encoding="utf-8")
    if ADB_ASSIGN.search(phone_text) or ADB_VAR.search(phone_text) or 'exec "$@"' in phone_text:
        violations.append("tools/phone.sh still exposes an arbitrary device/host entry")
    if violations:
        print("DEVICE_BYPASS_FOUND:")
        for item in violations:
            print("  " + item)
        return 1
    print("device bypass scan: clean")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
