#!/usr/bin/env python3
"""eratw-pocket 一键出包 / 校验 / 归档工具链（分仓版）。

针对当前仓库结构（壳层 = eratw-pocket，引擎 = Kotera 子模块，Rust 内核 = Rusera 预编译
``app/src/main/jniLibs``）收口原来的零散步骤：

1. 解析工具链与数据源（JDK / Android SDK / Gradle home / 游戏根 / erbc）；
2. 校验（或按需重建）三 ABI Rust 原生库；
3. 按需重编并校验 erbc（调用 Kotera 子模块里的唯一编译入口与 Rust manifest 新鲜度闸）；
4. 调 ``gradlew`` 产出 APK；
5. 体检 APK：ABI / Rust 三件套 / ELF 架构 / 随包条目 / manifest 对账 / 体积；
6. 可选归档、发布到分发目录、adb 安装与启动。

常用示例::

    # 无资源小包（CI / 快速编译验证）
    python devtools/pack_pocket.py --skip-assets

    # 模拟器可玩调试包：x86_64、避免覆盖正式包名，缺 erbc 时自动重编
    python devtools/pack_pocket.py --emulator --build-erbc --allow-incomplete

    # 真机双 ABI 完整调试包（严格完整性需要 ktx2 / 预置 qol_data.db）
    python devtools/pack_pocket.py --mode debug --erbc-dir erbc-out --ktx2-dir build/ktx2-out \
        --seed-qol-db build/seeddb/qol_data.db

    # 仅校验已有 APK
    python devtools/pack_pocket.py --verify-only --apk app/build/outputs/apk/debug/app-debug.apk

    # 重建 Rusera 内核三 ABI
    python devtools/build_rust_kernel.py --check
    python devtools/build_rust_kernel.py --crates kernel --abis x86_64
"""
from __future__ import annotations

import argparse
import datetime as _dt
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import time
import zipfile
from pathlib import Path

SUPPORTED_ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64")
ELF_MACHINE = {"x86_64": 62, "arm64-v8a": 183, "armeabi-v7a": 40}
RUST_LIBS = ("librusera_kernel_ffi.so", "librusera_host_ffi.so", "librusera_wgpu.so")
# 完整随包的必要资产类（KTX2 / 预置 qol 库由 Gradle -PeratwRequireComplete 另行校验）
CORE_ASSET_DIRS = ("CSV", "resources", "sound", "plugins")


class PackError(RuntimeError):
    pass


# ---------------------------------------------------------------------------
# 纯函数（便于单测）
# ---------------------------------------------------------------------------

def parse_abis(raw: str | None, emulator: bool = False) -> list[str]:
    if raw:
        items = [a.strip() for a in raw.replace(";", ",").split(",") if a.strip()]
    elif emulator:
        items = ["x86_64"]
    else:
        items = ["arm64-v8a", "armeabi-v7a"]
    if not items:
        raise PackError("ABI 列表为空")
    unknown = [a for a in items if a not in SUPPORTED_ABIS]
    if unknown:
        raise PackError(f"不支持的 ABI：{', '.join(unknown)}（可选：{', '.join(SUPPORTED_ABIS)}）")
    seen: set[str] = set()
    out: list[str] = []
    for a in items:
        if a not in seen:
            seen.add(a)
            out.append(a)
    return out


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def elf_machine_bytes(head: bytes) -> int | None:
    if len(head) < 20 or head[:4] != b"\x7fELF":
        return None
    endian = "<" if head[5] == 1 else ">"
    return int(struct.unpack(endian + "H", head[18:20])[0])


def normalize_erbc_dir(path: Path) -> Path | None:
    """接受 erbc.v1 自身或含 erbc.v1/ 的父目录，返回实际 erbc.v1 目录。"""
    if not path.exists():
        return None
    if path.is_dir() and path.name == "erbc.v1":
        return path.resolve()
    if path.is_dir() and (path / "manifest.txt").is_file():
        return path.resolve()
    if path.is_dir() and (path / "erbc.v1").is_dir():
        return (path / "erbc.v1").resolve()
    return None


def friendly_apk_name(mode: str, version_name: str, display: str | None = None,
                      date_suffix: str | None = None) -> str:
    """玩家可见安装包命名：``【安卓直装】<游戏名> v<版本号>...apk``。"""
    if display:
        name = display.strip()
    elif mode == "debug":
        name = "eraTW-pocket-Rusera调试版"
    else:
        name = "EraTW"
    suffix = ""
    if mode == "debug" and date_suffix:
        suffix = f"-{date_suffix}"
    return f"【安卓直装】{name} v{version_name}{suffix}.apk"


def archive_basename(repo_name: str, mode: str, version_name: str, version_code: str,
                     stamp: str, kind: str, sha8: str) -> str:
    safe_stamp = re.sub(r"[^0-9A-Za-z._+-]+", "-", stamp or "unknown")
    return (
        f"{repo_name}-{mode}-{version_name}+{version_code}-{safe_stamp}-{kind}-{sha8}.apk"
    )


def git_stamp(repo_root: Path) -> str:
    def run(args: list[str]) -> str:
        proc = subprocess.run(
            ["git", *args], cwd=str(repo_root), capture_output=True, text=True,
            encoding="utf-8", errors="replace",
        )
        if proc.returncode != 0:
            raise PackError(f"git {' '.join(args)} 失败：{proc.stderr.strip()}")
        return proc.stdout

    head = run(["rev-parse", "--short=7", "HEAD"]).strip()
    status = run(["status", "--porcelain", "--untracked-files=no"])
    dirty = any(line.strip() for line in status.splitlines())
    return head + ("-dirty" if dirty else "")


def parse_aapt2_badging(text: str) -> dict:
    out: dict = {"package": "", "version_code": "", "version_name": "", "native_codes": []}
    for line in text.splitlines():
        if line.startswith("package: "):
            m = re.search(r"name='([^']*)'", line)
            if m:
                out["package"] = m.group(1)
            m = re.search(r"versionCode='([^']*)'", line)
            if m:
                out["version_code"] = m.group(1)
            m = re.search(r"versionName='([^']*)'", line)
            if m:
                out["version_name"] = m.group(1)
        elif line.startswith("native-code:"):
            out["native_codes"] = re.findall(r"'([^']+)'", line)
    return out


def parse_report_text(text: str) -> dict[str, str]:
    report: dict[str, str] = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or " " not in line:
            continue
        key, value = line.split(" ", 1)
        report[key] = value.strip()
    return report


def read_local_report_props(repo_root: Path) -> dict[str, str]:
    path = repo_root / "local.report.properties"
    props: dict[str, str] = {}
    if not path.is_file():
        return props
    for raw in path.read_text(encoding="utf-8", errors="replace").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        props[key.strip()] = value.strip()
    return props


def build_gradle_args(
    *,
    mode: str,
    abis: list[str],
    skip_assets: bool,
    complete: bool,
    game_root: Path | None,
    erbc_dir: Path | None,
    ktx2_dir: Path | None,
    seed_qol_db: Path | None,
    stamp: str,
    app_id: str,
    version_name: str,
    version_code: str,
    build_stamp: str | None,
    erbc_compress: bool,
    skip_bad_frames: bool,
    fat_apk: bool,
    offline: bool,
    config_cache: bool,
    max_workers: int | None,
    endpoint: str,
    token: str,
    mirrors: str,
    release_store_file: str,
    release_store_password: str,
    release_key_alias: str,
    release_key_password: str,
    kernel: str = "rust",
) -> list[str]:
    if kernel not in ("rust", "kotlin"):
        raise PackError(f"未知内核：{kernel}")
    task = ":app:assembleDebug" if mode == "debug" else ":app:assembleRelease"
    args: list[str] = ["--configure-on-demand", "--console=plain", task]
    if offline:
        args.append("--offline")
    if config_cache:
        args.append("--configuration-cache")
    args += ["--parallel", "--build-cache"]
    if max_workers:
        args.append(f"--max-workers={max_workers}")

    args.append(f"-PeratwAbi={','.join(abis)}")
    args.append(f"-PeratwBuildStamp={stamp}")
    args.append(f"-PeratwUseRustKernel={0 if kernel == 'kotlin' else 1}")
    if app_id:
        args.append(f"-PeratwApplicationId={app_id}")
    if version_name:
        args.append(f"-PeratwVersionName={version_name}")
    if version_code:
        args.append(f"-PeratwVersionCode={version_code}")

    if skip_assets:
        args.append("-PeratwSkipAssets=1")
    else:
        if game_root is None:
            raise PackError("随包构建缺 game_root")
        if erbc_dir is None:
            raise PackError("随包构建缺 erbc_dir")
        args.append(f"-PeratwGameRoot={game_root}")
        args.append(f"-PeratwErbcDir={erbc_dir}")
        if complete:
            args.append("-PeratwRequireComplete=1")
        if ktx2_dir is not None:
            args.append(f"-PeratwKtx2Dir={ktx2_dir}")
        if seed_qol_db is not None:
            args.append(f"-PeratwSeedQolDb={seed_qol_db}")
        if erbc_compress:
            args.append("-PeratwErbcCompress")
        if skip_bad_frames:
            args.append("-PeratwSkipBadFrames=1")
        # fatApk 只接了 assembleRelease 的 release 产物路径；debug 不开
        if fat_apk and mode == "release":
            args.append("-PeratwFatApk=1")

    if endpoint:
        args.append(f"-PeratwReportEndpoint={endpoint}")
    if token:
        args.append(f"-PeratwReportToken={token}")
    if mode == "release":
        if release_store_file:
            args.append(f"-PeratwReleaseStoreFile={release_store_file}")
        if release_store_password:
            args.append(f"-PeratwReleaseStorePassword={release_store_password}")
        if release_key_alias:
            args.append(f"-PeratwReleaseKeyAlias={release_key_alias}")
        if release_key_password:
            args.append(f"-PeratwReleaseKeyPassword={release_key_password}")
    # 更新源含 `|`，不能走 cmd 的 -P 参数；由环境变量 ERATW_UPDATE_MIRRORS 传入。
    _ = mirrors
    return args


def redact_cmd(cmd: list[str]) -> str:
    out: list[str] = []
    redact_next = False
    for token in cmd:
        if redact_next:
            out.append("***")
            redact_next = False
            continue
        if any(key in token for key in ("ReportToken=", "StorePassword=", "KeyPassword=")):
            key = token.split("=", 1)[0]
            out.append(f"{key}=***")
            continue
        if token.strip().lower() in ("token", "--token"):
            out.append(token)
            redact_next = True
            continue
        out.append(token)
    return " ".join(out)


# ---------------------------------------------------------------------------
# 环境/路径解析
# ---------------------------------------------------------------------------

def repo_root_of() -> Path:
    return Path(__file__).resolve().parents[1]


def _find_java_home(repo_root: Path, explicit: str) -> Path | None:
    candidates: list[Path] = []
    if explicit:
        candidates.append(Path(explicit))
    for key in ("ERATW_JAVA_HOME", "JAVA_HOME"):
        val = os.environ.get(key, "").strip()
        if val:
            candidates.append(Path(val))
    which = shutil.which("java")
    if which:
        candidates.append(Path(which).resolve().parent.parent)
    # 同级工具目录兜底（不写死盘符）
    for name in ("jdk17", "jdk"):
        candidates.append(repo_root.parent / name)
    for cand in candidates:
        cand = cand.expanduser()
        java = cand / "bin" / ("java.exe" if os.name == "nt" else "java")
        if java.is_file():
            return cand.resolve()
    return None


def _find_android_home(repo_root: Path, explicit: str) -> Path:
    candidates: list[Path] = []
    if explicit:
        candidates.append(Path(explicit))
    for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(key, "").strip()
        if val:
            candidates.append(Path(val))
    candidates.append(repo_root.parent / "android-sdk")
    candidates.append(Path.home() / "Android" / "Sdk")
    for cand in candidates:
        cand = cand.expanduser()
        if (cand / "platform-tools").is_dir() or (cand / "build-tools").is_dir():
            return cand.resolve()
    raise PackError(
        "找不到 Android SDK（需含 platform-tools/ 或 build-tools/）："
        + "、".join(str(c) for c in candidates)
        + "；用 --android-home 或 ANDROID_HOME 指定"
    )


def resolve_toolchain(repo_root: Path, args) -> dict:
    java_home = _find_java_home(repo_root, args.java_home)
    if java_home is None:
        raise PackError("找不到 JDK（需 JDK 17+）：用 --java-home 或 JAVA_HOME 指定")
    android_home = _find_android_home(repo_root, args.android_home)
    if args.gradle_user_home:
        gradle_user_home = Path(args.gradle_user_home).expanduser().resolve()
    elif os.environ.get("GRADLE_USER_HOME", "").strip():
        gradle_user_home = Path(os.environ["GRADLE_USER_HOME"]).expanduser().resolve()
    elif (repo_root.parent / "gradle-home").is_dir():
        gradle_user_home = (repo_root.parent / "gradle-home").resolve()
    else:
        gradle_user_home = (Path.home() / ".gradle").resolve()
    return {
        "java_home": java_home,
        "android_home": android_home,
        "gradle_user_home": gradle_user_home,
    }


def resolve_game_root(repo_root: Path, explicit: str) -> Path | None:
    candidates: list[Path] = []
    if explicit:
        candidates.append(Path(explicit))
    env_game = os.environ.get("ERATW_GAMEDIR", "").strip()
    if env_game:
        candidates.append(Path(env_game))
    env_corpus = os.environ.get("ERATW_CORPUS", "").strip()
    if env_corpus:
        corpus_path = Path(env_corpus)
        if corpus_path.name.lower() == "erb":
            candidates.append(corpus_path.parent)
        else:
            candidates.append(corpus_path)
    for cand in candidates:
        cand = cand.expanduser()
        if (cand / "ERB").is_dir():
            return cand.resolve()
    if candidates:
        raise PackError(f"游戏根无效（需含 ERB/ 目录）：{candidates[0]}")
    return None


def resolve_erbc_dir(repo_root: Path, explicit: str) -> Path | None:
    if explicit:
        resolved = normalize_erbc_dir(Path(explicit).expanduser())
        if resolved is None:
            raise PackError(f"--erbc-dir 无效（需为 erbc.v1 或其父目录，且含 manifest.txt）：{explicit}")
        return resolved
    env = os.environ.get("ERATW_ERBC_DIR", "").strip()
    if env:
        resolved = normalize_erbc_dir(Path(env).expanduser())
        if resolved is None:
            raise PackError(f"ERATW_ERBC_DIR 无效（需为 erbc.v1 或其父目录，且含 manifest.txt）：{env}")
        return resolved
    candidates = [
        repo_root / "erbc-out",
        repo_root / "Kotera" / "tools" / "erbcc" / "build" / "erbc-out",
        repo_root / "Kotera" / "tools" / "erbcc" / "erbc-out",
        repo_root / "tools" / "erbcc" / "build" / "erbc-out",
        repo_root / "tools" / "erbcc" / "erbc-out",
    ]
    for cand in candidates:
        resolved = normalize_erbc_dir(cand)
        if resolved is not None:
            return resolved
    return None


def engine_script(repo_root: Path, name: str, *, prefer_engine: bool = True) -> Path:
    engine = repo_root / "Kotera" / "devtools" / name
    local = repo_root / "devtools" / name
    order = [engine, local] if prefer_engine else [local, engine]
    for path in order:
        if path.is_file():
            return path
    raise PackError(f"找不到 devtools 脚本 {name}（查过 {engine} 与 {local}）")


def engine_devtools_pair(repo_root: Path, name: str) -> tuple[Path, Path, Path]:
    """返回 (脚本, patches_dir, base_root)；patches/base 必须同源，否则摘要对不上。"""
    engine = repo_root / "Kotera"
    if (engine / "devtools" / name).is_file():
        return engine / "devtools" / name, engine / "devtools" / "corpus-patches", engine
    return repo_root / "devtools" / name, repo_root / "devtools" / "corpus-patches", repo_root


def find_aapt2(android_home: Path) -> Path | None:
    root = android_home / "build-tools"
    if not root.is_dir():
        return None
    exe = "aapt2.exe" if os.name == "nt" else "aapt2"
    versions = [p for p in root.iterdir() if p.is_dir() and (p / exe).is_file()]
    if not versions:
        return None
    def vkey(p: Path) -> tuple[int, ...]:
        nums = [int(x) for x in re.findall(r"\d+", p.name)]
        return tuple(nums)
    versions.sort(key=vkey)
    return (versions[-1] / exe).resolve()


def rust_lib_check_errors(repo_root: Path, abis: list[str]) -> list[str]:
    errors: list[str] = []
    root = repo_root / "app" / "src" / "main" / "jniLibs"
    for abi in abis:
        expect = ELF_MACHINE[abi]
        for lib in RUST_LIBS:
            p = root / abi / lib
            if not p.is_file():
                errors.append(f"缺少原生库：{p}")
                continue
            with p.open("rb") as fh:
                machine = elf_machine_bytes(fh.read(20))
            if machine != expect:
                errors.append(f"ELF 架构不符：{p} e_machine={machine}，期望 {expect}")
    return errors


# ---------------------------------------------------------------------------
# erbc 构建 / 新鲜度
# ---------------------------------------------------------------------------

def run_manifest_gate(repo_root: Path, erbc_dir: Path, game_root: Path,
                      corpus_root_override: str = "") -> tuple[bool, str]:
    script, patches_dir, base_root = engine_devtools_pair(repo_root, "rust_manifest_freshness.py")
    if not script.is_file():
        return False, f"找不到 Rust manifest 新鲜度闸：{script}"
    cmd = [
        sys.executable, str(script),
        "--manifest", str(erbc_dir / "manifest.txt"),
        "--erbc-dir", str(erbc_dir),
        "--patches-dir", str(patches_dir),
        "--repo-root", str(base_root),
    ]
    if corpus_root_override:
        cmd += ["--corpus-root", corpus_root_override]
    proc = subprocess.run(
        cmd, cwd=str(repo_root), capture_output=True, text=True,
        encoding="utf-8", errors="replace",
    )
    out = (proc.stdout or "") + (proc.stderr or "")
    return proc.returncode == 0, out


def compile_erbc(repo_root: Path, game_root: Path, erbc_out_parent: Path,
                 extra_args: list[str] | None = None) -> None:
    script = engine_script(repo_root, "rustcc_entry.py", prefer_engine=True)
    cmd = [
        sys.executable, str(script),
        "--corpus", str(game_root / "ERB"),
        "--out", str(erbc_out_parent),
    ]
    if extra_args:
        cmd += extra_args
    env = dict(os.environ)
    env["PYTHONIOENCODING"] = "utf-8"
    env["PYTHONUTF8"] = "1"
    print(f"[pack] 重编 erbc：{redact_cmd(cmd)}")
    proc = subprocess.run(cmd, cwd=str(repo_root), env=env)
    if proc.returncode != 0:
        raise PackError(
            f"erbc 编译失败（exit={proc.returncode}）；若报「语料未知漂移」，"
            "通常是 --game-root / ERATW_GAMEDIR 指向的语料版本与 Kotera 当前 "
            "devtools/corpus-patches 不匹配，请改用匹配版本的语料根"
        )


def evaluate_erbc(repo_root: Path, *, build_erbc: bool, force_erbc: bool,
                  game_root: Path, erbc_out_parent: Path, explicit_erbc: str,
                  corpus_root_override: str, dry_run: bool = False) -> Path:
    erbc_dir = resolve_erbc_dir(repo_root, explicit_erbc)
    if build_erbc:
        need_build = force_erbc or erbc_dir is None
        if not need_build and erbc_dir is not None:
            ok, out = run_manifest_gate(repo_root, erbc_dir, game_root, corpus_root_override)
            if ok:
                print(f"[pack] erbc 已新鲜，跳过重编：{erbc_dir}")
                return erbc_dir
            print("[pack] 现有 erbc 未通过新鲜度闸，自动重编：")
            for line in out.splitlines()[-8:]:
                print(f"[pack]   {line}")
            need_build = True
        if need_build:
            if dry_run:
                print(f"[pack] --dry-run：将重编 erbc 到 {erbc_out_parent / 'erbc.v1'}")
                return erbc_out_parent / "erbc.v1"
            compile_erbc(repo_root, game_root, erbc_out_parent)
            erbc_dir = normalize_erbc_dir(erbc_out_parent)
    if erbc_dir is None:
        raise PackError(
            "找不到 erbc.v1（尝试过 --erbc-dir / ERATW_ERBC_DIR / "
            f"{repo_root / 'erbc-out'} 等）；先编一次："
            "python devtools/pack_pocket.py --build-erbc ..."
        )
    if dry_run:
        return erbc_dir
    ok, out = run_manifest_gate(repo_root, erbc_dir, game_root, corpus_root_override)
    if not ok:
        tail = "\n".join(out.splitlines()[-12:])
        raise PackError(
            "erbc 未通过 Rust manifest 新鲜度闸（语料/补丁/编译器变了但产物未重编，"
            "或 manifest 与产物不符）：\n"
            f"{tail}\n处置：python devtools/pack_pocket.py --build-erbc ... 重编"
        )
    print(f"[pack] erbc 新鲜度闸通过：{erbc_dir}")
    return erbc_dir


# ---------------------------------------------------------------------------
# APK 体检
# ---------------------------------------------------------------------------

def verify_apk(
    apk: Path,
    *,
    expected_abis: list[str] | None,
    skip_assets: bool,
    allow_compressed: bool,
    repo_root: Path,
    toolchain: dict,
    expected_app_id: str = "",
    expected_version_name: str = "",
    expected_version_code: str = "",
    expected_kernel: str = "",
) -> dict:
    if not apk.is_file():
        raise PackError(f"APK 不存在：{apk}")
    errors: list[str] = []
    notes: list[str] = []
    size = apk.stat().st_size
    try:
        zf = zipfile.ZipFile(apk)
    except zipfile.BadZipFile as exc:
        raise PackError(f"不是合法 APK/ZIP：{apk}（{exc}）") from exc
    with zf:
        names = set(zf.namelist())

        # --- ABI / Rust 原生库 ---
        apk_abis = sorted({
            n.split("/")[1]
            for n in names
            if n.startswith("lib/") and len(n.split("/")) >= 3
        })
        unsupported = [a for a in apk_abis if a not in SUPPORTED_ABIS]
        if unsupported:
            errors.append(f"APK 含不支持的 ABI：{', '.join(unsupported)}")
        if expected_abis:
            missing_abi = [a for a in expected_abis if a not in apk_abis]
            extra_abi = [a for a in apk_abis if a not in expected_abis]
            if missing_abi:
                errors.append(f"APK 缺目标 ABI：{', '.join(missing_abi)}（实际 {', '.join(apk_abis)}）")
            if extra_abi:
                errors.append(f"APK 多出未请求的 ABI：{', '.join(extra_abi)}")
        check_abis = expected_abis or apk_abis
        for abi in check_abis:
            if abi not in SUPPORTED_ABIS:
                continue
            expect = ELF_MACHINE[abi]
            for lib in RUST_LIBS:
                entry = f"lib/{abi}/{lib}"
                if entry not in names:
                    errors.append(f"APK 缺 Rust 原生库：{entry}")
                    continue
                with zf.open(entry) as fh:
                    head = fh.read(20)
                machine = elf_machine_bytes(head)
                if machine != expect:
                    errors.append(f"{entry} ELF 架构不符：e_machine={machine}，期望 {expect}")
        if not errors:
            notes.append(f"ABI={','.join(check_abis)}；每个 ABI 均含 {len(RUST_LIBS)} 个 Rust 原生库")

        # --- 随包资产 ---
        if not skip_assets:
            has_program = (
                "assets/erbc.v1/program.erbc" in names
                or any(re.fullmatch(r"assets/erbc\.v1/program\.parts?", n) for n in names)
            )
            if not has_program:
                errors.append("APK 缺程序产物 assets/erbc.v1/program.erbc（或分片 program.partNNN.erbc）")
            for required in ("assets/erbc.v1/program.meta", "assets/erbc.v1/manifest.txt",
                             "assets/erbc.v1/package.report", "assets/emuera.config"):
                if required not in names:
                    errors.append(f"APK 缺随包条目：{required}")
            for d in CORE_ASSET_DIRS:
                prefix = f"assets/{d}/"
                count = sum(1 for n in names if n.startswith(prefix))
                if count == 0:
                    errors.append(f"APK 缺随包目录或为空：{prefix}（0 条）")
            if "assets/erbc.v1/package.report" in names:
                report = parse_report_text(zf.read("assets/erbc.v1/package.report").decode("utf-8", "replace"))
                src = report.get("erbc-source", "")
                if src in ("", "-"):
                    errors.append("package.report 的 erbc-source 为 -：erbc 没真正进入共享包（装机即玩会缺程序）")
                fresh = report.get("erbc-freshness", "")
                if "no-erbc-dir" in fresh:
                    errors.append("package.report 的 erbc-freshness=no-erbc-dir：打包时未定位到 erbc")
            ktx2_count = sum(1 for n in names if n.startswith("assets/ktx2/"))
            if ktx2_count == 0:
                notes.append("未随包 assets/ktx2（运行期回落 RGBA8 位图；正式完整包应显式给 --ktx2-dir）")
        else:
            notes.append("skip-assets 小包：按设计不校验随包资产")

    # --- aapt2 badging（包名/版本/ABI） ---
    badging = {}
    aapt2 = find_aapt2(toolchain["android_home"])
    if aapt2 is not None:
        proc = subprocess.run(
            [str(aapt2), "dump", "badging", str(apk)],
            capture_output=True, text=True, encoding="utf-8", errors="replace",
        )
        if proc.returncode == 0:
            badging = parse_aapt2_badging(proc.stdout)
            if expected_app_id and badging.get("package") != expected_app_id:
                errors.append(
                    f"APK package={badging.get('package')}，期望 {expected_app_id}"
                )
            if expected_version_name and badging.get("version_name") != expected_version_name:
                errors.append(
                    f"APK versionName={badging.get('version_name')}，期望 {expected_version_name}"
                )
            if expected_version_code and badging.get("version_code") != str(expected_version_code):
                errors.append(
                    f"APK versionCode={badging.get('version_code')}，期望 {expected_version_code}"
                )
            if expected_kernel:
                res = subprocess.run(
                    [str(aapt2), "dump", "resources", str(apk)],
                    capture_output=True, text=True, encoding="utf-8", errors="replace",
                )
                if res.returncode == 0:
                    m = re.search(r'string/eratw_kernel\b[^\n]*\n(?:[^\n]*\n){0,4}?[^\n]*?"([^"]+)"', res.stdout)
                    actual = m.group(1) if m else ""
                    if actual != expected_kernel:
                        errors.append(
                            f"APK 内核资源 string/eratw_kernel={actual or '缺失'}，期望 {expected_kernel}"
                        )
                    else:
                        notes.append(f"内核={actual}")
                else:
                    notes.append(f"aapt2 dump resources 失败（exit={res.returncode}），跳过内核回读")
        else:
            notes.append(f"aapt2 dump badging 失败（exit={proc.returncode}），跳过包名/版本文凭核对")
    else:
        notes.append("未找到 aapt2，跳过包名/版本文凭核对")

    # --- 深度对账：复用仓内 inspect_apk.py ---
    inspect_script = repo_root / "tools" / "apkpack" / "inspect_apk.py"
    if not skip_assets and inspect_script.is_file():
        cmd = [sys.executable, str(inspect_script), "--apk", str(apk), "--require-bundled"]
        if allow_compressed:
            cmd.append("--allow-compressed")
        proc = subprocess.run(
            cmd, cwd=str(repo_root), capture_output=True, text=True,
            encoding="utf-8", errors="replace",
        )
        if proc.returncode != 0:
            errors.append("inspect_apk.py --require-bundled 未通过：\n" + (proc.stdout + proc.stderr).strip())
        else:
            lines = proc.stdout.splitlines()
            tail = [ln for ln in lines if ln.startswith(("结论", "WARN"))]
            notes.extend(tail[-4:])

    sha = sha256_file(apk)
    if errors:
        msg = f"APK 体检失败（{len(errors)} 项）：\n" + "\n".join(f"  - {e}" for e in errors)
        raise PackError(msg)
    return {
        "apk": str(apk),
        "size": size,
        "sha256": sha,
        "badging": badging,
        "abis": check_abis,
        "notes": notes,
    }


# ---------------------------------------------------------------------------
# 归档 / 发布 / 安装
# ---------------------------------------------------------------------------

def copy_with_sha(src: Path, dst: Path, sha: str | None = None) -> str:
    dst.parent.mkdir(parents=True, exist_ok=True)
    sha = sha or sha256_file(src)
    if src.resolve() == dst.resolve():
        return sha
    tmp = dst.with_name(dst.name + f".tmp-{os.getpid()}")
    try:
        shutil.copyfile(src, tmp)
        os.replace(tmp, dst)
    finally:
        if tmp.exists():
            tmp.unlink()
    (dst.parent / (dst.name + ".sha256.txt")).write_text(f"{sha}  {dst.name}\n", encoding="utf-8")
    return sha


def publish_apk(apk: Path, publish_dir: Path, friendly_name: str, sha: str) -> Path:
    dst = publish_dir / friendly_name
    copy_with_sha(apk, dst, sha)
    return dst


def archive_apk(apk: Path, repo_root: Path, mode: str, version_name: str, version_code: str,
                stamp: str, kind: str, sha: str, out_dir: Path | None = None,
                repo_name: str = "eratw-pocket") -> Path:
    dst_dir = out_dir or (repo_root / "build" / "release-artifacts")
    base = archive_basename(repo_name, mode, version_name, version_code, stamp, kind, sha[:8])
    dst = dst_dir / base
    copy_with_sha(apk, dst, sha)
    return dst


def resolve_adb(toolchain: dict) -> Path:
    exe = "adb.exe" if os.name == "nt" else "adb"
    adb = toolchain["android_home"] / "platform-tools" / exe
    if not adb.is_file():
        raise PackError(f"找不到 adb：{adb}")
    return adb


def adb_install_and_launch(apk: Path, package: str, toolchain: dict, serial: str, launch: bool) -> None:
    adb = resolve_adb(toolchain)
    prefix = [str(adb)] + (["-s", serial] if serial else [])
    print(f"[pack] adb install -r {apk}")
    proc = subprocess.run(prefix + ["install", "-r", str(apk)])
    if proc.returncode != 0:
        raise PackError(f"adb install 失败（exit={proc.returncode}）")
    if launch:
        if not package:
            raise PackError("启动应用需要 APK 包名，但 aapt2 未解析出 package")
        subprocess.run(prefix + ["shell", "am", "force-stop", package], check=False)
        print(f"[pack] 启动 {package}")
        proc = subprocess.run(
            prefix + ["shell", "monkey", "-p", package, "-c", "android.intent.category.LAUNCHER", "1"]
        )
        if proc.returncode != 0:
            raise PackError(f"adb monkey 启动失败（exit={proc.returncode}）")


# ---------------------------------------------------------------------------
# 主流程
# ---------------------------------------------------------------------------

def build_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(
        prog="pack_pocket.py",
        description="eratw-pocket 一键出包 / 校验 / 归档工具（Rust 内核 + Kotera 子模块分仓版）",
    )
    ap.add_argument("--mode", choices=("debug", "release"), default="debug")
    ap.add_argument("--kernel", choices=("rust", "kotlin"), default="rust",
                    help="主链内核（缺省 rust；kotlin 走 -PeratwUseRustKernel=0）")
    ap.add_argument("--abis", "--abi", dest="abis", default=None,
                    help="目标 ABI，逗号分隔；缺省真机=arm64-v8a,armeabi-v7a，--emulator=x86_64")
    ap.add_argument("--emulator", action="store_true",
                    help="模拟器快捷档：ABI=x86_64；debug 缺省包名 com.eratw.port.rusera.debug")
    ap.add_argument("--skip-assets", action="store_true", help="不随包资源（小包，走 -PeratwSkipAssets=1）")
    ap.add_argument("--allow-incomplete", action="store_true",
                    help="随包但不加 -PeratwRequireComplete=1（缺 ktx2 / seed db 时用于调试包）")
    ap.add_argument("--game-root", default="", help="游戏根（含 ERB/）；缺省 ERATW_GAMEDIR / ERATW_CORPUS")
    ap.add_argument("--erbc-dir", default="", help="erbc.v1 或其父目录；缺省自动发现或 --build-erbc")
    ap.add_argument("--erbc-out", default="", help="--build-erbc 的输出父目录（缺省 <repo>/erbc-out）")
    ap.add_argument("--build-erbc", action="store_true", help="erbc 缺失或不新鲜时调用 Kotera rustcc_entry 重编")
    ap.add_argument("--force-erbc", action="store_true", help="配合 --build-erbc：无条件重编")
    ap.add_argument("--erbc-corpus-root", default="", help="manifest corpus-root 覆盖（跨机复用产物时）")
    ap.add_argument("--ktx2-dir", default="", help="KTX2 侧车目录（缺省 ERATW_KTX2_DIR / build/ktx2-out）")
    ap.add_argument("--seed-qol-db", default="", help="预置 qol_data.db（缺省 ERATW_SEED_QOL_DB / build/seeddb/qol_data.db）")
    ap.add_argument("--erbc-compress", action="store_true", help="程序产物 DEFLATE（-PeratwErbcCompress）")
    ap.add_argument("--skip-bad-frames", action="store_true", help="剔除 bad/ 字符画帧（-PeratwSkipBadFrames）")
    ap.add_argument("--fat-apk", action="store_true", help="release：大素材由 :app:fatApk 后置追加")
    ap.add_argument("--rebuild-rust", action="store_true", help="构建前重建 Rusera 原生库（需 Rusera 源码）")
    ap.add_argument("--rust-crates", default="kernel", help="--rebuild-rust 要重建的 crate：kernel/host/wgpu/all")
    ap.add_argument("--skip-rust-check", action="store_true", help="跳过 jniLibs 预检（不推荐）")
    ap.add_argument("--app-id", default="", help="覆盖 applicationId")
    ap.add_argument("--version-name", default="", help="覆盖 versionName")
    ap.add_argument("--version-code", default="", help="覆盖 versionCode")
    ap.add_argument("--build-stamp", default="", help="覆盖 BuildConfig 构建标识（缺省 git7[-dirty]）")
    ap.add_argument("--endpoint", default="", help="release 上报端点")
    ap.add_argument("--token", default="", help="release 上报令牌")
    ap.add_argument("--mirror", action="append", default=[],
                    help="release 更新源（可重复；通过 ERATW_UPDATE_MIRRORS 传入）")
    ap.add_argument("--release-store-file", default="", help="release 签名 keystore")
    ap.add_argument("--release-store-password", default="", help="release keystore 口令")
    ap.add_argument("--release-key-alias", default="", help="release 签名 alias")
    ap.add_argument("--release-key-password", default="", help="release key 口令")
    ap.add_argument("--archive", action="store_true", help="归档到 build/release-artifacts/")
    ap.add_argument("--archive-dir", default="", help="归档目录（缺省 build/release-artifacts）")
    ap.add_argument("--publish-dir", default="", help="复制一份玩家友好命名到该目录（如 dufs 分发目录）")
    ap.add_argument("--friendly-name", default="", help="覆盖玩家可见文件名（默认【安卓直装】...）")
    ap.add_argument("--install", action="store_true", help="adb install -r 到设备/模拟器")
    ap.add_argument("--launch", action="store_true", help="安装后启动应用（隐含要求 --install）")
    ap.add_argument("--serial", default="", help="adb -s 序列号")
    ap.add_argument("--verify-only", action="store_true", help="不构建，只校验 --apk 指定的 APK")
    ap.add_argument("--apk", default="", help="配合 --verify-only 的 APK 路径")
    ap.add_argument("--dry-run", action="store_true", help="只打印解析结果与 Gradle 命令，不执行构建")
    ap.add_argument("--gradle-offline", action="store_true", help="给 gradle 追加 --offline")
    ap.add_argument("--no-config-cache", action="store_true", help="不给 gradle 加 --configuration-cache")
    ap.add_argument("--max-workers", type=int, default=None)
    ap.add_argument("--java-home", default="")
    ap.add_argument("--android-home", default="")
    ap.add_argument("--gradle-user-home", default="")
    ap.add_argument("--python", default="", help="传给 Gradle -PeratwPython 的 Python 路径")
    return ap


def main(argv: list[str] | None = None) -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
        sys.stderr.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass
    args = build_parser().parse_args(argv)
    started = time.time()
    repo_root = repo_root_of()
    try:
        abis = parse_abis(args.abis, args.emulator)
        if args.emulator and not args.app_id and args.mode == "debug":
            args.app_id = "com.eratw.port.rusera.debug"
        if args.launch and not args.install:
            args.install = True
        toolchain = resolve_toolchain(repo_root, args)

        # 上报/更新配置（release 才需要；debug 保持通道关闭、零网络）
        props = read_local_report_props(repo_root)
        endpoint = args.endpoint
        token = args.token
        if args.mode == "release":
            endpoint = endpoint or os.environ.get("ERATW_REPORT_ENDPOINT", "") or props.get("endpoint", "")
            token = token or os.environ.get("ERATW_REPORT_TOKEN", "") or props.get("token", "")
            if not endpoint or not token:
                print("[pack] 警告：release 包未配置上报端点/令牌（local.report.properties 或 --endpoint/--token）",
                      file=sys.stderr)
        else:
            endpoint = endpoint or ""
            token = token or ""
        mirrors_list = args.mirror or [s for s in re.split(r"[|,\s]+", os.environ.get("ERATW_UPDATE_MIRRORS", "")) if s.strip()]
        if not mirrors_list and args.mode == "release":
            file_m = props.get("mirrors") or props.get("update_mirrors") or ""
            mirrors_list = [s for s in re.split(r"[|,\s]+", file_m) if s.strip()]
        mirrors = "|".join(m.strip() for m in mirrors_list if m.strip())

        erbc_dir: Path | None = None
        game_root: Path | None = None
        ktx2_dir: Path | None = None
        seed_qol_db: Path | None = None
        complete = False

        if args.verify_only:
            if not args.apk:
                raise PackError("--verify-only 需要同时给 --apk <路径>")
            apk = Path(args.apk).expanduser().resolve()
        else:
            # --- Rust 原生库检查/重建 ---
            if args.rebuild_rust:
                builder = repo_root / "devtools" / "build_rust_kernel.py"
                cmd = [
                    sys.executable, str(builder),
                    "--repo-root", str(repo_root),
                    "--abis", ",".join(abis),
                    "--crates", args.rust_crates,
                    "--android-home", str(toolchain["android_home"]),
                ]
                if args.dry_run:
                    cmd.append("--dry-run")
                print(f"[pack] 重建 Rust 原生库：{redact_cmd(cmd)}")
                if subprocess.run(cmd, cwd=str(repo_root)).returncode != 0:
                    raise PackError("Rust 原生库重建失败")
            if not args.skip_rust_check:
                errs = rust_lib_check_errors(repo_root, abis)
                if errs:
                    raise PackError("jniLibs 预检失败：\n" + "\n".join(f"  - {e}" for e in errs))
                print(f"[pack] jniLibs 预检通过：{', '.join(abis)} × {len(RUST_LIBS)} 库")

            if not args.skip_assets:
                game_root = resolve_game_root(repo_root, args.game_root)
                if game_root is None:
                    raise PackError(
                        "找不到游戏根（缺 --game-root、ERATW_GAMEDIR、ERATW_CORPUS）；"
                        "只想编小包请加 --skip-assets"
                    )
                print(f"[pack] 游戏根：{game_root}")
                erbc_out = Path(args.erbc_out).expanduser().resolve() if args.erbc_out else (repo_root / "erbc-out")
                erbc_dir = evaluate_erbc(
                    repo_root,
                    build_erbc=args.build_erbc,
                    force_erbc=args.force_erbc,
                    game_root=game_root,
                    erbc_out_parent=erbc_out,
                    explicit_erbc=args.erbc_dir,
                    corpus_root_override=args.erbc_corpus_root,
                    dry_run=args.dry_run,
                )

                k_raw = args.ktx2_dir or os.environ.get("ERATW_KTX2_DIR", "").strip()
                k_candidates = [Path(k_raw)] if k_raw else [repo_root / "build" / "ktx2-out"]
                for cand in k_candidates:
                    cand = cand.expanduser()
                    if cand.is_dir() and any(p.is_file() for p in cand.rglob("*")):
                        ktx2_dir = cand.resolve()
                        break
                if ktx2_dir is None and k_raw:
                    raise PackError(f"--ktx2-dir / ERATW_KTX2_DIR 无效或为空目录：{k_raw}")

                seed_raw = args.seed_qol_db or os.environ.get("ERATW_SEED_QOL_DB", "").strip()
                seed_candidates = [Path(seed_raw)] if seed_raw else [repo_root / "build" / "seeddb" / "qol_data.db"]
                for cand in seed_candidates:
                    cand = cand.expanduser()
                    if cand.is_file() and cand.stat().st_size > 0:
                        seed_qol_db = cand.resolve()
                        break
                if seed_qol_db is None and seed_raw:
                    raise PackError(f"--seed-qol-db / ERATW_SEED_QOL_DB 无效或为空：{seed_raw}")

                complete = not args.allow_incomplete
                if complete:
                    missing_hint: list[str] = []
                    if ktx2_dir is None:
                        missing_hint.append("KTX2 侧车（--ktx2-dir <ktx2-out> 或 ERATW_KTX2_DIR）")
                    if seed_qol_db is None:
                        missing_hint.append("预置 qol_data.db（--seed-qol-db <qol_data.db> 或 ERATW_SEED_QOL_DB）")
                    if missing_hint:
                        raise PackError(
                            "严格完整包缺少：" + "、".join(missing_hint)
                            + "；调试可加 --allow-incomplete 跳过 -PeratwRequireComplete"
                        )
                else:
                    print("[pack] --allow-incomplete：不加 -PeratwRequireComplete=1（仍强制校验 erbc 新鲜度与核心条目）")

            stamp = args.build_stamp or git_stamp(repo_root)
            if args.version_code and not str(args.version_code).isdigit():
                raise PackError(f"--version-code 必须是正整数：{args.version_code}")
            gradle_args = build_gradle_args(
                mode=args.mode,
                abis=abis,
                skip_assets=args.skip_assets,
                complete=complete,
                game_root=game_root,
                erbc_dir=erbc_dir,
                ktx2_dir=ktx2_dir,
                seed_qol_db=seed_qol_db,
                stamp=stamp,
                app_id=args.app_id,
                version_name=args.version_name,
                version_code=str(args.version_code or ""),
                build_stamp=stamp,
                erbc_compress=args.erbc_compress,
                skip_bad_frames=args.skip_bad_frames,
                fat_apk=args.fat_apk,
                offline=args.gradle_offline,
                config_cache=not args.no_config_cache,
                max_workers=args.max_workers,
                endpoint=endpoint,
                token=token,
                mirrors=mirrors,
                release_store_file=args.release_store_file,
                release_store_password=args.release_store_password,
                release_key_alias=args.release_key_alias,
                release_key_password=args.release_key_password,
                kernel=args.kernel,
            )
            if args.python:
                gradle_args.append(f"-PeratwPython={args.python}")

            if args.mode == "debug":
                apk_name = "app-debug.apk"
            else:
                apk_name = "app-release-fat.apk" if (args.fat_apk and not args.skip_assets) else "app-release.apk"
            apk = repo_root / "app" / "build" / "outputs" / "apk" / args.mode / apk_name
            gradlew = repo_root / ("gradlew.bat" if os.name == "nt" else "gradlew")
            if not gradlew.is_file():
                raise PackError(f"找不到 Gradle wrapper：{gradlew}")
            env = dict(os.environ)
            env["JAVA_HOME"] = str(toolchain["java_home"])
            env["ANDROID_HOME"] = str(toolchain["android_home"])
            env.setdefault("ANDROID_SDK_ROOT", str(toolchain["android_home"]))
            env["GRADLE_USER_HOME"] = str(toolchain["gradle_user_home"])
            env["PYTHONIOENCODING"] = "utf-8"
            env["PYTHONUTF8"] = "1"
            env.setdefault("JAVA_TOOL_OPTIONS", "-Dfile.encoding=UTF-8")
            if game_root is not None:
                env["ERATW_GAMEDIR"] = str(game_root)
            if erbc_dir is not None:
                env["ERATW_ERBC_DIR"] = str(erbc_dir)
            if ktx2_dir is not None:
                env["ERATW_KTX2_DIR"] = str(ktx2_dir)
            if mirrors:
                env["ERATW_UPDATE_MIRRORS"] = mirrors

            if os.name == "nt":
                cmd = ["cmd", "/c", str(gradlew), *gradle_args]
            else:
                cmd = [str(gradlew), *gradle_args]
            print(f"[pack] JAVA_HOME={toolchain['java_home']}")
            print(f"[pack] ANDROID_HOME={toolchain['android_home']}")
            print(f"[pack] GRADLE_USER_HOME={toolchain['gradle_user_home']}")
            print(f"[pack] {redact_cmd(cmd)}")
            if args.dry_run:
                print("[pack] --dry-run：不构建、不体检")
                return 0
            print(f"[pack] 构建 {args.mode}（ABI={','.join(abis)}）……")
            build_t0 = time.time()
            proc = subprocess.run(cmd, cwd=str(repo_root), env=env)
            print(f"[pack] Gradle 退出码 {proc.returncode}，耗时 {time.time() - build_t0:.1f}s")
            if proc.returncode != 0:
                raise PackError(f"Gradle 构建失败（exit={proc.returncode}）")

        # --- 解析产物元数据 ---
        meta_path = apk.parent / "output-metadata.json"
        meta: dict = {}
        if meta_path.is_file():
            try:
                meta = json.loads(meta_path.read_text(encoding="utf-8", errors="replace"))
            except json.JSONDecodeError:
                pass
        elem = (meta.get("elements") or [{}])[0] if isinstance(meta, dict) else {}
        inferred_version_name = args.version_name or str(elem.get("versionName") or "")
        inferred_version_code = str(args.version_code or elem.get("versionCode") or "")

        result = verify_apk(
            apk,
            expected_abis=None if args.verify_only and not args.abis else abis,
            skip_assets=args.skip_assets,
            allow_compressed=args.erbc_compress,
            repo_root=repo_root,
            toolchain=toolchain,
            expected_app_id=args.app_id,
            expected_version_name=args.version_name,
            expected_version_code=str(args.version_code or ""),
            expected_kernel=args.kernel,
        )
        badging = result.get("badging") or {}
        version_name = inferred_version_name or badging.get("version_name") or "unknown"
        version_code = inferred_version_code or badging.get("version_code") or "0"
        package = badging.get("package") or str(elem.get("applicationId") or "")
        stamp = args.build_stamp or git_stamp(repo_root)

        print(
            f"[pack] 体检通过：{apk}  {result['size']:,} B  "
            f"sha256={result['sha256'][:16]}…  package={package or '?'}  "
            f"version={version_name}+{version_code}"
        )
        for note in result.get("notes", []):
            print(f"[pack]   {note}")

        if args.archive:
            out_dir = Path(args.archive_dir).expanduser().resolve() if args.archive_dir else None
            kind = "skipassets" if args.skip_assets else "full"
            arc = archive_apk(apk, repo_root, args.mode, version_name, version_code,
                              stamp, kind, result["sha256"], out_dir)
            print(f"[pack] 归档：{arc}")

        if args.publish_dir:
            pub_dir = Path(args.publish_dir).expanduser().resolve()
            friendly = args.friendly_name or friendly_apk_name(
                args.mode, version_name, date_suffix=_dt.datetime.now().strftime("%Y%m%d")
            )
            dst = publish_apk(apk, pub_dir, friendly, result["sha256"])
            print(f"[pack] 发布副本：{dst}")

        if args.install:
            adb_install_and_launch(apk, package, toolchain, args.serial, args.launch)

        print(f"[pack] 完成，总耗时 {time.time() - started:.1f}s")
        return 0
    except PackError as exc:
        print(f"[pack] ERROR {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
