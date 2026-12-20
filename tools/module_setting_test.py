#!/usr/bin/env python3
"""Host-only tests for tools/module_setting.py (no phone, no ADB)."""
from __future__ import annotations

import importlib.util
from pathlib import Path
import sys
import unittest
from unittest import mock
from types import SimpleNamespace
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("module_setting", ROOT / "tools" / "module_setting.py")
module_setting = importlib.util.module_from_spec(spec)
sys.modules["module_setting"] = module_setting
spec.loader.exec_module(module_setting)

SAMPLE = """<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <boolean name="pop_sdr_style" value="false" />
    <int name="hp_gate_gain" value="50" />
    <string name="model_preset_id">legacy</string>
</map>
"""


class RegistryTest(unittest.TestCase):
    def test_registry_parses_types_from_source(self) -> None:
        registry = module_setting.load_registry()
        self.assertEqual(registry["pop_sdr_style"], "boolean")
        self.assertEqual(registry["hasselblad_hp"], "boolean")
        self.assertEqual(registry["shutter_volume"], "int")
        self.assertEqual(registry["model_preset_id"], "string")
        self.assertEqual(registry["model_custom_presets"], "string")
        self.assertNotIn("palette", registry)

    def test_every_integer_key_has_a_range(self) -> None:
        registry = module_setting.load_registry()
        ints = {key for key, kind in registry.items() if kind == "int"}
        self.assertEqual(ints, set(module_setting.INT_RANGES))

    def test_special_keys_are_registered(self) -> None:
        registry = module_setting.load_registry()
        for key in (*module_setting.FLAG_KEYS, module_setting.POP_KEY, module_setting.MASTER_KEY):
            self.assertIn(key, registry)
            self.assertEqual(registry[key], "boolean")


class ValueTest(unittest.TestCase):
    def test_bool_aliases(self) -> None:
        for raw, want in (("true", "true"), ("TRUE", "true"), ("on", "true"), ("1", "true"),
                          ("false", "false"), ("off", "false"), ("0", "false")):
            self.assertEqual(module_setting.parse_value("boolean", raw, "pop_mode"), want)
        with self.assertRaises(ValueError):
            module_setting.parse_value("boolean", "maybe", "pop_mode")

    def test_int_range(self) -> None:
        self.assertEqual(module_setting.parse_value("int", "100", "shutter_volume"), "100")
        with self.assertRaises(ValueError):
            module_setting.parse_value("int", "101", "shutter_volume")
        with self.assertRaises(ValueError):
            module_setting.parse_value("int", "x", "shutter_volume")

    def test_string_passthrough(self) -> None:
        self.assertEqual(module_setting.parse_value("string", "[]", "model_custom_presets"), "[]")


class XmlTest(unittest.TestCase):
    def setUp(self) -> None:
        self.root = ET.fromstring(SAMPLE)

    def test_update_existing_boolean_keeps_other_entries(self) -> None:
        updated = module_setting.update_xml(SAMPLE, "pop_sdr_style", "boolean", "true")
        values = module_setting.read_values(ET.fromstring(updated))
        self.assertEqual(values["pop_sdr_style"], ("boolean", "true"))
        self.assertEqual(values["hp_gate_gain"], ("int", "50"))
        self.assertEqual(values["model_preset_id"], ("string", "legacy"))
        self.assertIn("name=\"pop_sdr_style\" value=\"true\"", updated)

    def test_insert_missing_boolean_int_and_string(self) -> None:
        text = SAMPLE
        for key, kind, value in (("unlock_25mp", "boolean", "true"),
                                 ("xpan_limit_iso", "int", "1650"),
                                 ("model_custom_presets", "string", "[]")):
            text = module_setting.update_xml(text, key, kind, value)
        values = module_setting.read_values(ET.fromstring(text))
        self.assertEqual(values["unlock_25mp"], ("boolean", "true"))
        self.assertEqual(values["xpan_limit_iso"], ("int", "1650"))
        self.assertEqual(values["model_custom_presets"], ("string", "[]"))

    def test_string_escaping(self) -> None:
        text = module_setting.update_xml(SAMPLE, "model_custom_presets", "string", "a&b<c")
        values = module_setting.read_values(ET.fromstring(text))
        self.assertEqual(values["model_custom_presets"], ("string", "a&b<c"))

    def test_wrong_existing_type_is_refused(self) -> None:
        with self.assertRaises(ValueError):
            module_setting.update_xml(SAMPLE, "pop_sdr_style", "int", "1")


class FlowTest(unittest.TestCase):
    def test_flag_reads_use_root_shell(self) -> None:
        calls = []

        def fake(args, **kwargs):
            calls.append(args)
            if args[3] == "-c" and args[4].startswith("cat "):
                return SimpleNamespace(returncode=0, stdout="x", stderr="")
            return SimpleNamespace(returncode=0, stdout="/data/adb/modules/lafa_look/config/hp\nx", stderr="")

        with mock.patch.object(module_setting, "run_phone", fake):
            self.assertTrue(module_setting.flag_exists("hp"))
            self.assertEqual(module_setting.read_receipt("hp_applied"), "x")
        self.assertEqual(calls[0][:4], ["adb", "shell", "su", "-c"])
        self.assertIn("ls /data/adb/modules/lafa_look/config/hp", calls[0][4])
        self.assertEqual(calls[1][4], "cat /data/adb/modules/lafa_look/config/hp_applied")

    def test_stale_receipt_blocks_toggle(self) -> None:
        registry = module_setting.load_registry()
        with mock.patch.object(module_setting, "flag_exists", return_value=False), \
                mock.patch.object(module_setting, "read_receipt", return_value="on"), \
                mock.patch.object(module_setting, "wait_receipt", return_value=False) as wait, \
                mock.patch.object(module_setting, "set_flag") as set_flag:
            rc = module_setting.apply_flag_setting(
                "xpan_mode", "true", "/mirror.xml", SAMPLE, "false", registry
            )
        self.assertNotEqual(rc, 0)
        wait.assert_called_once_with("xpan_applied", "off", timeout=10.0)
        set_flag.assert_not_called()

    def test_flag_toggle_writes_after_receipt(self) -> None:
        registry = module_setting.load_registry()
        with mock.patch.object(module_setting, "flag_exists", return_value=False), \
                mock.patch.object(module_setting, "read_receipt", return_value=""), \
                mock.patch.object(module_setting, "wait_receipt", return_value=True), \
                mock.patch.object(module_setting, "set_flag") as set_flag, \
                mock.patch.object(module_setting, "write_mirror") as write, \
                mock.patch.object(module_setting, "verify_written") as verify:
            rc = module_setting.apply_flag_setting(
                "xpan_mode", "true", "/mirror.xml", SAMPLE, "false", registry
            )
        self.assertEqual(rc, 0)
        set_flag.assert_called_once_with("xpan", True)
        write.assert_called_once()
        verify.assert_called_once_with("/mirror.xml", "xpan_mode", "true")

    def test_pop_failure_restores_previous_flag(self) -> None:
        calls = []

        def fake(args, **kwargs):
            calls.append(args)
            if "toggle-pop.sh on" in " ".join(args):
                return SimpleNamespace(returncode=1, stdout="", stderr="boom")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with mock.patch.object(module_setting, "flag_exists", side_effect=[False, False]), \
                mock.patch.object(module_setting, "run_phone", fake), \
                mock.patch.object(module_setting, "wait_receipt", return_value=True) as wait, \
                mock.patch.object(module_setting, "write_mirror") as write:
            rc = module_setting.apply_pop_setting("/mirror.xml", SAMPLE, "false", "true")
        self.assertNotEqual(rc, 0)
        toggles = [args for args in calls if "toggle-pop.sh" in " ".join(args)]
        self.assertEqual(len(toggles), 2)
        self.assertIn("toggle-pop.sh on", " ".join(toggles[0]))
        self.assertIn("toggle-pop.sh off", " ".join(toggles[1]))
        wait.assert_called_once_with("pop_applied", "off", timeout=20.0)
        write.assert_not_called()


if __name__ == "__main__":
    unittest.main()
