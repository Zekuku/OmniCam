#!/usr/bin/env python3
"""Change OmniCam module-app settings without opening the settings UI.

The settings app (local.zk.camera) stores every switch in the LSPosed
SharedPreferences mirror. This tool reads that XML, changes one validated
key, writes it back in place (same inode, owner and mode), and applies the
same side effects the app applies:
  * force-stop the camera;
  * for hasselblad_hp / xpan_mode: set/remove the module config flag and
    wait for the daemon receipt before saving the preference;
  * for pop_mode: use the module's toggle-pop.sh entry;
  * for master_mode_unlock: run master_x10.sh apply afterwards.

Usage (through phone.sh so it holds the camera lease):
  tools/phone.sh setting --list [--grep TEXT]
  tools/phone.sh setting --get KEY
  tools/phone.sh setting KEY VALUE [--dry-run]
"""
from __future__ import annotations

import re
import secrets
import subprocess
import sys
import time
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
PHONE = ROOT / "tools" / "phone.sh"
SETTINGS_JAVA = ROOT / "lafa-port/app/src/main/java/local/jiege/settings/ModuleSettings.java"
MODULE_CONFIG = "/data/adb/modules/lafa_look/config"
MODULE_APP = "local.zk.camera"
TOGGLE_POP = "/data/adb/modules/lafa_look/bin/toggle-pop.sh"
MASTER_X10 = "/data/adb/modules/lafa_look/bin/master_x10.sh"
APEXDATA_ROOT = "/data/misc/apexdata"
FALLBACK_MIRROR = "/data/user/0/local.zk.camera/shared_prefs/module_settings.xml"
UUID_RE = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

FLAG_KEYS = {
    "hasselblad_hp": ("hp", "hp_applied"),
    "xpan_mode": ("xpan", "xpan_applied"),
}
POP_KEY = "pop_mode"
MASTER_KEY = "master_mode_unlock"

# Same ranges the settings UI exposes (SettingsActivity/PhotoSection/XpanLimitSettings).
INT_RANGES = {
    "hp_gate_gain": (40, 160),
    "hp_gate_lux_main": (300, 5000),
    "hp_gate_lux_tele": (320, 5000),
    "hp_gate_iso_main": (2000, 20000),
    "hp_gate_iso_tele": (3200, 20000),
    "xpan_limit_iso": (400, 12800),
    "xpan_limit_lux": (100, 1200),
    "xpan_limit_night": (100, 1200),
    "xpan_limit_drc": (5, 80),
    "unlock_25mp_iso": (2000, 12800),
    "unlock_25mp_shutter": (67, 1000),
    "shutter_sound": (0, 3),
    "shutter_volume": (0, 100),
    "filter_panel_trigger": (0, 2),
    "hp_live_color_mode": (0, 1),
    "natural_soften": (0, 100),
}


def fail(message: str, code: int = 1) -> int:
    print(f"module-setting: {message}", file=sys.stderr)
    return code


def load_registry(source: str | None = None) -> dict[str, str]:
    """Parse ModuleSettings.java so the key list and types stay single-sourced."""
    text = source if source is not None else SETTINGS_JAVA.read_text(encoding="utf-8")
    consts = dict(re.findall(r'public static final String (\w+) = "([^"]+)"', text))

    def section(start: str, end: str | None) -> str:
        a = text.index(start)
        b = text.index(end) if end else len(text)
        return text[a:b]

    strings = re.findall(
        r"([A-Z][A-Z0-9_]+)\.equals\(key\)",
        section("public static String defaultString", "public static int defaultInt"),
    )
    ints = re.findall(
        r"([A-Z][A-Z0-9_]+)\.equals\(key\)",
        section("public static int defaultInt", "public static boolean defaultValue"),
    )
    bools = re.findall(
        r"case\s+([A-Z][A-Z0-9_]+):",
        section("public static boolean defaultValue", None),
    )
    out: dict[str, str] = {}
    for names, kind in ((strings, "string"), (ints, "int"), (bools, "boolean")):
        for name in names:
            key = consts.get(name)
            if not key:
                raise ValueError(f"ModuleSettings 常量不存在：{name}")
            if key in out:
                raise ValueError(f"ModuleSettings key 重复：{key}")
            out[key] = kind
    return out


def parse_bool(raw: str) -> str | None:
    v = raw.strip().lower()
    if v in {"true", "on", "1", "yes"}:
        return "true"
    if v in {"false", "off", "0", "no"}:
        return "false"
    return None


def parse_value(kind: str, raw: str, key: str) -> str:
    if kind == "boolean":
        parsed = parse_bool(raw)
        if parsed is None:
            raise ValueError(f"{key} 是开关，只接受 true/false（或 on/off、1/0）")
        return parsed
    if kind == "int":
        try:
            value = int(raw, 10)
        except ValueError:
            raise ValueError(f"{key} 是整数，收到 {raw!r}") from None
        bounds = INT_RANGES.get(key)
        if bounds is None:
            raise ValueError(f"{key} 没有登记整数范围，拒绝写入")
        lo, hi = bounds
        if not lo <= value <= hi:
            raise ValueError(f"{key} 范围是 {lo}..{hi}，收到 {value}")
        return str(value)
    if kind == "string":
        return raw
    raise ValueError(f"未知类型：{kind}")


def read_values(root: ET.Element) -> dict[str, tuple[str, str]]:
    values: dict[str, tuple[str, str]] = {}
    for child in list(root):
        key = child.get("name")
        if not key:
            continue
        if child.tag in {"boolean", "int"}:
            values[key] = (child.tag, child.get("value", ""))
        elif child.tag == "string":
            values[key] = ("string", child.text or "")
        else:
            values[key] = (child.tag, child.get("value", child.text or ""))
    return values


def update_xml(xml_text: str, key: str, kind: str, value: str) -> str:
    root = ET.fromstring(xml_text)
    if root.tag != "map":
        raise ValueError("设置文件根节点不是 <map>")
    expected_tag = {"boolean": "boolean", "int": "int", "string": "string"}[kind]
    found = None
    for child in list(root):
        if child.get("name") == key:
            found = child
            break
    if found is not None:
        if found.tag != expected_tag:
            raise ValueError(f"{key} 现有类型是 {found.tag}，与 ModuleSettings 的 {kind} 不一致")
        if kind == "string":
            found.text = value
            found.attrib.pop("value", None)
        else:
            found.set("value", value)
            found.text = None
    else:
        element = ET.Element(expected_tag)
        element.set("name", key)
        if expected_tag == "string":
            element.text = value
        else:
            element.set("value", value)
        root.append(element)
    ET.indent(root, space="    ")
    body = ET.tostring(root, encoding="unicode")
    return "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n" + body + "\n"


def run_phone(args: list[str], *, check: bool = False, binary: bool = False, timeout: int = 90):
    try:
        completed = subprocess.run(
            [str(PHONE), *args],
            capture_output=True,
            text=not binary,
            timeout=timeout,
        )
    except subprocess.TimeoutExpired:
        raise RuntimeError(f"手机命令超时：tools/phone.sh {' '.join(args)}")
    if binary:
        if check and completed.returncode != 0:
            raise RuntimeError(
                "手机命令失败：" + (completed.stderr or b"").decode("utf-8", "replace").strip()
            )
        return completed
    if check and completed.returncode != 0:
        out = (completed.stdout + completed.stderr).strip()
        raise RuntimeError(f"手机命令失败（{completed.returncode}）：{out}")
    return completed


def find_mirror() -> str:
    out = run_phone(["adb", "shell", "su", "-c", f"ls {APEXDATA_ROOT}"], check=True).stdout
    candidates = []
    for line in out.splitlines():
        name = line.strip()
        if not UUID_RE.fullmatch(name):
            continue
        path = f"{APEXDATA_ROOT}/{name}/prefs/local.zk.camera/module_settings.xml"
        check = run_phone(["adb", "shell", "su", "-c", f"ls {path}"])
        if check.returncode == 0 and "module_settings.xml" in check.stdout:
            candidates.append(path)
    if len(candidates) == 1:
        return candidates[0]
    if len(candidates) > 1:
        raise RuntimeError("找到多份模块设置镜像，无法确定目标：\n" + "\n".join(candidates))
    # LSPosed not installed / not active: fall back to the app's own prefs file.
    check = run_phone(["adb", "shell", "su", "-c", f"ls {FALLBACK_MIRROR}"])
    if check.returncode == 0 and "module_settings.xml" in check.stdout:
        return FALLBACK_MIRROR
    raise RuntimeError("找不到模块设置文件（LSPosed 镜像和 shared_prefs 都没有）")


def read_mirror(path: str) -> bytes:
    res = run_phone(["adb", "exec-out", "su", "-c", f"cat {path}"], binary=True)
    if res.returncode != 0 or not res.stdout:
        err = (res.stderr or b"").decode("utf-8", "replace").strip()
        raise RuntimeError(f"读取设置文件失败：{err or '空文件'}")
    return res.stdout


def write_mirror(path: str, content: bytes) -> None:
    token = secrets.token_hex(6)
    remote_tmp = f"/data/local/tmp/omnicam_module_settings_{token}.xml"
    local_tmp = Path(f"/tmp/omnicam_module_settings_{token}.xml")
    try:
        local_tmp.write_bytes(content)
        run_phone(["adb", "push", str(local_tmp), remote_tmp], check=True)
        res = run_phone(["module-prefs-replace", path, remote_tmp])
        if res.returncode != 0:
            raise RuntimeError("写入设置文件失败：" + (res.stderr or res.stdout).strip())
    finally:
        local_tmp.unlink(missing_ok=True)
        run_phone(["adb", "shell", "rm", "-f", remote_tmp])


def flag_exists(name: str) -> bool:
    path = f"{MODULE_CONFIG}/{name}"
    res = run_phone(["adb", "shell", "su", "-c", f"ls {path}"])
    return res.returncode == 0 and path in res.stdout


def read_receipt(name: str) -> str:
    path = f"{MODULE_CONFIG}/{name}"
    res = run_phone(["adb", "shell", "su", "-c", f"cat {path}"])
    if res.returncode != 0:
        return ""
    return res.stdout.strip()


def state_word(on: bool) -> str:
    return "on" if on else "off"


def wait_receipt(name: str, wanted: str, timeout: float = 25.0) -> bool:
    deadline = time.monotonic() + timeout
    while True:
        current = read_receipt(name)
        if current == wanted:
            return True
        if current == f"failed-{wanted}":
            return False
        if time.monotonic() >= deadline:
            return False
        time.sleep(0.2)


def set_flag(name: str, on: bool) -> None:
    res = run_phone(["module-flag", name, "on" if on else "off"])
    if res.returncode != 0:
        raise RuntimeError(f"设置模块开关 {name} 失败：" + (res.stderr or res.stdout).strip())


def verify_written(path: str, key: str, wanted: str) -> None:
    content = read_mirror(path)
    values = read_values(ET.fromstring(content))
    actual = values.get(key)
    if actual is None or actual[1] != wanted:
        raise RuntimeError(f"回读校验失败：{key} 期望 {wanted}，实际 {actual}")


def apply_flag_setting(
    key: str, wanted: str, path: str, xml_text: str, old_value: str | None, registry: dict[str, str]
) -> int:
    flag, receipt = FLAG_KEYS[key]
    want_on = wanted == "true"
    want_word = state_word(want_on)
    previous = flag_exists(flag)
    previous_word = state_word(previous)
    if previous != want_on:
        # Match SettingsStore.applyModuleFlag: if the old receipt still says the
        # state we are leaving (or its failure), wait for the daemon to notice the
        # old flag before toggling; otherwise a stale receipt could make the next
        # wait return success without any migration happening.
        stale = read_receipt(receipt)
        if stale in {want_word, f"failed-{want_word}"}:
            if not wait_receipt(receipt, previous_word, timeout=10.0):
                return fail(f"{key}: 模块还在处理上一次状态 {stale}，未切换开关")
    try:
        set_flag(flag, want_on)
        if not wait_receipt(receipt, want_word):
            raise RuntimeError(
                f"{key}: 模块回执未变成 {want_word}（查看 {MODULE_CONFIG}/{receipt}）"
            )
    except Exception as exc:
        try:
            set_flag(flag, previous)
        except Exception:
            pass
        return fail(str(exc))
    if old_value == wanted:
        print(f"{key} 已是 {wanted}（模块开关 {flag} 一致）")
        return 0
    try:
        new_text = update_xml(xml_text, key, registry[key], wanted)
        write_mirror(path, new_text.encode("utf-8"))
        verify_written(path, key, wanted)
    except Exception as exc:
        try:
            write_mirror(path, xml_text.encode("utf-8"))
        except Exception:
            pass
        try:
            set_flag(flag, previous)
        except Exception:
            pass
        return fail(str(exc))
    print(f"已改 {key}: {old_value or '(未设置)'} → {wanted}；相机已停")
    return 0


def apply_pop_setting(path: str, xml_text: str, old_value: str | None, wanted: str) -> int:
    want_on = wanted == "true"
    want_word = state_word(want_on)
    previous = flag_exists("pop")
    previous_word = state_word(previous)

    def toggle(on: bool):
        return run_phone(
            ["adb", "shell", "su", "-M", "-c", f"sh {TOGGLE_POP} {state_word(on)}"],
            timeout=120,
        )

    def restore() -> bool:
        if previous == want_on:
            return True
        try:
            if toggle(previous).returncode != 0:
                return False
            if not wait_receipt("pop_applied", previous_word, timeout=20.0):
                return False
            return flag_exists("pop") == previous
        except Exception:
            return False

    if previous != want_on:
        res = toggle(want_on)
        if res.returncode != 0:
            restored = restore()
            return fail(
                "toggle-pop.sh 失败："
                + (res.stderr or res.stdout).strip()
                + ("" if restored else "；恢复原 POP 状态失败")
            )
        if not wait_receipt("pop_applied", want_word, timeout=20.0):
            restored = restore()
            return fail(
                f"POP 回执未变成 {want_word}"
                + ("" if restored else "；恢复原 POP 状态失败")
            )
    if old_value == wanted:
        print(f"{POP_KEY} 已是 {wanted}（POP 模块开关一致）")
        return 0
    try:
        new_text = update_xml(xml_text, POP_KEY, "boolean", wanted)
        write_mirror(path, new_text.encode("utf-8"))
        verify_written(path, POP_KEY, wanted)
    except Exception as exc:
        try:
            write_mirror(path, xml_text.encode("utf-8"))
        except Exception:
            pass
        restored = restore()
        return fail(str(exc) + ("" if restored else "；恢复原 POP 状态失败"))
    print(f"已改 {POP_KEY}: {old_value or '(未设置)'} → {wanted}；相机已停")
    return 0


def apply_master_setting(
    path: str, xml_text: str, old_value: str | None, wanted: str, registry: dict[str, str]
) -> int:
    values = read_values(ET.fromstring(xml_text))
    xpan_pref = values.get("xpan_mode", ("boolean", ""))[1] == "true"
    if wanted == "true" and (xpan_pref or flag_exists("xpan")):
        return fail("XPAN 开着时不能开启大师模式（设置页同样禁用）")
    if old_value == wanted:
        print(f"{MASTER_KEY} 已是 {wanted}")
        return 0
    try:
        new_text = update_xml(xml_text, MASTER_KEY, registry[MASTER_KEY], wanted)
        write_mirror(path, new_text.encode("utf-8"))
    except Exception as exc:
        return fail(str(exc))
    res = run_phone(
        ["adb", "shell", "su", "-M", "-c", f"sh {MASTER_X10} apply"], timeout=120
    )
    if res.returncode != 0:
        try:
            write_mirror(path, xml_text.encode("utf-8"))
            run_phone(
                ["adb", "shell", "su", "-M", "-c", f"sh {MASTER_X10} apply"], timeout=120
            )
        except Exception:
            pass
        return fail("master_x10.sh apply 失败，已回退设置：" + (res.stderr or res.stdout).strip())
    try:
        verify_written(path, MASTER_KEY, wanted)
    except Exception as exc:
        try:
            write_mirror(path, xml_text.encode("utf-8"))
            run_phone(
                ["adb", "shell", "su", "-M", "-c", f"sh {MASTER_X10} apply"], timeout=120
            )
        except Exception:
            pass
        return fail(str(exc))
    print(f"已改 {MASTER_KEY}: {old_value or '(未设置)'} → {wanted}；已运行 master_x10.sh apply")
    return 0


def list_settings(registry: dict[str, str], grep: str | None) -> int:
    path = find_mirror()
    values = read_values(ET.fromstring(read_mirror(path)))
    print(f"# {path}")
    print("KEY\tTYPE\tVALUE\tNOTE")
    for key in sorted(registry):
        if grep and grep.lower() not in key.lower():
            continue
        kind = registry[key]
        current = values[key][1] if key in values else "(未设置)"
        note = ""
        if key in FLAG_KEYS:
            note = f"flag={FLAG_KEYS[key][0]}"
        elif key == POP_KEY:
            note = "toggle-pop.sh"
        elif key == MASTER_KEY:
            note = "master_x10.sh apply"
        print(f"{key}\t{kind}\t{current}\t{note}")
    return 0


def get_setting(registry: dict[str, str], key: str) -> int:
    if key not in registry:
        return fail(f"未知设置 key：{key}（用 --list 查看）", 2)
    path = find_mirror()
    values = read_values(ET.fromstring(read_mirror(path)))
    if key not in values:
        print(f"{key}\t{registry[key]}\t(未设置)")
    else:
        print(f"{key}\t{values[key][0]}\t{values[key][1]}")
    return 0


def set_setting(registry: dict[str, str], key: str, raw_value: str, dry_run: bool) -> int:
    if key not in registry:
        return fail(f"未知设置 key：{key}（用 --list 查看）", 2)
    kind = registry[key]
    try:
        wanted = parse_value(kind, raw_value, key)
    except ValueError as exc:
        return fail(str(exc), 2)
    path = find_mirror()
    if not path.startswith(APEXDATA_ROOT + "/"):
        return fail("LSPosed 镜像不存在（只剩 shared_prefs 回退文件），不能安全写入；先确认 LSPosed 已激活")
    original = read_mirror(path)
    xml_text = original.decode("utf-8")
    values = read_values(ET.fromstring(xml_text))
    old_value = values[key][1] if key in values else None
    if dry_run:
        print(f"[dry-run] {key}: {old_value or '(未设置)'} → {wanted}（{kind}，{path}）")
        return 0
    if key in FLAG_KEYS:
        return apply_flag_setting(key, wanted, path, xml_text, old_value, registry)
    if key == POP_KEY:
        return apply_pop_setting(path, xml_text, old_value, wanted)
    if key == MASTER_KEY:
        return apply_master_setting(path, xml_text, old_value, wanted, registry)
    if old_value == wanted:
        print(f"{key} 已是 {wanted}")
        return 0
    backup = Path(f"/tmp/omnicam_module_settings_backup_{key}_{int(time.time())}.xml")
    backup.write_bytes(original)
    try:
        new_text = update_xml(xml_text, key, kind, wanted)
        write_mirror(path, new_text.encode("utf-8"))
        verify_written(path, key, wanted)
    except Exception as exc:
        try:
            write_mirror(path, original)
        except Exception:
            pass
        return fail(str(exc))
    print(f"已改 {key}: {old_value or '(未设置)'} → {wanted}；相机已停")
    print(f"备份：{backup}")
    return 0


def main(argv: list[str]) -> int:
    if not argv or argv[0] in {"-h", "--help"}:
        print(__doc__)
        return 0
    registry = load_registry()
    if argv[0] == "--list":
        grep = None
        rest = argv[1:]
        if rest:
            if len(rest) == 2 and rest[0] == "--grep":
                grep = rest[1]
            else:
                return fail("用法：tools/phone.sh setting --list [--grep TEXT]", 2)
        return list_settings(registry, grep)
    if argv[0] == "--get":
        if len(argv) != 2:
            return fail("用法：tools/phone.sh setting --get KEY", 2)
        return get_setting(registry, argv[1])
    dry_run = bool(argv) and argv[-1] == "--dry-run"
    args = argv[:-1] if dry_run else argv
    if len(args) != 2:
        return fail("用法：tools/phone.sh setting KEY VALUE [--dry-run]", 2)
    return set_setting(registry, args[0], args[1], dry_run)


if __name__ == "__main__":
    try:
        raise SystemExit(main(sys.argv[1:]))
    except Exception as exc:
        raise SystemExit(fail(str(exc)))
