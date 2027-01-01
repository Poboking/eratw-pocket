#!/usr/bin/env python3
"""构建 / 校验 eratw-pocket 随包的 Rusera Android 原生库。

pocket 壳层仓把三 ABI 的 Rust 预编译库放在 ``app/src/main/jniLibs/<abi>/``：

- ``librusera_kernel_ffi.so`` ← Rusera ``rusera-kernel-jni``（产物名 librusera_kernel_jni.so）
- ``librusera_host_ffi.so``   ← Rusera ``host-ffi``
- ``librusera_wgpu.so``       ← Rusera ``android-jni``

本脚本用于：
  python devtools/build_rust_kernel.py --check          # 校验已入库三 ABI 的 ELF 架构/存在性
  python devtools/build_rust_kernel.py                  # 重建默认 crate(kernel) 的三 ABI .so
  python devtools/build_rust_kernel.py --crates all --abis x86_64
  python devtools/build_rust_kernel.py --dry-run

只依赖 Python 3 标准库；Windows / macOS / Linux 均可运行。Rusera 源码目录默认取本仓
同级的 ``../Rusera``，也可用 ``--rusera-dir`` 或环境变量 ``RUSERA_DIR`` 指定。
"""
from __future__ import annotations

import argparse
import hashlib
import os
import shutil
import struct
import subprocess
import sys
from pathlib import Path

SUPPORTED_ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64")

# abi -> (rust target triple, NDK clang wrapper prefix)
ABI_TARGETS = {
    "arm64-v8a": ("aarch64-linux-android", "aarch64-linux-android"),
    "armeabi-v7a": ("armv7-linux-androideabi", "armv7a-linux-androideabi"),
    "x86_64": ("x86_64-linux-android", "x86_64-linux-android"),
}

# 逻辑名 -> (cargo package, 构建产物文件名, pocket jniLibs 文件名)
CRATES = {
    "kernel": ("rusera-kernel-jni", "librusera_kernel_jni.so", "librusera_kernel_ffi.so"),
    "host": ("host-ffi", "librusera_host_ffi.so", "librusera_host_ffi.so"),
    "wgpu": ("android-jni", "librusera_wgpu.so", "librusera_wgpu.so"),
}

ELF_MACHINE = {
    # e_machine (little-endian ELF header offset 18)
    "x86_64": 62,
    "arm64-v8a": 183,
    "armeabi-v7a": 40,
}

REQUIRED_POCKET_LIBS = tuple(spec[2] for spec in CRATES.values())


class BuildError(RuntimeError):
    pass


def repo_root_of() -> Path:
    return Path(__file__).resolve().parents[1]


def parse_abis(raw: str) -> list[str]:
    items = [a.strip() for a in (raw or "").replace(";", ",").split(",") if a.strip()]
    if not items:
        raise BuildError("--abis 不能为空")
    unknown = [a for a in items if a not in SUPPORTED_ABIS]
    if unknown:
        raise BuildError(f"不支持的 ABI：{', '.join(unknown)}（可选：{', '.join(SUPPORTED_ABIS)}）")
    # 去重保序
    seen: set[str] = set()
    out: list[str] = []
    for a in items:
        if a not in seen:
            seen.add(a)
            out.append(a)
    return out


def parse_crates(raw: str) -> list[str]:
    items = [c.strip().lower() for c in (raw or "").replace(";", ",").split(",") if c.strip()]
    if not items:
        raise BuildError("--crates 不能为空")
    out: list[str] = []
    seen: set[str] = set()
    for c in items:
        if c == "all":
            for name in CRATES:
                if name not in seen:
                    seen.add(name)
                    out.append(name)
        elif c in CRATES:
            if c not in seen:
                seen.add(c)
                out.append(c)
        else:
            raise BuildError(f"不支持的 crate：{c}（可选：{', '.join(CRATES)} / all）")
    return out


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def elf_machine(path: Path) -> int | None:
    """读 ELF e_machine；非 ELF / 文件过短返回 None。"""
    try:
        with path.open("rb") as fh:
            head = fh.read(20)
    except OSError:
        return None
    if len(head) < 20 or head[:4] != b"\x7fELF":
        return None
    endian = "<" if head[5] == 1 else ">"
    return int(struct.unpack(endian + "H", head[18:20])[0])


def verify_jni_libs(repo_root: Path, abis: list[str]) -> list[str]:
    """校验 app/src/main/jniLibs 下选定 ABI 的三个 Rust 库齐全且 ELF 架构匹配。返回错误列表。"""
    errors: list[str] = []
    jni_root = repo_root / "app" / "src" / "main" / "jniLibs"
    for abi in abis:
        expect = ELF_MACHINE[abi]
        for lib_name in REQUIRED_POCKET_LIBS:
            path = jni_root / abi / lib_name
            if not path.is_file():
                errors.append(f"缺少原生库：{path}")
                continue
            size = path.stat().st_size
            if size < 1024:
                errors.append(f"原生库过小（{size} B）：{path}")
                continue
            machine = elf_machine(path)
            if machine is None:
                errors.append(f"不是合法 ELF：{path}")
            elif machine != expect:
                errors.append(
                    f"ELF 架构不符：{path} e_machine={machine}，期望 {abi}={expect}"
                )
    return errors


def resolve_rusera_dir(repo_root: Path, explicit: str = "") -> Path:
    candidates = []
    if explicit:
        candidates.append(Path(explicit))
    env = os.environ.get("RUSERA_DIR", "").strip()
    if env:
        candidates.append(Path(env))
    candidates.append(repo_root.parent / "Rusera")
    for cand in candidates:
        cand = cand.expanduser().resolve()
        if (cand / "Cargo.toml").is_file() and (cand / "crates" / "rusera-kernel-jni").is_dir():
            return cand
    raise BuildError(
        "找不到 Rusera 源码仓（需含 Cargo.toml 与 crates/rusera-kernel-jni）："
        + "、".join(str(c) for c in candidates)
        + "；用 --rusera-dir 或 RUSERA_DIR 指定"
    )


def _version_key(name: str) -> tuple[int, ...]:
    parts: list[int] = []
    for token in name.replace("-", ".").split("."):
        digits = "".join(ch for ch in token if ch.isdigit())
        if digits:
            parts.append(int(digits))
    return tuple(parts)


def resolve_sdk_home(repo_root: Path, explicit: str = "") -> Path:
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
        if (cand / "ndk").is_dir():
            return cand.expanduser().resolve()
    raise BuildError(
        "找不到 Android SDK（需含 ndk/ 目录）："
        + "、".join(str(c) for c in candidates)
        + "；用 --android-home 或 ANDROID_HOME 指定"
    )


def resolve_ndk(sdk_home: Path, explicit: str = "") -> Path:
    if explicit:
        ndk = Path(explicit).expanduser().resolve()
        if (ndk / "toolchains" / "llvm").is_dir():
            return ndk
        raise BuildError(f"--ndk 不是有效 NDK 目录（缺 toolchains/llvm）：{ndk}")
    for key in ("ANDROID_NDK_HOME", "ANDROID_NDK_ROOT"):
        val = os.environ.get(key, "").strip()
        if val and (Path(val) / "toolchains" / "llvm").is_dir():
            return Path(val).expanduser().resolve()
    ndk_dir = sdk_home / "ndk"
    versions = [p for p in ndk_dir.iterdir() if p.is_dir() and (p / "toolchains" / "llvm").is_dir()]
    if not versions:
        raise BuildError(f"未在 {ndk_dir} 下找到有效 NDK；用 --ndk 指定")
    versions.sort(key=lambda p: _version_key(p.name))
    return versions[-1].resolve()


def _host_prebuilt_tags() -> list[str]:
    if sys.platform.startswith("win"):
        return ["windows-x86_64"]
    if sys.platform == "darwin":
        return ["darwin-x86_64", "darwin-arm64"]
    return ["linux-x86_64"]


def ndk_bin_dir(ndk: Path) -> Path:
    prebuilt = ndk / "toolchains" / "llvm" / "prebuilt"
    for tag in _host_prebuilt_tags():
        cand = prebuilt / tag / "bin"
        if cand.is_dir():
            return cand
    raise BuildError(f"NDK {ndk} 下没有当前主机可用的 prebuilt clang 工具链")


def resolve_ndk_compiler(ndk: Path, abi: str) -> tuple[Path, Path]:
    """返回 (clang wrapper, llvm-ar)；自动选择该 ABI 可用的最高 API 级 wrapper。"""
    triple, wrapper_prefix = ABI_TARGETS[abi]
    bin_dir = ndk_bin_dir(ndk)
    ext = ".cmd" if sys.platform.startswith("win") else ""
    suffix = f"-clang{ext}"
    candidates: list[tuple[int, Path]] = []
    for p in bin_dir.iterdir():
        name = p.name
        if not name.startswith(wrapper_prefix) or not name.endswith(suffix):
            continue
        mid = name[len(wrapper_prefix) : -len(suffix)]
        if not mid.isdigit():
            continue
        candidates.append((int(mid), p))
    if not candidates:
        raise BuildError(
            f"NDK {ndk} 中找不到 {wrapper_prefix}*-clang{ext}（abi={abi}, target={triple}）"
        )
    candidates.sort(key=lambda item: item[0])
    clang = candidates[-1][1]
    ar_name = "llvm-ar.exe" if sys.platform.startswith("win") else "llvm-ar"
    ar = bin_dir / ar_name
    if not ar.is_file():
        raise BuildError(f"NDK 缺 llvm-ar：{ar}")
    return clang, ar


def build_env_for_target(base_env: dict[str, str], triple: str, clang: Path, ar: Path, rusera: Path) -> dict[str, str]:
    env = dict(base_env)
    low = triple.replace("-", "_")
    upper = triple.replace("-", "_").upper()
    env[f"CC_{low}"] = str(clang)
    env[f"AR_{low}"] = str(ar)
    env[f"CARGO_TARGET_{upper}_LINKER"] = str(clang)
    env["CARGO_TARGET_DIR"] = str(rusera / "target-android")
    env.setdefault("CARGO_INCREMENTAL", "0")
    # 旧三 ABI 构建脚本实测移除 NO_PROXY 后 cargo/NDK 链接稳定；保留同样行为。
    env.pop("NO_PROXY", None)
    env.pop("no_proxy", None)
    return env


def cargo_output_path(rusera: Path, triple: str, crate_out: str) -> Path:
    return rusera / "target-android" / triple / "release" / crate_out


def run_cargo_build(
    rusera: Path,
    abi: str,
    crate_keys: list[str],
    *,
    offline: bool,
    jobs: int | None,
    dry_run: bool,
    log_dir: Path | None = None,
) -> dict[str, Path]:
    triple, _ = ABI_TARGETS[abi]
    sdk = resolve_sdk_home(repo_root_of(), os.environ.get("ANDROID_HOME", ""))
    ndk = resolve_ndk(sdk)
    clang, ar = resolve_ndk_compiler(ndk, abi)
    env = build_env_for_target(os.environ, triple, clang, ar, rusera)
    packages = [CRATES[key][0] for key in crate_keys]
    cmd = ["cargo", "build", "--release"]
    for pkg in packages:
        cmd += ["-p", pkg]
    cmd += ["--target", triple]
    if offline:
        cmd.append("--offline")
    if jobs:
        cmd += ["--jobs", str(jobs)]
    print(f"[rust] {abi}: {' '.join(cmd)}")
    print(f"[rust]   CC_{triple.replace('-', '_')}={clang}")
    if dry_run:
        return {CRATES[key][2]: cargo_output_path(rusera, triple, CRATES[key][1]) for key in crate_keys}

    log_fh = None
    if log_dir:
        log_dir.mkdir(parents=True, exist_ok=True)
        log_path = log_dir / f"rust-{abi}-{'-'.join(crate_keys)}.log"
        log_fh = log_path.open("w", encoding="utf-8", errors="replace")
        print(f"[rust] 日志：{log_path}")
    try:
        proc = subprocess.run(
            cmd,
            cwd=str(rusera),
            env=env,
            stdout=log_fh,
            stderr=subprocess.STDOUT if log_fh else None,
            check=False,
        )
    finally:
        if log_fh:
            log_fh.close()
    if proc.returncode != 0:
        hint = f"（详见 {log_dir}）" if log_dir else ""
        raise BuildError(f"cargo build 失败：abi={abi} exit={proc.returncode}{hint}")

    result: dict[str, Path] = {}
    for key in crate_keys:
        _, crate_out, pocket_name = CRATES[key]
        out = cargo_output_path(rusera, triple, crate_out)
        if not out.is_file():
            raise BuildError(f"cargo 成功但找不到产物：{out}")
        result[pocket_name] = out
    return result


def copy_atomic(src: Path, dst: Path) -> bool:
    """复制并原子替换；内容相同返回 False。"""
    dst.parent.mkdir(parents=True, exist_ok=True)
    if dst.is_file() and src.stat().st_size == dst.stat().st_size:
        if sha256_file(src) == sha256_file(dst):
            return False
    tmp = dst.with_name(dst.name + f".tmp-{os.getpid()}")
    try:
        shutil.copyfile(src, tmp)
        os.replace(tmp, dst)
    finally:
        if tmp.exists():
            tmp.unlink()
    return True


def print_lib_summary(repo_root: Path, abis: list[str]) -> None:
    jni_root = repo_root / "app" / "src" / "main" / "jniLibs"
    for abi in abis:
        for name in REQUIRED_POCKET_LIBS:
            path = jni_root / abi / name
            if path.is_file():
                machine = elf_machine(path)
                print(
                    f"[jni] {abi}/{name}  {path.stat().st_size:,} B  "
                    f"elf_machine={machine}  sha256={sha256_file(path)[:12]}…"
                )


def build_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(
        prog="build_rust_kernel.py",
        description="重建/校验 pocket 随包的 Rusera Android 原生库（三 ABI）",
    )
    ap.add_argument("--repo-root", default="", help="eratw-pocket 仓根（缺省脚本上级目录）")
    ap.add_argument("--rusera-dir", default="", help="Rusera 源码仓（缺省 ../Rusera 或 RUSERA_DIR）")
    ap.add_argument("--android-home", default="", help="Android SDK（缺省 ANDROID_HOME 或 ../android-sdk）")
    ap.add_argument("--ndk", default="", help="NDK 目录（缺省自动选 SDK 下最新版）")
    ap.add_argument("--abis", default=",".join(SUPPORTED_ABIS), help="逗号分隔，如 x86_64 或 arm64-v8a,armeabi-v7a")
    ap.add_argument("--crates", default="kernel", help="要构建的库：kernel / host / wgpu / all（逗号分隔）")
    ap.add_argument("--check", "--check-only", dest="check_only", action="store_true",
                    help="只校验 jniLibs 下已有 .so，不编译")
    ap.add_argument("--online", action="store_true", help="允许 cargo 联网（缺省 --offline）")
    ap.add_argument("--jobs", type=int, default=None, help="cargo --jobs")
    ap.add_argument("--log-dir", default="", help="cargo 构建日志目录（缺省不落盘）")
    ap.add_argument("--dry-run", action="store_true", help="只打印将执行的 cargo 命令")
    return ap


def main(argv: list[str] | None = None) -> int:
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
        sys.stderr.reconfigure(encoding="utf-8", errors="replace")
    except Exception:
        pass
    args = build_parser().parse_args(argv)
    repo_root = Path(args.repo_root).expanduser().resolve() if args.repo_root else repo_root_of()
    try:
        abis = parse_abis(args.abis)
        if args.check_only:
            errors = verify_jni_libs(repo_root, abis)
            if errors:
                for err in errors:
                    print(f"[jni] FAIL {err}", file=sys.stderr)
                return 2
            print(f"[jni] OK: {', '.join(abis)} 三件套齐全且 ELF 架构匹配")
            print_lib_summary(repo_root, abis)
            return 0

        crate_keys = parse_crates(args.crates)
        rusera = resolve_rusera_dir(repo_root, args.rusera_dir)
        sdk = resolve_sdk_home(repo_root, args.android_home)
        log_dir = Path(args.log_dir).expanduser().resolve() if args.log_dir else None
        # 预先解析 NDK，dry-run 也能暴露环境问题
        resolve_ndk(sdk, args.ndk)

        jni_root = repo_root / "app" / "src" / "main" / "jniLibs"
        for abi in abis:
            outputs = run_cargo_build(
                rusera,
                abi,
                crate_keys,
                offline=not args.online,
                jobs=args.jobs,
                dry_run=args.dry_run,
                log_dir=log_dir,
            )
            if args.dry_run:
                for pocket_name, src in outputs.items():
                    print(f"[rust]   将复制 {src} -> {jni_root / abi / pocket_name}")
                continue
            for pocket_name, src in outputs.items():
                dst = jni_root / abi / pocket_name
                changed = copy_atomic(src, dst)
                action = "更新" if changed else "未变"
                print(f"[rust] {abi}/{pocket_name}: {action} <- {src}")
            errors = verify_jni_libs(repo_root, [abi])
            if errors:
                for err in errors:
                    print(f"[jni] FAIL {err}", file=sys.stderr)
                return 2

        if not args.dry_run:
            print_lib_summary(repo_root, abis)
        return 0
    except BuildError as exc:
        print(f"[rust] ERROR {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
