#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""pack_bench.py —— 出包（:app:assembleRelease）墙钟与逐任务耗时基准。

为什么单独一支：`pack_release.py` 是出包**实现**，它的耗时里混着体检、归档、
seeddb 生成等旁路；要判「这次改动到底让构建快了多少」必须只量 Gradle 那一段，
并且逐任务读数要能横向比。Gradle 自带的 `--profile` 只产出 HTML，人眼看不出
「本轮 vs 上轮」的差，这支把它解析成一张表。

三档口径（与 SKILL §2.4 分级表对齐）：
  cold   —— 删掉构建目录后全量构建（等价「换机/clean 后首次出包」）
  warm   —— 不动任何输入直接复跑（等价「只改文档/只改脚本再出包」）
  touch  —— 改一个 Kotlin 源文件后再构建（等价「改了 app 代码」）

用法：
  python devtools/pack_bench.py --case warm
  python devtools/pack_bench.py --case cold --json build/perf/cold.json
  python devtools/pack_bench.py --case touch --file app/src/main/kotlin/.../GameHost.kt

读数只做**相对比较**：本机文件系统单文件创建 ~4-5 ms（与体积无关，实测口径见
`devtools/apk_fat.py` 头注），故同一台机器上的前后差值才是有效证据。
"""

from __future__ import annotations

import argparse
import glob
import html
import json
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

APP_ROOT = Path(__file__).resolve().parent.parent          # eratw-android
REPO_ROOT = APP_ROOT.parent

GRADLE_USER_HOME = Path(r"C:/DSH/eratw-安卓移植计划/.tooling/gradle-home")
TOOLING = Path(r"C:/DSH/eratw-安卓移植计划/.tooling")
GAME_ROOT = Path(r"C:/DSH/eratw-安卓移植计划/eraTW4.981-261116-EAGLOV3")

# 冷档要删的构建目录：只删产物，不删源码与 fixture。
def toolchain_env() -> dict:
    env = dict(os.environ)
    if not env.get("JAVA_HOME"):
        for name in sorted(os.listdir(TOOLING)):
            if name.lower().startswith("jdk-"):
                env["JAVA_HOME"] = str(TOOLING / name)
                break
    env.setdefault("GRADLE_USER_HOME", str(GRADLE_USER_HOME))
    env.setdefault("ANDROID_HOME", r"C:\DSH\android-sdk")
    env.setdefault("ANDROID_SDK_ROOT", env["ANDROID_HOME"])
    env.setdefault("ERATW_GAMEDIR", str(GAME_ROOT))
    env.setdefault("ERATW_CORPUS", str(GAME_ROOT / "ERB"))
    # 注意：这里**不要**设 JAVA_TOOL_OPTIONS（file.encoding 等）——gradle.properties 头注
    # 明说这会让 fork 出的 worker/test executor 按 GBK 读 UTF-8 argfile 直接崩
    # （2026-12-08 实测 :buildSrc:test 全体 executor 秒死，去掉即绿）。
    return env


def gradle_tasks(extra: list[str], fat: bool = True) -> list[str]:
    tasks = [
        "--configure-on-demand",
        ":app:assembleRelease",
        "--parallel",
        "--build-cache",
        "--max-workers=44",
        "--profile",
        "-PeratwBuildStamp=bench",
        "-PeratwErbcCompress",
        f"-PeratwGameRoot={GAME_ROOT}",
    ]
    if fat:
        # 与 pack_release.py 同口径：大块素材后置追加（R3）。
        tasks.append("-PeratwFatApk=1")
    # 与 pack_release.py 同口径：configuration cache（配置复用 70s→9s）。
    # --no-config-cache 可单独做 A/B；--extra 里也能显式给 --configuration-cache/--no-configuration-cache。
    tasks.append("--configuration-cache")
    return tasks + extra


def newest_profile() -> Path | None:
    found = sorted(
        glob.glob(str(APP_ROOT / "build/reports/profile/profile-*.html")),
        key=os.path.getmtime,
    )
    return Path(found[-1]) if found else None


def parse_profile(path: Path) -> dict:
    """把 profile HTML 拆成 summary / configuration / 逐任务三块。"""
    text = path.read_text(encoding="utf-8", errors="replace")

    def section(name: str) -> str:
        m = re.search(rf"<h2>{re.escape(name)}</h2>(.*?)(?=<h2>|$)", text, re.S)
        return m.group(1) if m else ""

    def rows(block: str) -> list[list[str]]:
        out = []
        for tr in re.findall(r"<tr[^>]*>(.*?)</tr>", block, re.S):
            cells = [
                html.unescape(re.sub(r"<[^>]+>", "", c)).strip()
                for c in re.findall(r"<t[dh][^>]*>(.*?)</t[dh]>", tr, re.S)
            ]
            if len(cells) >= 2:
                out.append(cells)
        return out

    def seconds(token: str) -> float | None:
        token = token.strip()
        m = re.fullmatch(r"([\d.]+)\s*(ms|s|m)\b.*", token)
        if not m:
            return None
        val = float(m.group(1))
        unit = m.group(2)
        return val / 1000.0 if unit == "ms" else val * 60.0 if unit == "m" else val

    summary = {}
    for cells in rows(section("Summary")):
        if len(cells) >= 2:
            sec = seconds(cells[1])
            if sec is not None:
                summary[cells[0]] = sec

    tasks = []
    for cells in rows(section("Task Execution")):
        if len(cells) < 2:
            continue
        sec = seconds(cells[1])
        if sec is None:
            continue
        result = cells[2] if len(cells) > 2 else ""
        if result == "(total)":
            continue
        tasks.append({"task": cells[0], "seconds": round(sec, 2), "result": result})
    tasks.sort(key=lambda t: -t["seconds"])

    config = {}
    for cells in rows(section("Configuration")):
        if len(cells) >= 2:
            sec = seconds(cells[1])
            if sec is not None:
                config[cells[0]] = round(sec, 2)

    return {"summary": summary, "tasks": tasks, "configuration": config}


def run_case(case: str, touch: str, extra: list[str], log_dir: Path, fat: bool = True) -> dict:
    if case == "cold":
        # 用 Gradle 自己的 clean 而不是 rmtree：一是「冷构建」的定义本来就该是 clean，
        # 二是十万级文件的批量删除在受管环境里要人工确认，clean 走的是 Gradle 的删除通道。
        print("[bench] gradlew clean")
        wrapper = str(APP_ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"))
        clean = [wrapper, "clean", "-q"]
        subprocess.run(clean, cwd=str(APP_ROOT), env=toolchain_env())
        # 各模块的 build 目录不归根项目 clean 管（子项目要显式点名才一起清），
        # 逐个 clean 一遍，否则「冷」只冷了一半。模块名从 settings.gradle.kts 的 include
        # 清单取——不能拿「子目录里的 build.gradle.kts」数：会把仓根自己（eratw-android/）
        # 也当成子项目，:eratw-android:clean 不存在 ⇒ clean 直接 BUILD FAILED（2026-12-08 实测）。
        mods = re.findall(r'^include\("(:[^"]+)"\)',
                          (APP_ROOT / "settings.gradle.kts").read_text("utf-8"), re.M)
        if mods:
            subprocess.run([wrapper, "clean"] + [f"{m}:clean" for m in mods] + ["-q"],
                           cwd=str(APP_ROOT), env=toolchain_env())
    log_dir.mkdir(parents=True, exist_ok=True)
    if case == "touch":
        if not touch:
            raise SystemExit("--case touch 需要 --file <相对仓根的 Kotlin 文件>")
        path = REPO_ROOT / touch
        if not path.is_file():
            raise SystemExit(f"要 touch 的文件不存在：{path}")
        # 只改 mtime 没用：Gradle/Kotlin 的增量键是**内容哈希**，mtime 变化整个编译段
        # 照样 UP-TO-DATE（2026-12-08 实测 touch 档量出 12s 全缓存假读数）。必须真改
        # 内容：追加一行注释，构建完在 finally 里还原字节 —— 原文一定回到磁盘。
        original = path.read_bytes()
        path.write_bytes(original + f"\n// PACK-BENCH-NOOP {time.strftime('%Y%m%d-%H%M%S')}\n".encode("utf-8"))
        print(f"[bench] 内容注入 {path}（构建后还原）")
        restore = True
    else:
        restore = False
    log = log_dir / f"{case}-{time.strftime('%Y%m%d-%H%M%S')}.log"
    cmd = [str(APP_ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew"))] + gradle_tasks(extra, fat)
    print(f"[bench] {case}: {' '.join(cmd)}")
    started = time.time()
    try:
        with open(log, "wb") as fh:
            proc = subprocess.run(cmd, cwd=str(APP_ROOT), env=toolchain_env(),
                                  stdout=fh, stderr=subprocess.STDOUT)
        wall = time.time() - started
        result = {"case": case, "exit": proc.returncode, "wall": round(wall, 2), "log": str(log)}
        prof = newest_profile()
        if prof and prof.stat().st_mtime >= started - 5:
            result["profile"] = str(prof)
            result.update(parse_profile(prof))
        return result
    finally:
        if restore:
            path.write_bytes(original)
            print(f"[bench] 已还原 {path}")


def print_result(res: dict, top: int) -> None:
    print(f"\n=== {res['case']}  exit={res['exit']}  wall={res['wall']}s ===")
    summary = res.get("summary") or {}
    for key in ("Total Build Time", "Startup", "Configuring Projects",
                "Task Execution", "Artifact Transforms"):
        if key in summary:
            print(f"  {key:24s} {summary[key]:8.1f}s")
    tasks = res.get("tasks") or []
    if tasks:
        print(f"  {'任务':52s} {'耗时':>9s}  结果")
        for t in tasks[:top]:
            print(f"  {t['task']:52s} {t['seconds']:8.1f}s  {t['result']}")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--case", default="warm", choices=["cold", "warm", "touch"])
    ap.add_argument("--file", default="", help="--case touch 时要 touch 的仓内相对路径")
    ap.add_argument("--json", default="", help="把读数写成 JSON")
    ap.add_argument("--top", type=int, default=18)
    ap.add_argument("--extra", default="", help="追加给 gradle 的参数（空格分隔）")
    ap.add_argument("--no-fat", action="store_true", help="不传 -PeratwFatApk（走 AGP 单链，做 A/B 用）")
    ap.add_argument("--no-config-cache", action="store_true", help="不传 --configuration-cache（做 A/B 用）")
    args = ap.parse_args()

    extra = [t for t in args.extra.split() if t]
    if args.no_config_cache:
        extra.append("--no-configuration-cache")
    res = run_case(args.case, args.file, extra, APP_ROOT / "build/perf", fat=not args.no_fat)
    print_result(res, args.top)
    if args.json:
        out = Path(args.json)
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"[bench] 读数已写 {out}")
    return 0 if res["exit"] == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
