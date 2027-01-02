#!/usr/bin/env python3
"""pack_pocket.py / build_rust_kernel.py 的离线自检（纯 stdlib，不依赖 SDK/网络）。"""
from __future__ import annotations

import struct
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

DEVTools = Path(__file__).resolve().parent
ROOT = DEVTools.parent
sys.path.insert(0, str(DEVTools))

import build_rust_kernel as brk  # noqa: E402
import pack_pocket as pp  # noqa: E402


def _elf_head(machine: int) -> bytes:
    head = bytearray(20)
    head[:4] = b"\x7fELF"
    head[4] = 2  # ELFCLASS64（仅测试 e_machine 读取，不校验 class）
    head[5] = 1  # little endian
    head[18:20] = struct.pack("<H", machine)
    return bytes(head)


class ParseTests(unittest.TestCase):
    def test_parse_abis_default(self):
        self.assertEqual(pp.parse_abis(None), ["arm64-v8a", "armeabi-v7a"])

    def test_parse_abis_emulator(self):
        self.assertEqual(pp.parse_abis(None, emulator=True), ["x86_64"])

    def test_parse_abis_dedup_and_reject_unknown(self):
        self.assertEqual(pp.parse_abis("x86_64, x86_64,arm64-v8a"), ["x86_64", "arm64-v8a"])
        with self.assertRaises(pp.PackError):
            pp.parse_abis("mips")

    def test_parse_crates(self):
        self.assertEqual(brk.parse_crates("kernel"), ["kernel"])
        self.assertEqual(brk.parse_crates("all"), ["kernel", "host", "wgpu"])
        with self.assertRaises(brk.BuildError):
            brk.parse_crates("bogus")


class NamingTests(unittest.TestCase):
    def test_friendly_apk_name_release(self):
        self.assertEqual(
            pp.friendly_apk_name("release", "0.2.500"),
            "【安卓直装】EraTW v0.2.500.apk",
        )

    def test_friendly_apk_name_debug_with_date(self):
        self.assertEqual(
            pp.friendly_apk_name("debug", "0.2.494", date_suffix="20270102"),
            "【安卓直装】eraTW-pocket-Rusera调试版 v0.2.494-20270102.apk",
        )

    def test_friendly_apk_name_override_display(self):
        self.assertEqual(
            pp.friendly_apk_name("debug", "1.0.0", display="eraTW"),
            "【安卓直装】eraTW v1.0.0.apk",
        )

    def test_archive_basename_sanitizes_stamp(self):
        base = pp.archive_basename("eratw-pocket", "debug", "0.2.494", "38", "abc/def dirty",
                                   "full", "12345678")
        self.assertEqual(base, "eratw-pocket-debug-0.2.494+38-abc-def-dirty-full-12345678.apk")


class GradleArgsTests(unittest.TestCase):
    def _base(self, **overrides):
        kwargs = dict(
            mode="debug",
            abis=["x86_64"],
            skip_assets=False,
            complete=True,
            game_root=Path("/game"),
            erbc_dir=Path("/repo/erbc-out/erbc.v1"),
            ktx2_dir=Path("/repo/build/ktx2-out"),
            seed_qol_db=Path("/repo/build/seeddb/qol_data.db"),
            stamp="abc1234",
            app_id="com.eratw.port.rusera.debug",
            version_name="",
            version_code="",
            build_stamp="abc1234",
            erbc_compress=False,
            skip_bad_frames=False,
            fat_apk=False,
            offline=False,
            config_cache=True,
            max_workers=8,
            endpoint="",
            token="",
            mirrors="",
            release_store_file="",
            release_store_password="",
            release_key_alias="",
            release_key_password="",
        )
        kwargs.update(overrides)
        return pp.build_gradle_args(**kwargs)

    def test_debug_full_args(self):
        args = self._base()
        self.assertIn(":app:assembleDebug", args)
        self.assertIn("-PeratwAbi=x86_64", args)
        self.assertIn("-PeratwRequireComplete=1", args)
        self.assertIn(f"-PeratwGameRoot={pp.Path('/game')}", args)
        self.assertIn("-PeratwErbcDir=" + str(pp.Path("/repo/erbc-out/erbc.v1")), args)
        self.assertIn("-PeratwKtx2Dir=" + str(pp.Path("/repo/build/ktx2-out")), args)
        self.assertIn("-PeratwSeedQolDb=" + str(pp.Path("/repo/build/seeddb/qol_data.db")), args)
        self.assertIn("-PeratwApplicationId=com.eratw.port.rusera.debug", args)
        self.assertIn("--configuration-cache", args)
        self.assertNotIn("-PeratwFatApk=1", args)

    def test_incomplete_omits_require_complete(self):
        args = self._base(complete=False, ktx2_dir=None, seed_qol_db=None)
        self.assertNotIn("-PeratwRequireComplete=1", args)
        self.assertNotIn("-PeratwKtx2Dir", " ".join(args))
        self.assertIn(f"-PeratwGameRoot={pp.Path('/game')}", args)

    def test_skip_assets_does_not_need_data(self):
        args = self._base(skip_assets=True, game_root=None, erbc_dir=None, ktx2_dir=None,
                          seed_qol_db=None, complete=False)
        self.assertIn("-PeratwSkipAssets=1", args)
        self.assertNotIn("-PeratwGameRoot=/game", args)
        self.assertFalse(any(a.startswith("-PeratwRequireComplete") for a in args))

    def test_release_secret_redaction_and_mirrors_not_in_args(self):
        args = self._base(
            mode="release", fat_apk=True, endpoint="https://e/report", token="SEKRET",
            release_store_file="/ks.jks", release_store_password="pw", mirrors="https://m|https://n",
        )
        self.assertIn(":app:assembleRelease", args)
        self.assertIn("-PeratwFatApk=1", args)
        self.assertIn("-PeratwReportToken=SEKRET", args)
        self.assertNotIn("https://m", " ".join(args))
        printed = pp.redact_cmd(args)
        self.assertNotIn("SEKRET", printed)
        self.assertIn("PeratwReportToken=***", printed)

    def test_kernel_flag(self):
        self.assertIn("-PeratwUseRustKernel=1", self._base())
        self.assertIn("-PeratwUseRustKernel=0", self._base(kernel="kotlin"))


class BadgingTests(unittest.TestCase):
    def test_parse_aapt2_badging(self):
        sample = (
            "package: name='com.eratw.port.rusera.debug' versionCode='38' "
            "versionName='0.2.494' compileSdkVersion='37'\n"
            "native-code: 'x86_64'\n"
        )
        parsed = pp.parse_aapt2_badging(sample)
        self.assertEqual(parsed["package"], "com.eratw.port.rusera.debug")
        self.assertEqual(parsed["version_code"], "38")
        self.assertEqual(parsed["version_name"], "0.2.494")
        self.assertEqual(parsed["native_codes"], ["x86_64"])

    def test_parse_report_text(self):
        parsed = pp.parse_report_text("erbc-source /repo/erbc.v1\nprogram-mode stored\n\n# c\n")
        self.assertEqual(parsed["erbc-source"], "/repo/erbc.v1")
        self.assertEqual(parsed["program-mode"], "stored")


class VerifyApkTests(unittest.TestCase):
    def _make_apk(self, path: Path, *, machine: int = 62, include_assets: bool = True):
        with zipfile.ZipFile(path, "w") as zf:
            for lib in pp.RUST_LIBS:
                zf.writestr(f"lib/x86_64/{lib}", _elf_head(machine) + b"\0" * 64)
            if include_assets:
                zf.writestr("assets/erbc.v1/program.erbc", b"p")
                zf.writestr("assets/erbc.v1/program.meta", b"m")
                zf.writestr("assets/erbc.v1/manifest.txt", b"manifest")
                zf.writestr(
                    "assets/erbc.v1/package.report",
                    "erbc-source /repo/erbc-out/erbc.v1\nerbc-freshness verified\n",
                )
                for d in pp.CORE_ASSET_DIRS:
                    zf.writestr(f"assets/{d}/a.txt", b"x")
                zf.writestr("assets/emuera.config", b"c")

    def test_verify_skip_assets_ok(self):
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td) / "a.apk"
            self._make_apk(apk, include_assets=False)
            toolchain = {"android_home": Path(td), "java_home": Path(td), "gradle_user_home": Path(td)}
            res = pp.verify_apk(apk, expected_abis=["x86_64"], skip_assets=True,
                                allow_compressed=False, repo_root=Path(td), toolchain=toolchain)
            self.assertEqual(res["abis"], ["x86_64"])

    def test_verify_full_ok_without_inspect_script(self):
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td) / "a.apk"
            self._make_apk(apk)
            toolchain = {"android_home": Path(td), "java_home": Path(td), "gradle_user_home": Path(td)}
            res = pp.verify_apk(apk, expected_abis=["x86_64"], skip_assets=False,
                                allow_compressed=False, repo_root=Path(td), toolchain=toolchain)
            self.assertTrue(res["sha256"])

    def test_verify_rejects_wrong_elf_machine(self):
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td) / "a.apk"
            self._make_apk(apk, machine=40, include_assets=False)
            toolchain = {"android_home": Path(td), "java_home": Path(td), "gradle_user_home": Path(td)}
            with self.assertRaises(pp.PackError):
                pp.verify_apk(apk, expected_abis=["x86_64"], skip_assets=True,
                              allow_compressed=False, repo_root=Path(td), toolchain=toolchain)

    def test_verify_rejects_apk_missing_erbc_program(self):
        with tempfile.TemporaryDirectory() as td:
            apk = Path(td) / "a.apk"
            with zipfile.ZipFile(apk, "w") as zf:
                for lib in pp.RUST_LIBS:
                    zf.writestr(f"lib/x86_64/{lib}", _elf_head(62) + b"\0" * 64)
                for d in pp.CORE_ASSET_DIRS:
                    zf.writestr(f"assets/{d}/a.txt", b"x")
                zf.writestr("assets/emuera.config", b"c")
                zf.writestr("assets/erbc.v1/package.report", "erbc-source -\n")
            toolchain = {"android_home": Path(td), "java_home": Path(td), "gradle_user_home": Path(td)}
            with self.assertRaises(pp.PackError):
                pp.verify_apk(apk, expected_abis=["x86_64"], skip_assets=False,
                              allow_compressed=False, repo_root=Path(td), toolchain=toolchain)


if __name__ == "__main__":
    unittest.main()
