#!/usr/bin/env python3
"""POP M4.8 host-only tests: dedicated switch path, module lock order, failure rollback.

Run: python3 tools/pop_m48_test.py
"""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODULE = ROOT / "module/lafa_look"
TOGGLE = MODULE / "bin/toggle-pop.sh"
STORE = ROOT / "lafa-port/app/src/main/kotlin/local/jiege/ui/SettingsStore.kt"
ACTIVITY = ROOT / "lafa-port/app/src/main/kotlin/local/jiege/ui/SettingsActivity.kt"
DIAG = ROOT / "lafa-port/app/src/main/kotlin/local/jiege/ui/Diagnostics.kt"
SETTINGS_JAVA = ROOT / "lafa-port/app/src/main/java/local/jiege/settings/ModuleSettings.java"
UI_DIR = ACTIVITY.parent
HOOK = ROOT / "lafa-port/app/src/main/java/local/jiege/hook"


def ui_text() -> str:
    """All settings-UI Kotlin sources: the 拍摄 tab has already moved files once (ShootTab.kt)."""
    return "\n".join(path.read_text(encoding="utf-8") for path in sorted(UI_DIR.glob("*.kt")))


def pop_block() -> str:
    """The POP switch's own source, wherever the 拍摄 tab currently lives."""
    for path in sorted(UI_DIR.glob("*.kt")):
        text = path.read_text(encoding="utf-8")
        start = text.find('item(key = "pop")')
        if start < 0:
            continue
        end = text.find('item(key = "video")', start)
        return text[start:end if end > 0 else len(text)]
    raise AssertionError('找不到 POP 卡片（item(key = "pop")）')


class PopM48Test(unittest.TestCase):
    """M4.8：开关只走 toggle-pop.sh；先拿锁再写 flag；失败回滚；App 只在回执确认后写偏好。"""

    def setUp(self):
        fixture = tempfile.TemporaryDirectory(prefix="omnicam-m48-")
        self.addCleanup(fixture.cleanup)
        self.root = Path(fixture.name)
        self.module = self.root / "module"
        self.bin = self.module / "bin"
        self.config = self.module / "config"
        self.pop = self.root / "pop"
        self.camera = self.root / "camera"
        self.odm = self.root / "odm/etc/camera"
        for path in (self.bin, self.config, self.pop, self.camera, self.odm / "config",
                     self.odm / "basictone", self.odm / "filters_lut"):
            path.mkdir(parents=True, exist_ok=True)
        self.mountinfo = self.root / "mountinfo"
        self.mountinfo.write_text("")
        self.calls = self.root / "calls"
        self.calls.write_text("")
        (self.module / "module.prop").write_text("id=lafa_look\n")
        self.stage_toggle()
        self.stage_lifecycle()

    def env(self, **extra):
        merged = dict(os.environ)
        merged.update(OMNICAM_MODDIR=str(self.module), OMNICAM_CAMERA_DATA=str(self.camera),
                      OMNICAM_MOUNTINFO=str(self.mountinfo), CALLS=str(self.calls))
        merged.update(extra)
        return merged

    def stage_toggle(self):
        text = TOGGLE.read_text()
        for old, new in (
            ("/odm/etc/camera/", str(self.odm) + "/"),
            ("/odm/lib64/", str(self.root / "odm/lib64") + "/"),
            ("/data/user/0/com.oplus.camera", str(self.camera)),
            ("/data/adb/modules/lafa_look", str(self.module)),
            ("/data/adb/pop", str(self.pop)),
        ):
            text = text.replace(old, new)
        path = self.bin / "toggle-pop.sh"
        path.write_text(text)
        path.chmod(0o755)
        parsed = subprocess.run(["/bin/sh", "-n", str(path)], text=True, capture_output=True)
        self.assertEqual(parsed.returncode, 0, parsed.stderr)

    def stage_lifecycle(self, fail_lock=False):
        if fail_lock:
            body = "lock_module() { return 1; }"
        else:
            body = ("lock_module() { if [ -f \"$OMNICAM_MODDIR/config/pop\" ]; then "
                    "echo 'lock flag=yes' >> \"$CALLS\"; else echo 'lock flag=no' >> \"$CALLS\"; fi; return 0; }")
        path = self.bin / "lifecycle.sh"
        path.write_text("#!/bin/sh\n" + body + "\nunlock_module() { :; }\n")
        path.chmod(0o755)

    def stub_pop(self, name, rc=0):
        path = self.bin / name
        path.write_text("#!/bin/sh\n"
                        "if [ -f \"$OMNICAM_MODDIR/config/pop\" ]; then f=yes; else f=no; fi\n"
                        "echo \"%s $* flag=$f\" >> \"$CALLS\"\n"
                        "exit %d\n" % (name, rc))
        path.chmod(0o755)

    def run_toggle(self, *args, **extra):
        return subprocess.run(["/bin/sh", str(self.bin / "toggle-pop.sh"), *args],
                              env=self.env(**extra), cwd=str(self.root), text=True,
                              capture_output=True, timeout=30)

    def call_lines(self):
        return self.calls.read_text().splitlines()

    # ---- lock order and child contract -----------------------------------------------------

    def test_toggle_on_locks_before_writing_flag_and_uses_locked_child(self):
        self.stub_pop("pop_on.sh", 0)
        result = self.run_toggle("on")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((self.config / "pop").exists(), "成功 on 后期望 flag 在")
        self.assertTrue((self.pop / "enable").exists(), "成功 on 后 enable 标记在")
        lines = self.call_lines()
        self.assertEqual(lines[0], "lock flag=no", "必须先拿锁（此时还没有 flag）再写 flag")
        self.assertEqual(lines[1], "pop_on.sh --locked flag=yes", "子脚本必须 --locked 且看到 flag")

    def test_toggle_off_locks_first_and_removes_enable_before_child(self):
        (self.config / "pop").write_text("on\n")
        (self.pop / "enable").write_text("on\n")
        self.stub_pop("pop_off.sh", 0)
        result = self.run_toggle("off")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse((self.config / "pop").exists())
        self.assertFalse((self.pop / "enable").exists())
        lines = self.call_lines()
        self.assertEqual(lines[0], "lock flag=yes")
        self.assertEqual(lines[1], "pop_off.sh --locked flag=no")

    # ---- failure paths ---------------------------------------------------------------------

    def test_toggle_on_failure_removes_flag_and_enable(self):
        (self.pop / "enable").write_text("on\n")
        self.stub_pop("pop_on.sh", 1)
        result = self.run_toggle("on")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.config / "pop").exists(), "on 失败不得留下期望 flag")
        self.assertFalse((self.pop / "enable").exists())

    def test_toggle_off_failure_restores_flag_and_enable(self):
        (self.config / "pop").write_text("on\n")
        (self.pop / "enable").write_text("on\n")
        self.stub_pop("pop_off.sh", 1)
        result = self.run_toggle("off")
        self.assertNotEqual(result.returncode, 0)
        self.assertTrue((self.config / "pop").exists(), "off 失败必须恢复开启请求")
        self.assertTrue((self.pop / "enable").exists(), "off 失败必须恢复启用标记")
        self.assertEqual(self.call_lines()[0], "lock flag=yes")

    def test_toggle_off_failure_from_off_does_not_restore(self):
        self.stub_pop("pop_off.sh", 1)
        result = self.run_toggle("off")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.config / "pop").exists())
        self.assertFalse((self.pop / "enable").exists())

    def test_toggle_lock_timeout_changes_nothing(self):
        (self.config / "pop").write_text("on\n")
        (self.pop / "enable").write_text("on\n")
        self.stage_lifecycle(fail_lock=True)
        result = self.run_toggle("off")
        self.assertNotEqual(result.returncode, 0)
        self.assertTrue((self.config / "pop").exists(), "拿不到锁时不得删 flag")
        self.assertTrue((self.pop / "enable").exists(), "拿不到锁时不得删 enable")

    def test_toggle_without_lifecycle_fails_before_writing_flag(self):
        (self.bin / "lifecycle.sh").unlink()
        self.stub_pop("pop_on.sh", 0)
        result = self.run_toggle("on")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.config / "pop").exists(), "拿锁前失败不得先写 flag")
        self.assertEqual(self.call_lines(), [], "pop_on 不应被调用")

    def test_toggle_status_is_read_only_and_takes_no_lock(self):
        (self.config / "pop_applied").write_text("on\n")
        result = self.run_toggle("status")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("POP expected=off", result.stdout)
        self.assertIn("applied=on", result.stdout)
        self.assertEqual(self.call_lines(), [], "status 不得拿锁或调用迁移脚本")

    # ---- module unavailable / idempotent on / arm failure -----------------------------------

    def test_toggle_refuses_when_daemon_stop_exists(self):
        (self.config / "daemon_stop").write_text("1\n")
        self.stub_pop("pop_on.sh", 0)
        result = self.run_toggle("on")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.config / "pop").exists(), "模块停用后不得写 flag")
        self.assertEqual([l for l in self.call_lines() if l.startswith("pop_on")], [],
                         "模块停用后不得调用 pop_on")

    def test_toggle_refuses_when_module_disabled(self):
        (self.module / "disable").write_text("\n")
        self.stub_pop("pop_on.sh", 0)
        result = self.run_toggle("on")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.config / "pop").exists())

    def test_toggle_on_already_applied_only_arms_marker_without_migration(self):
        (self.config / "pop").write_text("on\n")
        (self.config / "pop_applied").write_text("on\n")
        self.stub_pop("pop_on.sh", 1)
        result = self.run_toggle("on")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((self.pop / "enable").exists(), "已应用的 on 只需补 enable 标记")
        self.assertEqual([l for l in self.call_lines() if l.startswith("pop_on")], [],
                         "已应用时不得再跑一次 pop_on（重复迁移/停相机）")

    def test_toggle_on_fails_when_enable_cannot_be_armed(self):
        self.pop.chmod(0o555)
        try:
            self.stub_pop("pop_on.sh", 0)
            result = self.run_toggle("on")
            self.assertNotEqual(result.returncode, 0, "enable 写失败不能报成功")
            self.assertFalse((self.pop / "enable").exists())
            self.assertTrue((self.config / "pop").exists())
        finally:
            self.pop.chmod(0o755)

    # ---- static app contract ---------------------------------------------------------------

    def test_app_pop_path_reads_root_state_and_writes_preference_last(self):
        store = STORE.read_text()
        activity = ui_text()
        diag = DIAG.read_text()
        for needle in ("toggle-pop.sh", "POPRC=", "POPFLAG=", "POPARM=", "POPAPPLIED=", "POPDETAIL=",
                       "internal fun refreshPopState", "internal fun changePopMode",
                       "private fun readAndReconcilePop"):
            self.assertIn(needle, store)
        self.assertIn("if (ok) commitPopPreference(enabled)", store,
                      "必须等回执确认成功后才写 pop_mode 偏好")
        self.assertIn("state.flag && state.applied == \"on\" && state.armed", store,
                      "on 成功必须同时验证 flag / applied=on / enable")
        self.assertIn("!state.flag && state.applied == \"off\" && !state.armed", store,
                      "off 成功必须同时验证 flag 消失 / applied=off / enable 消失")
        self.assertNotIn("set(ModuleSettings.POP_MODE", store, "偏好写入不能走会停相机的通用 set()")
        self.assertNotIn("mkdir -p /data/adb/pop", store, "App 不得自己写 enable 标记")
        self.assertNotIn("printf 'on", store, "App 不得自己写 enable 标记")
        self.assertIn("mountNamespace = true", store, "toggle 需要 su -M 全局挂载命名空间")
        self.assertIn("mountNamespace: Boolean = false", diag)
        self.assertIn('listOf("su", "-M", "-c", command)', diag)
        # reconcile 只写偏好、不建 flag、不直接写 enable；缺失标记走加锁的 toggle on 快路径
        body = store[store.index("private fun readAndReconcilePop"):store.index("internal fun changePopMode")]
        self.assertNotIn("config/pop", body, "对齐偏好不得创建或删除期望 flag")
        self.assertNotIn("/data/adb/pop/enable", body, "App 不得自己写 enable 标记")
        self.assertIn("state.flag && state.applied == \"on\" && state.armed && !saved", body)
        self.assertIn("!state.flag && state.applied == \"off\" && !state.armed && saved", body)
        self.assertIn("rootCommand(popToggleCommand(true)", body, "缺 enable 时走 toggle-pop.sh on 快路径")
        self.assertIn("pendingFlags[ModuleSettings.POP_MODE] == true", body)
        self.assertIn("daemon_stop", store, "模块不可用必须包含 daemon_stop（一键还原后）")
        # 刷新与切换共用同一个 POP 执行器，避免并发改偏好
        self.assertIn("internal fun refreshPopState", store)
        self.assertEqual(store.count("popExecutor.execute"), 2,
                         "refreshPopState 与 changePopMode 必须共用 popExecutor")
        # Activity
        self.assertIn("store.changePopMode(want)", activity)
        self.assertIn("store.popPending()", activity)
        self.assertIn("onPopChanged(result.state)", activity)
        self.assertIn('Toast.makeText(context, "正在应用…"', activity, "进行中反馈走 Toast，不改行文案")
        self.assertIn("开启OPPO Reno系列同款的POP模式", activity)
        self.assertIn('const val POP_SUMMARY = "开启OPPO Reno系列同款的POP模式"', activity,
                      "开关说明必须是常量")
        self.assertNotIn("popSummary(", activity, "不得再按状态改开关文案")
        self.assertLess(activity.index("!result.state.readable"), activity.index("!result.state.module"),
                        "Root 不可用必须先于模块不可用提示")
        for banned in ("开发中", "暂不开放", "功能仍未开放", "on ≠ ready"):
            self.assertNotIn(banned, activity)
        block = pop_block()
        self.assertNotIn("enabled = false", block, "总开关不得再置灰")
        self.assertIn("SwitchRow(", block, "POP 行必须用开关行组件")
        self.assertNotIn("key = ModuleSettings.POP_MODE", block, "通用 SettingSwitch 不能用于 POP")
        self.assertIn("enabled = !pending", block)
        self.assertIn("checked = if (pending) requested ?: popOn else popOn", block,
                      "等待期间显示请求的位置，结束后回到实际状态")
        toggle = TOGGLE.read_text()
        self.assertIn("daemon_stop", toggle, "一键还原后 toggle 必须拒绝迁移")
        self.assertIn("module unavailable", toggle)

    def test_pop_default_remains_false(self):
        java = SETTINGS_JAVA.read_text()
        block = java[java.index("public static boolean defaultValue"):]
        block = block[:block.index("return false;")]
        self.assertIn("case POP_MODE:", block, "POP 默认值必须保持 false")

# ---- status.sh config check recognizes every payload variant ---------------------------

    def test_status_recognizes_every_payload_config_variant(self):
        """M4.8 验收发现：POP 关 + XPAN 开时 status.sh 把 master_x10/xpan 变体判成"不是模块的任何一份"，
        主页显示「相机配置表异常」。这里锁住不变量：payload 下任何一份 unit/feature 变体，
        status.sh 的 config 检查都必须认得（否则最后写者一变就会误报）。"""
        status = (MODULE / "bin/status.sh").read_text()
        names = ("camera_unit_config", "camera_unit_feature_config.protobuf")
        variants = sorted(p for p in (MODULE / "payload").rglob("*") if p.is_file() and p.name in names)
        self.assertTrue(variants, "payload 下没有找到 unit/feature 变体")
        missing = []
        for path in variants:
            rel = path.relative_to(MODULE).as_posix()  # payload/...
            if "$MODDIR/" + rel not in status:
                missing.append(rel)
        self.assertEqual(missing, [],
                         "status.sh 的 config 检查不认识这些 payload 变体（最后写者一变就误报「相机配置表异常」）: "
                         + ", ".join(missing))

# ---- optional hooks must not be counted as camera errors ------------------------------

    def test_known_missing_hooks_are_optional(self):
        """这四个钩子硬编码 7.006.120 的旧类名（jjb.x0/gg.p/tq.b1/ql.h），在 424 相机上必然缺席。
        它们只关掉探测/追踪，改成 info 级（optional）后主页不再显示「4 条错误」；其它 guard 仍是 E。"""
        log = (HOOK / "common/Log.java").read_text(encoding="utf-8")
        self.assertIn("public static void optional(String tag, String part, Throwable error)", log)
        self.assertIn("Diagnostics.record(\"I\", line)", log, "optional 必须记 info 级")
        self.assertIn("public static void optionalGuard(", log)
        natural = (HOOK / "natural/NaturalMode.java").read_text(encoding="utf-8")
        trace = (HOOK / "natural/PopTrace.java").read_text(encoding="utf-8")
        for text, part in ((natural, "pop presenter probe"), (natural, "pop filter probe"),
                           (trace, "watermark chain")):
            self.assertIn('optionalGuard(TAG, "%s"' % part, text, part + " 必须走 optionalGuard")
            self.assertNotIn('guard(TAG, "%s"' % part, text.replace("optionalGuard(TAG, \"%s\"" % part, ""),
                             part + " 不得再用会记错误的 guard")
        self.assertIn('Log.optional(TAG, "preview ui tq.b1", missing)', trace)
    def test_toggle_script_parses(self):
        for name in ("toggle-pop.sh", "lifecycle.sh"):
            result = subprocess.run(["/bin/sh", "-n", str(MODULE / "bin" / name)],
                                    text=True, capture_output=True)
            self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == "__main__":
    unittest.main()
