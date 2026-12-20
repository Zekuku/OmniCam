#!/usr/bin/env python3
"""POP M1.2 —— 启用门、逐文件标签、LUT 私有 staging、bind 源与回读（host only）。

配套 docs/pop-m12-handoff-prompt.md §3 的 M1.2-A/B/C：
  A  内部启用标记 /data/adb/pop/enable 决定 pop_mode 偏好能不能恢复 POP；
  C  pop.sh/mslut.sh 只写模块私有 staging、只做逐文件标签、LUT 改写必须能通过相机可见路径回读。

生产脚本先复制到临时 module 再把所有绝对路径改写进临时根，fake 命令记录调用并拒绝根外路径；
测试从不执行仓库里的生产脚本，也不连手机。冻结源 payload/pop_lut/** 只读不写（测试收尾复核哈希）。
"""

import hashlib
import os
import re
import shutil
import struct
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODULE = ROOT / "module/lafa_look"

LUT_SIZE = 14855
MAGIC = b".MS-LUT "


def make_lut(version, flag):
    buf = bytearray(LUT_SIZE)
    buf[0:8] = MAGIC
    struct.pack_into("<I", buf, 8, version)
    struct.pack_into("<I", buf, 12, 17)
    struct.pack_into("<I", buf, 24, flag)
    struct.pack_into("<I", buf, 32, 48)
    struct.pack_into("<I", buf, 40, 48 + 4 * 17)
    struct.pack_into("<I", buf, 44, 0)
    return bytes(buf)


def lut_header(path):
    data = Path(path).read_bytes()
    return struct.unpack_from("<I", data, 8)[0], struct.unpack_from("<I", data, 24)[0]


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


class PopM12Test(unittest.TestCase):
    """M1.2 行为/静态契约：每条对应一个可证伪的改动。"""

    # 允许被有界遍历的两个根集合（docs/pop-m12-handoff-prompt.md §3.C.4）
    VENDOR_ROOTS = {"$BASIC", "$FLUT", "$SEEN", "$MODDIR/meishe_lut"}
    RESTORE_ROOTS = {"$APP/files/pop_port", "$APP/files/odm", "$APP/files/jiege"}
    ALLOWED_ABSOLUTE = {"/system/bin/sh", "/dev/null", "/proc/self/mountinfo"}
    FORBIDDEN_ROOTS = ("/odm", "/data", "/proc", "/sys", "/vendor", "/product", "/system",
                       "/oem", "/mnt", "/storage", "/sdcard")
    ABSOLUTE = re.compile("(?:^|[\\s\"'=<>(])(/[A-Za-z0-9_./+-]+)")

    def setUp(self):
        fixture = tempfile.TemporaryDirectory(prefix="omnicam-m12-")
        self.addCleanup(fixture.cleanup)
        self.root = Path(fixture.name)
        self.module = self.root / "module"
        self.bin = self.module / "bin"
        self.config = self.module / "config"
        self.seen = self.module / "meishe_lut"
        self.payload_lut = self.module / "payload/pop_lut"
        self.pop = self.root / "pop"
        self.odm = self.root / "odm/etc/camera"
        self.ms_target = self.odm / "meishe_lut"
        self.camera = self.root / "camera"
        self.prefs = self.root / "zk/shared_prefs"
        self.stubs = self.root / "stubs"
        self.mountinfo = self.root / "mountinfo"
        self.calls = self.root / "calls"
        self.violations = self.root / "violations"
        for path in (self.bin, self.config, self.seen, self.payload_lut, self.pop,
                     self.stubs, self.odm / "config", self.odm / "basictone/setting",
                     self.odm / "filters_lut", self.root / "odm/lib64", self.camera / "files", self.prefs):
            path.mkdir(parents=True, exist_ok=True)
        (self.odm / "filters_lut/preview.cube").write_text("stock cube\n")
        (self.odm / "basictone/setting/SimTool_Master.ini").write_text("stock LMT=1\n")
        self.mountinfo.write_text("")
        self.calls.write_text("")
        self.violations.write_text("")
        self._install_stubs()

    # ---- fixture ---------------------------------------------------------------------------

    def _install_stubs(self):
        guard = ('for a in "$@"; do case "$a" in /*) case "$a" in "$OMNI_ROOT"/*) ;; '
                 '*) echo "outside: $a" >> "$VIOLATIONS"; exit 9 ;; esac ;; esac; done\n')
        stubs = {
            "chcon": '#!/bin/sh\necho "chcon $*" >> "$CALLS"\nexit 0\n',
            "restorecon": '#!/bin/sh\necho "restorecon $*" >> "$CALLS"\nexit 0\n',
            "am": '#!/bin/sh\necho "am $*" >> "$CALLS"\nexit 0\n',
            "pidof": "#!/bin/sh\nexit 1\n",
            "cp": '#!/bin/sh\necho "cp $*" >> "$CALLS"\n' + guard + "exec /bin/cp \"$@\"\n",
            "rm": '#!/bin/sh\necho "rm $*" >> "$CALLS"\n' + guard + "exec /bin/rm \"$@\"\n",
            "dd": """#!/bin/sh
echo "dd $*" >> "$CALLS"
[ -n "${DD_FAIL:-}" ] && exit 1
for a in "$@"; do
  case "$a" in
    of=*|if=*) p=${a#*=}; case "$p" in "$OMNI_ROOT"/*) ;; *) echo "dd outside: $a" >> "$VIOLATIONS"; exit 9 ;; esac ;;
  esac
done
exec /bin/dd "$@"
""",

            "mount": """#!/bin/sh
echo "mount $*" >> "$CALLS"
[ "$#" -ge 3 ] || exit 0
[ "$1" = "--bind" ] || exit 0
for a in "$2" "$3"; do
  case "$a" in
    /*) case "$a" in "$OMNI_ROOT"/*) ;; *) echo "mount outside: $a" >> "$VIOLATIONS"; exit 9 ;; esac ;;
  esac
done
if [ -d "$2" ]; then /bin/cp -a "$2"/. "$3"/ 2>/dev/null; else /bin/cp -f "$2" "$3" 2>/dev/null; fi
printf '42 34 254:42 %s %s rw,noatime - f2fs /dev/block/dm-42 rw\n' "$2" "$3" >> "$MOUNTINFO"
exit 0
""",
            "umount": """#!/bin/sh
echo "umount $*" >> "$CALLS"
t=$1
[ "$t" = "-l" ] && t=$2
awk -v t="$t" '$5 != t' "$MOUNTINFO" > "$MOUNTINFO.tmp" && mv "$MOUNTINFO.tmp" "$MOUNTINFO"
exit 0
""",
        }
        for name, body in stubs.items():
            path = self.stubs / name
            path.write_text(body)
            path.chmod(0o755)

    def env(self, **extra):
        merged = dict(os.environ)
        merged["PATH"] = str(self.stubs) + ":" + merged.get("PATH", "/usr/bin:/bin")
        merged.update(CALLS=str(self.calls), MOUNTINFO=str(self.mountinfo),
                      VIOLATIONS=str(self.violations), OMNI_ROOT=str(self.root),
                      OMNICAM_MODDIR=str(self.module), OMNICAM_CAMERA_DATA=str(self.camera),
                      OMNICAM_MOUNTINFO=str(self.mountinfo))
        merged.update(extra)
        return merged

    def rewrite(self, text):
        for old, new in (
            ("/odm/etc/camera/", str(self.odm) + "/"),
            ("/odm/lib64/", str(self.root / "odm/lib64") + "/"),
            ("/data/user/0/com.oplus.camera", str(self.camera)),
            ("/data/adb/modules/lafa_look", str(self.module)),
            ("/data/adb/pop", str(self.pop)),
            ("/data/misc/apexdata", str(self.root / "apexdata")),
            ("/data/user/0/local.zk.camera", str(self.root / "zk")),
        ):
            text = text.replace(old, new)
        return text

    @staticmethod
    def strip_comment(line):
        quote = ""
        for index, char in enumerate(line):
            if quote:
                if char == quote:
                    quote = ""
            elif char in "\"'":
                quote = char
            elif char == "#" and (index == 0 or line[index - 1] in " \t"):
                return line[:index].rstrip()
        return line

    @classmethod
    def code_lines(cls, text):
        lines = []
        for number, raw in enumerate(text.splitlines(), 1):
            line = cls.strip_comment(raw.strip())
            if line and not line.startswith("#"):
                lines.append((number, line))
        return lines

    def stage(self, name):
        text = self.rewrite((MODULE / "bin" / name).read_text())
        code = "\n".join(line for _, line in self.code_lines(text))
        leftover = sorted({
            path for path in (m.group(1) for m in self.ABSOLUTE.finditer(code))
            if path not in self.ALLOWED_ABSOLUTE
            and not path.startswith(str(self.root) + "/")
            and any(path == r or path.startswith(r + "/") for r in self.FORBIDDEN_ROOTS)
        })
        self.assertEqual(leftover, [], name + " 改写后仍残留临时根之外的绝对路径: " + ", ".join(leftover))
        path = self.bin / name
        path.write_text(text)
        path.chmod(0o755)
        parsed = subprocess.run(["/bin/sh", "-n", str(path)], text=True, capture_output=True)
        self.assertEqual(parsed.returncode, 0, name + " sh -n 失败: " + parsed.stderr)
        return path

    def run_staged(self, name, *args, **extra):
        return subprocess.run(["/bin/sh", str(self.bin / name), *args], env=self.env(**extra),
                              cwd=str(self.root), text=True, capture_output=True, timeout=60)

    def install_seed(self):
        seed = self.module / "payload/pop_seed"
        (seed / "setting_Retro").mkdir(parents=True, exist_ok=True)
        (seed / "filters_lut_extra").mkdir(exist_ok=True)
        (seed / "camera_unit_config").write_text("unit\n")
        (seed / "camera_unit_feature_config.protobuf").write_text("feature\n")
        (seed / "setting_Retro/SimTool_Master.ini").write_text("LMT=0\n")
        (seed / "filters_lut_extra/bt709_srgb_to_p3_srgb_3dlut_light.cube").write_text("cube\n")

    def four_targets(self):
        return [str(self.odm / "config/camera_unit_config"),
                str(self.odm / "config/camera_unit_feature_config.protobuf"),
                str(self.odm / "basictone"),
                str(self.odm / "filters_lut")]

    def bind_meishe(self, source=None, mirror=True):
        """Pre-seed the mslut bind: camera-visible path -> $MODDIR/meishe_lut."""
        self.ms_target.mkdir(exist_ok=True)
        source = str(source if source is not None else self.seen)
        self.mountinfo.write_text(
            self.mountinfo.read_text()
            + "43 34 254:42 %s %s rw,noatime - f2fs /dev/block/dm-42 rw\n" % (source, self.ms_target))
        if mirror:
            # The bind makes the target show the staging dir; a symlink models that so a readback
            # through the camera path observes what pop.sh wrote on the source.
            if self.ms_target.exists():
                shutil.rmtree(self.ms_target)
            self.ms_target.symlink_to(self.seen)

    def calls_of(self, command):
        return [line for line in self.calls.read_text().splitlines()
                if line.startswith(command + " ")]

    def assert_isolated(self):
        self.assertEqual(self.violations.read_text().strip(), "")
        outside = []
        for line in self.calls.read_text().splitlines():
            for token in line.split():
                if token.startswith("/") and not (token == str(self.root)
                                                  or token.startswith(str(self.root) + "/")):
                    outside.append(line)
                    break
        self.assertEqual(outside, [], "fake 命令记录了临时根之外的绝对路径: " + "\n".join(outside))

    # ---- M1.2-A：内部启用门 ----------------------------------------------------------------

    def stage_lifecycle_stub(self):
        """Minimal lock stub for toggle-pop.sh (on/off now take the module lock before touching the flag)."""
        (self.module / "module.prop").write_text("id=lafa_look\n")
        path = self.bin / "lifecycle.sh"
        path.write_text("#!/bin/sh\nlock_module() { return 0; }\nunlock_module() { :; }\n")
        path.chmod(0o755)

    def test_toggle_on_arms_enable_marker_only_after_success(self):
        self.stage("toggle-pop.sh")
        self.stage_lifecycle_stub()
        (self.bin / "pop_on.sh").write_text("#!/bin/sh\nexit 0\n")
        (self.bin / "pop_on.sh").chmod(0o755)
        result = self.run_staged("toggle-pop.sh", "on")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((self.pop / "enable").exists(), "成功 on 后必须写内部启用标记")
        self.assertTrue((self.config / "pop").exists(), "期望 flag 仍由 toggle 写")
        status = self.run_staged("toggle-pop.sh", "status")
        self.assertIn("enable=present", status.stdout, "status 必须能看出内部启用标记")

    def test_toggle_on_failure_clears_enable_marker(self):
        self.stage("toggle-pop.sh")
        self.stage_lifecycle_stub()
        (self.pop / "enable").write_text("on\n")
        (self.bin / "pop_on.sh").write_text("#!/bin/sh\nexit 1\n")
        (self.bin / "pop_on.sh").chmod(0o755)
        result = self.run_staged("toggle-pop.sh", "on")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse((self.pop / "enable").exists(), "on 失败必须清掉内部启用标记")
        self.assertFalse((self.config / "pop").exists(), "on 失败必须撤掉期望 flag，避免重启按残留 flag 再挂一次")

    def test_toggle_off_clears_enable_marker(self):
        self.stage("toggle-pop.sh")
        self.stage_lifecycle_stub()
        (self.pop / "enable").write_text("on\n")
        (self.config / "pop").write_text("on\n")
        (self.bin / "pop_off.sh").write_text("#!/bin/sh\nexit 0\n")
        (self.bin / "pop_off.sh").chmod(0o755)
        result = self.run_staged("toggle-pop.sh", "off")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse((self.pop / "enable").exists(), "off 必须清掉内部启用标记")
        self.assertFalse((self.config / "pop").exists())

    def restore_function(self):
        service = (MODULE / "service.sh").read_text()
        start = service.index("restore_app_flags() {")
        body = service[start:service.index("\n}\n", start) + 2]
        script = "MODDIR=%s\n%s\nrestore_app_flags\n" % (self.module, self.rewrite(body))
        path = self.root / "restore_app_flags.sh"
        path.write_text(script)
        parsed = subprocess.run(["/bin/sh", "-n", str(path)], text=True, capture_output=True)
        self.assertEqual(parsed.returncode, 0, "抽取后的 restore_app_flags sh -n 失败: " + parsed.stderr)
        return path

    def write_prefs(self, pop=True, xpan=True, hp=True):
        xml = ["<?xml version='1.0' encoding='utf-8' standalone='yes' ?>", "<map>"]
        for key, on in (("pop_mode", pop), ("xpan_mode", xpan), ("hasselblad_hp", hp)):
            xml.append('    <boolean name="%s" value="%s" />' % (key, "true" if on else "false"))
        xml.append("</map>")
        path = self.prefs / "module_settings.xml"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text("\n".join(xml) + "\n")
        return path

    def test_restore_flags_ignores_pop_preference_without_enable_marker(self):
        self.write_prefs(pop=True, xpan=True, hp=True)
        script = self.restore_function()
        result = subprocess.run(["/bin/sh", str(script)], env=self.env(), cwd=str(self.root),
                                text=True, capture_output=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse((self.config / "pop").exists(),
                         "没有内部启用标记时，pop_mode=true 不得恢复 POP")
        self.assertIn("pop_mode preference ignored", result.stderr)
        self.assertTrue((self.config / "xpan").exists(), "XPAN 原有恢复逻辑不能变")
        self.assertTrue((self.config / "hp").exists(), "HP 原有恢复逻辑不能变")

    def test_restore_flags_restores_pop_with_enable_marker(self):
        self.write_prefs(pop=True)
        (self.pop / "enable").write_text("on\n")
        script = self.restore_function()
        result = subprocess.run(["/bin/sh", str(script)], env=self.env(), cwd=str(self.root),
                                text=True, capture_output=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((self.config / "pop").exists(), "有启用标记 + 偏好 true 时必须恢复 POP")

    def test_restore_flags_ignores_disabled_preference(self):
        self.write_prefs(pop=False, xpan=False, hp=False)
        (self.pop / "enable").write_text("on\n")
        script = self.restore_function()
        subprocess.run(["/bin/sh", str(script)], env=self.env(), cwd=str(self.root),
                       text=True, capture_output=True, timeout=30)
        self.assertFalse((self.config / "pop").exists(), "偏好 false 时不得创建 POP flag")

    def test_restore_flags_keeps_existing_pop_flag(self):
        self.write_prefs(pop=False, xpan=False, hp=False)
        (self.config / "pop").write_text("on\n")
        script = self.restore_function()
        subprocess.run(["/bin/sh", str(script)], env=self.env(), cwd=str(self.root),
                       text=True, capture_output=True, timeout=30)
        self.assertTrue((self.config / "pop").exists(), "只补不删：恢复流程不得删除已有的 config/pop")

    # ---- M4.8：POP 开关走 toggle-pop.sh 专用路径 -------------------------------------------------

    def test_pop_switch_uses_toggle_script_and_receipt(self):
        store = (ROOT / "lafa-port/app/src/main/kotlin/local/jiege/ui/SettingsStore.kt").read_text()
        ui_dir = ROOT / "lafa-port/app/src/main/kotlin/local/jiege/ui"
        activity = "\n".join(path.read_text(encoding="utf-8") for path in sorted(ui_dir.glob("*.kt")))
        settings = (ROOT / "lafa-port/app/src/main/java/local/jiege/settings/ModuleSettings.java").read_text()
        self.assertIn("toggle-pop.sh", store, "POP 迁移必须经 toggle-pop.sh")
        self.assertIn("mountNamespace = true", store, "toggle 要进全局挂载命名空间（su -M）")
        self.assertIn("if (ok) commitPopPreference(enabled)", store, "回执确认成功后才写偏好")
        self.assertIn("store.changePopMode(want)", activity)
        self.assertIn("store.popPending()", activity)
        self.assertIn("开启OPPO Reno系列同款的POP模式", activity, "Zeku 定稿的文案")
        for banned in ("开发中，暂不开放", "功能仍未开放", "on ≠ ready"):
            self.assertNotIn(banned, activity)
        self.assertNotIn("writeModuleFlag", activity, "不得再由 App 直接写 config/pop")
        self.assertNotIn("syncPopModuleFlag", activity)
        false_block = settings[settings.index("public static boolean defaultValue"):]
        false_block = false_block[:false_block.index("return false;")]
        self.assertIn("case POP_MODE:", false_block, "POP 默认值必须保持 false")

    # ---- M1.2-C：staging、逐文件标签、bind 源与回读 -----------------------------------------

    @staticmethod
    def function(text, name):
        start = text.index(name + "() {")
        return text[start:text.index("\n}\n", start)]

    def test_scripts_have_no_recursive_relabel(self):
        for name in ("pop.sh", "mslut.sh"):
            code = "\n".join(line for _, line in self.code_lines((MODULE / "bin" / name).read_text()))
            self.assertNotIn("chcon -R", code, name + " 仍有 chcon -R")
            self.assertNotIn("restorecon -R", code, name + " 仍有 restorecon -R")

    def test_staging_roots_are_bounded_allow_lists(self):
        pop = (MODULE / "bin/pop.sh").read_text()
        label = self.function(pop, "label_staging")
        restore = self.function(pop, "restore_camera_tree")
        # 每个 find 只能作用在函数的 "$1" 上，根集合由函数内的白名单固定。
        for name, body, allowed in (("label_staging", label, self.VENDOR_ROOTS),
                                    ("restore_camera_tree", restore, self.RESTORE_ROOTS)):
            for number, line in self.code_lines(body):
                if "-exec chcon" in line or "-exec restorecon" in line:
                    self.assertIn('find "$1"', line, "%s 第 %d 行遍历了白名单外的根: %s"
                                  % (name, number, line))
            case = re.search(r"case \"\$1\" in(.*?);;", body, re.S)
            self.assertIsNotNone(case, name + " 缺少根白名单")
            roots = set(re.findall(r"\"(\$[^\"$]+)\"", case.group(1)))
            self.assertEqual(roots, allowed, name + " 的允许根集合变了")
        # pop.sh 里任何 find -exec 标签都必须走上面两个函数（不允许新开裸遍历）。
        for number, line in self.code_lines(pop):
            if "-exec chcon" in line or "-exec restorecon" in line:
                self.assertIn('find "$1"', line, "pop.sh 第 %d 行绕过了白名单: %s" % (number, line))

    def test_mslut_owns_single_lut_writer(self):
        pop = (MODULE / "bin/pop.sh").read_text()
        mslut = (MODULE / "bin/mslut.sh").read_text()
        self.assertRegex(pop, r"(?m)^SEEN=\$MODDIR/meishe_lut$", "pop.sh 的 SEEN 必须是模块私有目录")
        self.assertRegex(mslut, r"(?m)^MS_MERGE=\$MODDIR/meishe_lut$",
                         "mslut.sh 的合并目录必须与 pop.sh 的 SEEN 一致")
        self.assertIn('mount --bind "$MS_MERGE" "$MS_DIR"', mslut, "bind 只能由 mslut.sh 做")
        for number, line in self.code_lines(mslut):
            if "chcon" in line:
                self.assertIn('find "$MS_MERGE"', line, "mslut.sh 第 %d 行标签越界: %s" % (number, line))

    def lut_fixture(self, camera_path_mirrors=True):
        self.install_seed()
        # stock 合并进来的 v4（不是 payload 自带的），payload 里再放 v3 与已合规的 v1。
        (self.seen / "merged_v4.bin").write_bytes(make_lut(4, 1))
        (self.seen / "shared.bin").write_text("OLD\n")
        (self.payload_lut / "payload_v3.bin").write_bytes(make_lut(3, 1))
        (self.payload_lut / "payload_v1.bin").write_bytes(make_lut(1, 0))
        (self.payload_lut / "shared.bin").write_text("NEW\n")
        if camera_path_mirrors:
            self.bind_meishe()
        else:
            self.ms_target.mkdir(exist_ok=True)
            (self.ms_target / "merged_v4.bin").write_bytes(make_lut(4, 1))
            self.mountinfo.write_text(
                self.mountinfo.read_text()
                + "43 34 254:42 %s %s rw,noatime - f2fs /dev/block/dm-42 rw\n"
                % (self.seen, self.ms_target))

    def frozen_hashes(self):
        return {path.name: sha256(path) for path in sorted(self.payload_lut.iterdir())}

    def test_lut_rewrite_readback_and_frozen_payload(self):
        self.lut_fixture()
        before = self.frozen_hashes()
        self.stage("pop.sh")
        result = self.run_staged("pop.sh")
        self.assertEqual(result.returncode, 0,
                         "rc=%d\nSTDOUT:\n%s\nSTDERR:\n%s" % (result.returncode, result.stdout,
                                                               result.stderr))
        self.assertIn("rewrote=2", result.stdout, "merged v4 与 payload v3 都应被改写")
        for name in ("merged_v4.bin", "payload_v3.bin", "payload_v1.bin"):
            self.assertEqual(lut_header(self.seen / name), (1, 0), name + " 头部未改成 v1/flag0")
        # 回读必须走相机可见路径（bind 目标），而不是只看 staging。
        self.assertEqual(lut_header(self.ms_target / "merged_v4.bin"), (1, 0))
        self.assertEqual(lut_header(self.ms_target / "payload_v3.bin"), (1, 0))
        self.assertEqual(self.frozen_hashes(), before, "冻结源 payload/pop_lut 的字节被改了")
        self.assertTrue((self.seen / "shared.bin.stock").exists(), ".stock 备份必须落在暂存目录")
        self.assertEqual((self.seen / "shared.bin.stock").read_text(), "OLD\n")
        mounted = {fields[4] for fields in
                   (line.split() for line in self.mountinfo.read_text().splitlines())
                   if len(fields) >= 5}
        self.assertEqual(mounted, set(self.four_targets()) | {str(self.ms_target)},
                         "除四层与预置的 meishe bind 之外不得出现别的挂载点")
        self.assert_isolated()

    def test_lut_readback_failure_is_fatal(self):
        self.lut_fixture(camera_path_mirrors=False)
        self.stage("pop.sh")
        result = self.run_staged("pop.sh")
        self.assertNotEqual(result.returncode, 0, "相机可见路径没反映改写时必须失败")
        self.assertIn("readback mismatch", result.stdout + result.stderr)

    def test_lut_rewrite_heals_stale_flag_word(self):
        self.lut_fixture()
        (self.seen / "stale_flag.bin").write_bytes(make_lut(1, 1))
        self.stage("pop.sh")
        result = self.run_staged("pop.sh")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(lut_header(self.seen / "stale_flag.bin"), (1, 0),
                         "version=1 但 flag≠0 的半改写文件必须在下一次运行被修好")
        self.assertIn("rewrote=3", result.stdout)
        self.assert_isolated()

    def test_lut_rewrite_failure_is_fatal(self):
        self.lut_fixture()
        self.stage("pop.sh")
        result = self.run_staged("pop.sh", DD_FAIL="1")
        self.assertNotEqual(result.returncode, 0, "改写失败必须非零退出，不能当成「无需改写」")
        self.assertIn("lut rewrite failed", result.stdout + result.stderr)
        self.assertEqual(lut_header(self.seen / "merged_v4.bin"), (4, 1),
                         "写失败时不得留下半改写的头")

    def layers(self):
        four = set(self.four_targets())
        return [fields[4] for fields in
                (line.split() for line in self.mountinfo.read_text().splitlines())
                if len(fields) >= 5 and fields[4] in four]

    def test_pop_sh_prepares_missing_mslut_bind(self):
        self.install_seed()
        (self.odm / "meishe_lut").mkdir()
        self.stage("mslut.sh")
        self.stage("pop.sh")
        result = self.run_staged("pop.sh")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        sources = [line.split()[2] for line in self.calls_of("mount --bind") if len(line.split()) >= 4]
        self.assertIn(str(self.seen), sources, "缺 bind 时 pop.sh 必须先跑一次 mslut.sh")
        self.assertEqual(len(self.layers()), 4, "准备完 bind 后四层仍要挂上")

    def test_pop_sh_fails_when_meishe_bind_missing(self):
        self.install_seed()
        self.stage("pop.sh")
        result = self.run_staged("pop.sh")
        self.assertNotEqual(result.returncode, 0, "缺 meishe bind 必须 fail-closed")
        self.assertIn("meishe_lut bind source", result.stdout + result.stderr)
        self.assertEqual(self.calls_of("mount"), [], "bind 源不成立时不得挂任何层")

    def test_pop_sh_rejects_foreign_bind_source(self):
        self.install_seed()
        other = self.root / "elsewhere"
        other.mkdir()
        self.bind_meishe(source=other, mirror=False)
        self.stage("pop.sh")
        result = self.run_staged("pop.sh")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("meishe_lut bind source", result.stdout + result.stderr)
        self.assertEqual(self.calls_of("mount"), [])

    # ---- M3.0-α 真机暴露：off 的复核判据 ------------------------------------------------

    @staticmethod
    def mount_line(source, target):
        return "42 34 254:42 %s %s rw,noatime - f2fs /dev/block/dm-42 rw" % (source, target)

    def test_off_verify_ignores_baseline_sc_lut_binds(self):
        """真机（2026-12-13）：restore_chain 重挂的 SC32Lut 不是 POP 残留，off 必须判成功。"""
        self.stage("pop_off.sh")
        lines = [self.mount_line(str(self.module / "payload/sc_lut") + "/SC32Lut%d" % i,
                                 str(self.odm / "basictone/lmt") + "/SC32Lut%d" % i)
                 for i in range(3)]
        self.mountinfo.write_text("\n".join(lines) + "\n")
        result = self.run_staged("pop_off.sh", "--verify-only", "--locked")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual((self.config / "pop_applied").read_text().strip(), "off",
                         "SC 表正常挂载时 off 必须写 off，不能误报 failed-off")
        self.assertFalse((self.config / "pop_detail").exists(), "判成功时必须清掉上次的 pop_detail")

    def test_off_verify_detects_real_pop_leftovers(self):
        """真的 POP 残留仍必须判失败：整层 basictone 被挂，或子挂载来源在 POP 暂存目录。"""
        self.stage("pop_off.sh")
        cases = {
            "whole basictone": [self.mount_line(self.pop / "basictone", self.odm / "basictone")],
            "pop-sourced child": [self.mount_line(self.pop / "basictone/lmt/SC32Lut0",
                                                 self.odm / "basictone/lmt/SC32Lut0")],
            "filters_lut child": [self.mount_line(self.pop / "filters_lut/extra.cube",
                                                 self.odm / "filters_lut/extra.cube")],
            "whole filters_lut": [self.mount_line(self.pop / "filters_lut", self.odm / "filters_lut")],
            # 真机形态：KSU 在 mountinfo 的 $4 报成 /adb/pop/...（基线证据 before/mounts.txt）
            "adb-form child": [self.mount_line("/adb/pop/basictone/lmt/SC32Lut0",
                                               self.odm / "basictone/lmt/SC32Lut0")],
            # pop_off.sh 里第二段检查（unit/feature 仍来自 POP）此前零覆盖
            "unit from pop": [self.mount_line(self.pop / "camera_unit_config",
                                             self.odm / "config/camera_unit_config")],
            "feature from pop": [self.mount_line(self.pop / "camera_unit_feature_config.protobuf",
                                                self.odm / "config/camera_unit_feature_config.protobuf")],
        }
        for name, lines in cases.items():
            with self.subTest(case=name):
                (self.config / "pop_applied").unlink(missing_ok=True)
                (self.config / "pop_detail").unlink(missing_ok=True)
                self.mountinfo.write_text("\n".join(lines) + "\n")
                result = self.run_staged("pop_off.sh", "--verify-only", "--locked")
                self.assertNotEqual(result.returncode, 0, name + " 必须判失败")
                self.assertEqual((self.config / "pop_applied").read_text().strip(), "failed-off")
                detail = (self.config / "pop_detail").read_text()
                self.assertTrue("POP layer still mounted" in detail or "POP config still bound" in detail,
                                name + " 的失败原因不对: " + detail)

    def test_mslut_labels_files_individually(self):
        (self.odm / "meishe_lut").mkdir(exist_ok=True)
        (self.odm / "meishe_lut/stock.bin").write_bytes(make_lut(1, 0))
        self.stage("mslut.sh")
        result = self.run_staged("mslut.sh")
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        chcon = self.calls_of("chcon")
        self.assertTrue(chcon, "mslut.sh 必须给合并目录打标签")
        for line in chcon:
            self.assertNotIn("-R", line, "mslut.sh 不得递归改标签")
            for token in line.split()[2:]:
                self.assertTrue(token.startswith(str(self.seen)),
                                "mslut.sh 标签越界: " + token)
        binds = self.calls_of("mount --bind")
        self.assertEqual(len(binds), 1)
        self.assertIn(str(self.seen), binds[0])
        self.assertIn(str(self.odm / "meishe_lut"), binds[0], "bind 目标必须是相机可见路径")
        self.assert_isolated()


if __name__ == "__main__":
    unittest.main()
