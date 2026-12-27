import os
import subprocess
import sys
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory

from check_contracts import ROOT, SOURCE, active_ids, check_ids, compare_languages, retired_ids


def source(*lines):
    return "\n".join(["package com.huanghuang.rsintegration.network.packet;",
                      "public final class NetworkPacketIds {",
                      "private NetworkPacketIds() {}", *lines, "}"])


class ResourceContracts(unittest.TestCase):
    def languages(self, en, zh):
        with TemporaryDirectory() as tmp:
            directory = Path(tmp)
            (directory / "en_us.json").write_text(en, encoding="utf-8")
            (directory / "zh_cn.json").write_text(zh, encoding="utf-8")
            return compare_languages(directory)

    def test_compares_keys_not_wording_order_or_color(self):
        self.assertEqual(2, self.languages('{"a":"Hi","b":"§e%s"}', '{"b":"§6%s","a":"你好"}'))

    def test_reports_missing_key_on_either_side(self):
        for en, zh, expected in [('{"a":""}', '{}', 'zh_cn 缺少'), ('{}', '{"b":""}', 'en_us 缺少')]:
            with self.subTest(en=en), self.assertRaisesRegex(ValueError, expected + "：\\['"):
                self.languages(en, zh)

    def test_duplicate_keys_do_not_silently_shadow(self):
        with self.assertRaisesRegex(ValueError, "重复翻译键：a"):
            self.languages('{"a":"one","a":"two"}', '{"a":"一"}')


class PacketContracts(unittest.TestCase):
    live = "public static final int LIVE = 0xef;"
    entry = "// @retired 1-3: 旧包"

    def test_tombstones_predating_the_structured_markers_survive_migration(self):
        # 首次迁移的目标分支只有自然语言注释，无法由 --base 读取退役标记。
        legacy = {20, 22, 23, 24, 30, 31, 32, 52, 53, 81, 131, 132, 133, 134, 135,
                  144, 145, 154, 156}
        self.assertLessEqual(legacy, retired_ids((ROOT / SOURCE).read_text(encoding="utf-8")))

    def test_compiler_resolves_expressions_and_ignores_unrelated_comments(self):
        self.assertEqual((2, 3), check_ids(source(self.live, self.entry,
            "// 5 个空位留给未来扩展", "public static final int NEXT = LIVE + 1;")))

    def test_duplicate_out_of_range_or_nonconstant_is_rejected(self):
        cases = [("LIVE + 0", "重复使用编号"), ("256", "不在 0..255"),
                 ("-1", "不在 0..255"), ('Integer.parseInt("6")', "编译期常量")]
        for value, expected in cases:
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, expected):
                active_ids(source(self.live, f"public static final int ALT = {value};"))

    def test_reusing_or_erasing_retired_markers_is_rejected(self):
        baseline = source(self.live, self.entry)
        for current, error in [(source(self.live, self.entry, "public static final int A=2;"), "不得复用"),
                               (source(self.live), "丢失历史编号"),
                               (source(self.live, "// @retired 1-2", "public static final int A=3;"),
                                "复用了基线退役编号")]:
            with self.subTest(current=current), self.assertRaisesRegex(ValueError, error):
                check_ids(current, baseline)

    def test_retire_an_active_id_only_with_a_tombstone(self):
        previous = source(self.live, "public static final int OLD=3;")
        self.assertEqual((1, 1), check_ids(source(self.live, "// @retired 3"), previous))
        with self.assertRaisesRegex(ValueError, "丢失历史编号"):
            check_ids(source(self.live), previous)

    def test_replacing_a_packet_cannot_reuse_its_id_in_the_same_change(self):
        previous = source(self.live, "public static final int OLD=3;")
        with self.assertRaisesRegex(ValueError, "稳定编号 3.*OLD.*NEW"):
            check_ids(source(self.live, "public static final int NEW=3;"), previous)
        current = source(self.live, "// @retired 3", "public static final int NEW=4;")
        self.assertEqual((2, 1), check_ids(current, previous))

    def test_swapping_active_numbers_is_not_a_compatible_change(self):
        old = source("public static final int A=1, B=2;")
        with self.assertRaisesRegex(ValueError, "稳定编号"):
            check_ids(source("public static final int A=2, B=1;"), old)

    def test_explicit_empty_or_missing_base_fails_in_cli(self):
        entrypoint = ROOT / "gradle/verification/check_contracts.py"
        for base, diagnostic in [("", "--base 不得为空"), ("   ", "--base 不得为空"),
                                  ("0000000000000000000000000000000000000000", "non-zero exit status")]:
            with self.subTest(base=base):
                result = subprocess.run([sys.executable, str(entrypoint), "--base", base],
                                        cwd=ROOT, capture_output=True, encoding="utf-8",
                                        env={**os.environ, "PYTHONIOENCODING": "utf-8"})
                self.assertNotEqual(0, result.returncode)
                self.assertIn(diagnostic, result.stderr)

    def test_retired_range_allows_spaces_around_the_dash(self):
        self.assertEqual({201, 202, 203, 204}, retired_ids(source("// @retired 201 - 204：旧包")))

    def test_retired_marker_must_have_valid_nonoverlapping_range(self):
        for marker in ["// @retired 3-2", "// @retired 256", "// @retired nope", "// @retired 3",
                       "// @retired 201 - ?", "// @retired 201 204：旧包", "// @retired 201 - 204 - 207"]:
            with self.subTest(marker=marker), self.assertRaises(ValueError):
                retired_ids(source(self.live, self.entry, marker))
