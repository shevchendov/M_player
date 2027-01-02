#!/usr/bin/env python3
r"""候选池批量预下载到暂存区（2026-12-31 三轮评审定稿：预下载缓存池模式）。

定位：供给侧跑批器——把策展清单一次性下载到暂存区（MusicFolder 外，Navidrome 不扫），
与每日上架解耦；跑完后每日流水线只做「暂存区取件」，B站风控与每日更新彻底无关。

排除（不重复劳动）：
  - 暂存区已有（断点续跑：中断后重跑自动跳过）
  - history.json 已推（30 天冷却内不重推，无需预下）
  - 曲库已有（D:\navidrome\music 递归）
分批：每批 BATCH 首调 download_playlist.py（10-15s 间隔/412 退避/音质择优全内置），
      批间休眠；全部批完成后失败统一重试 RETRY_ROUNDS 轮（轮间冷却）。
产物：暂存区 .m4a 文件本体（取件按文件名直查，无需 manifest）+
      logs/pool_missing.txt 终败清单（供策展端剔除池）。

跑法：笔记本本地后台（start /b），SSH 即返；日志重定向 logs/pool_download.log。
"""
from __future__ import annotations

import json
import subprocess
import sys
import time
from datetime import date, timedelta
from pathlib import Path

# ssh/cmd 控制台 GBK：模块加载时强制 UTF-8 输出（与 daily_pipeline 同款修复，防 UnicodeEncodeError）
if sys.stdout.encoding and sys.stdout.encoding.lower() not in ("utf-8", "utf8"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

HERE = Path(__file__).resolve().parent          # scripts/
BASE = HERE.parent                              # daily-recommend/
LOGS = BASE / "logs"
POOL_PATH = HERE / "candidate_pool.tsv"
HISTORY = BASE / "history.json"
STORAGE = Path(r"D:\navidrome\pool_storage")
MUSIC_ROOT = Path(r"D:\navidrome\music")
COOKIE = BASE / "cookies_login.txt"
TOOL = HERE / "download_playlist.py"

BATCH = 250
RETRY_ROUNDS = 2
BATCH_SLEEP_SEC = 60
RETRY_SLEEP_SEC = 120


def log(msg: str) -> None:
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)


def norm(s: str) -> str:
    """轻归一化（与选歌器 norm_name 同思路：去空白/标点+小写）。"""
    import re
    return re.sub(r"[\s\(\)（）\[\]【】「」『』·・！!？?\-—~～&＆',，。.]+", "", s).lower()


def load_pool() -> list[str]:
    rows = []
    for line in POOL_PATH.read_text(encoding="utf-8").splitlines():
        parts = line.split("\t")
        if len(parts) >= 5 and parts[0].strip():
            rows.append(parts[0].strip())
    return rows


def excluded_names() -> set:
    """排除集：暂存区已有 + 已推（冷却内）+ 曲库已有（全部按归一化文件名）。"""
    excl = set()
    if STORAGE.exists():
        excl.update(norm(p.stem) for p in STORAGE.glob("*.m4a"))
    if HISTORY.exists():
        data = json.loads(HISTORY.read_text(encoding="utf-8"))
        cutoff = date.today() - timedelta(days=30)
        for day_str, names in data.get("days", {}).items():
            try:
                if date.fromisoformat(day_str) >= cutoff:
                    excl.update(norm(n) for n in names)
            except ValueError:
                continue
    if MUSIC_ROOT.exists():
        excl.update(norm(p.stem) for p in MUSIC_ROOT.rglob("*.m4a"))
    return excl


def run_batch(batch: list[str], tag: str) -> list[str]:
    """跑一批，返回失败名列表（读工具写在暂存区的失败清单.txt）。"""
    LOGS.mkdir(parents=True, exist_ok=True)
    tmp = LOGS / "pool_batch.txt"
    tmp.write_text("\n".join(batch) + "\n", encoding="utf-8")
    fail_file = STORAGE / "失败清单.txt"
    fail_file.unlink(missing_ok=True)
    log(f"[{tag}] 批量下载 {len(batch)} 首…")
    r = subprocess.run(
        [sys.executable, str(TOOL), str(tmp), "--out", str(STORAGE), "--cookies", str(COOKIE)],
        capture_output=True, timeout=6 * 3600, encoding="utf-8", errors="replace",
    )
    tail = ((r.stdout or "") + (r.stderr or ""))[-300:]
    log(f"[{tag}] 完成: {tail.replace(chr(10), ' | ')}")
    if fail_file.exists():
        names = [l.split("\t")[0].strip() for l in
                 fail_file.read_text(encoding="utf-8").splitlines() if l.strip()]
        fail_file.unlink(missing_ok=True)
        return list(dict.fromkeys(names))
    return []


def main() -> int:
    if not POOL_PATH.exists():
        print(f"[pool] 池文件不存在: {POOL_PATH}")
        return 1
    excl = excluded_names()
    todo = [n for n in load_pool() if norm(n) not in excl]
    log(f"[pool] 池 {len(load_pool())} → 待预下 {len(todo)}（排除 {len(load_pool())-len(todo)}）")
    if not todo:
        log("[pool] 无待预下，直接收尾")
        (LOGS / "pool_missing.txt").write_text("", encoding="utf-8")
        return 0

    failed_all: dict[str, None] = {}
    for i in range(0, len(todo), BATCH):
        batch = todo[i:i + BATCH]
        for name in run_batch(batch, f"批{i//BATCH+1}"):
            failed_all[name] = None
        time.sleep(BATCH_SLEEP_SEC)
    log(f"[pool] 首轮完成，失败 {len(failed_all)}，进入重试")

    # 重试轮（412 风控多为冷却型，隔时重试可收回大部分）
    for round_no in range(1, RETRY_ROUNDS + 1):
        if not failed_all:
            break
        time.sleep(RETRY_SLEEP_SEC)
        retry = list(failed_all)
        log(f"[pool] 重试轮 {round_no}：{len(retry)} 首")
        got_fail = run_batch(retry, f"重试{round_no}")
        for name in retry:
            if name in got_fail:
                continue
            failed_all.pop(name, None)
    # 终败剔除清单（策展端据此从池删除）
    (LOGS / "pool_missing.txt").write_text("\n".join(failed_all) + "\n", encoding="utf-8")
    done = len([p for p in STORAGE.glob("*.m4a")])
    log(f"[pool] ===== 预下载完成：暂存区 {done} 首，终败剔除 {len(failed_all)} =====")
    return 0


if __name__ == "__main__":
    sys.exit(main())
