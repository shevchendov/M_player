#!/usr/bin/env python3
r"""每日推荐全流水线编排（笔记本每日 05:00 任务计划入口）。

流程：选歌 → B站下载（多轮补漏 ≤5）→ 等入库 → 写 Navidrome 歌单「每日推荐」
      → 下架 7 天前推荐歌（keep.txt 保护）→ 档案 history.json + 日志。

部署：D:\navidrome\daily-recommend\scripts\（与 download_playlist.py 同目录）。
凭据：Navidrome 账密从本机 local.properties 读，不进代码仓库；B站 cookie 相对路径。
幂等：同日重跑 → 选歌同清单（日期种子）→ 已落盘文件自动跳过（工具内置）→
      歌单覆盖写（原子），可安全重放。
"""
from __future__ import annotations

import json
import shutil
import subprocess
import sys
import time
import urllib.request
import urllib.parse
from datetime import date, datetime, timedelta
from pathlib import Path

# ssh/cmd 控制台 GBK：模块加载时强制 UTF-8 输出（skill 固化经验），防 UnicodeEncodeError
if sys.stdout.encoding and sys.stdout.encoding.lower() not in ("utf-8", "utf8"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

HERE = Path(__file__).resolve().parent
NAV_DIR = Path(r"D:\navidrome")
MUSIC_DAILY = NAV_DIR / "music" / "daily"
MUSIC_ROOT = NAV_DIR / "music"
ARCHIVE = HERE.parent / "archive"
LOGS = HERE.parent / "logs"
HISTORY = HERE.parent / "history.json"
KEEP = HERE.parent / "keep.txt"
COOKIE = HERE.parent / "cookies_login.txt"
# 凭据文件随脚本部署(部署时 scp 到 D:\navidrome\daily-recommend\local.properties,不进对话明文)
LOCAL_PROPS = HERE.parent / "local.properties"

BASE = "http://127.0.0.1:4533"
PLAYLIST_NAME = "每日推荐"
COUNT = 30
MAX_ROUNDS = 5
SCAN_TIMEOUT_SEC = 600
RETAIN_DAYS = 7
DL_TIMEOUT_SEC = 90 * 60


def log(msg: str) -> None:
    print(f"[{datetime.now().strftime('%H:%M:%S')}] {msg}", flush=True)


# ---------- Navidrome 原生 API ----------

def nd_login() -> str:
    props = {}
    for line in LOCAL_PROPS.read_text(encoding="utf-8").splitlines():
        if "=" in line and not line.startswith("#"):
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()
    body = json.dumps({"username": props["SUBSONIC_USER"], "password": props["SUBSONIC_PASSWORD"]}).encode()
    req = urllib.request.Request(f"{BASE}/auth/login", data=body, headers={"Content-Type": "application/json"})
    return json.loads(urllib.request.urlopen(req, timeout=30).read())["token"]


def nd_songs(token: str) -> list:
    req = urllib.request.Request(f"{BASE}/api/song?_end=5000&_start=0",
                                 headers={"x-nd-authorization": f"Bearer {token}"})
    return json.loads(urllib.request.urlopen(req, timeout=120).read())


def nd_playlist_find(token: str) -> dict | None:
    """按名找歌单（Navidrome 原生 /api/playlist）。"""
    req = urllib.request.Request(f"{BASE}/api/playlist?_end=200&_start=0",
                                 headers={"x-nd-authorization": f"Bearer {token}"})
    for pl in json.loads(urllib.request.urlopen(req, timeout=30).read()):
        if pl.get("name") == PLAYLIST_NAME:
            return pl
    return None


def nd_playlist_replace(token: str, playlist: dict | None, song_ids: list[str]) -> str:
    """原子覆盖写歌单：Subsonic createPlaylist(existingPlaylistId) 更新 / 无则新建。"""
    salt, ck = "dailysalt", token[:16]
    params = {"u": _nd_user(), "t": _nd_token(ck), "s": salt, "v": "1.16.1", "c": "dailyRecommend",
              "f": "json", "name": PLAYLIST_NAME, "existingPlaylistId": playlist["id"] if playlist else ""}
    q = urllib.parse.urlencode(params, doseq=True)
    for sid in song_ids:
        q += "&songId=" + urllib.parse.quote(sid)
    url = f"{BASE}/rest/createPlaylist?{q}"
    resp = json.loads(urllib.request.urlopen(url, timeout=60).read())
    sub = resp.get("subsonic-response", {})
    if sub.get("status") != "ok":
        raise RuntimeError(f"createPlaylist 失败: {json.dumps(sub, ensure_ascii=False)[:300]}")
    return sub["playlist"]["id"]


def _nd_user() -> str:
    props = {}
    for line in LOCAL_PROPS.read_text(encoding="utf-8").splitlines():
        if "=" in line and not line.startswith("#"):
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()
    return props["SUBSONIC_USER"]


def _nd_token(password_md5_base: str) -> str:
    import hashlib
    props = {}
    for line in LOCAL_PROPS.read_text(encoding="utf-8").splitlines():
        if "=" in line and not line.startswith("#"):
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()
    salted = props["SUBSONIC_PASSWORD"] + "dailysalt"
    return hashlib.md5(salted.encode()).hexdigest()


# ---------- 流水线各步 ----------

def step_download(today_list: Path) -> list[Path]:
    """调 download_playlist.py 多轮补漏（≤5 轮），返回今日成功落盘文件。"""
    script = HERE / "download_playlist.py"
    fail_file = MUSIC_DAILY / "失败清单.txt"  # 工具把失败清单写到 out_dir(实测 L283)
    rounds, final_fail = 0, []
    while rounds < MAX_ROUNDS:
        rounds += 1
        src = HERE / "today_list.txt" if rounds == 1 else HERE / "playlist_fail.txt"
        if not src.exists() or not src.read_text(encoding="utf-8").strip():
            break
        fail_file.unlink(missing_ok=True)  # 工具失败才写:先清旧防残留误判
        log(f"下载第 {rounds} 轮：{src.name}")
        r = subprocess.run(
            [sys.executable, str(script), str(src),
             "--out", str(MUSIC_DAILY), "--cookies", str(COOKIE)],
            capture_output=True, text=True, timeout=DL_TIMEOUT_SEC, encoding="utf-8", errors="replace",
        )
        tail = (r.stdout or "")[-500:]
        log(f"  轮次输出尾部: {tail.replace(chr(10), ' | ')}")
        if not fail_file.exists():
            final_fail = []
            break
        names = list(dict.fromkeys(
            l.split("\t")[0].strip() for l in fail_file.read_text(encoding="utf-8").splitlines() if l.strip()
        ))
        if not names:
            final_fail = []
            break
        final_fail = names
        (HERE / "playlist_fail.txt").write_text("\n".join(names) + "\n", encoding="utf-8")
        time.sleep(45)  # 失败冷却（skill 固化：避免烧请求）
    (HERE / "playlist_fail.txt").unlink(missing_ok=True)
    for txt in MUSIC_DAILY.glob("*.txt"):
        txt.unlink(missing_ok=True)  # 工具审计/失败清单落在曲库目录,收尾清干净(不入库但留赃物)
    if final_fail:
        log(f"顽固失败 {len(final_fail)} 首（隔天不重推，滚入下次排除）: {final_fail[:5]}...")
    return sorted(MUSIC_DAILY.glob("*.m4a"), key=lambda p: p.stat().st_mtime)


def step_wait_scan(token: str, wanted: int) -> int:
    """轮询等待 Navidrome 扫描入库（今日 daily 文件数 vs API 可见数）。

    实测(2026-12-31)：/api/song 返回的 path 是相对 MusicFolder 的路径
    （如 daily\\xxx.m4a），按相对形态归一后匹配,不能用绝对前缀。
    """
    deadline = time.time() + SCAN_TIMEOUT_SEC
    while time.time() < deadline:
        songs = nd_songs(token)
        cnt = sum(1 for s in songs if "daily/" in (s.get("path") or "").replace("\\", "/").lower())
        if cnt >= wanted:
            log(f"扫描确认：daily 入库 {cnt}/{wanted}")
            return cnt
        log(f"等待扫描… daily 可见 {cnt}/{wanted}")
        time.sleep(30)
    log("扫描等待超时（按当前可见量继续）")
    return -1


def step_write_playlist(token: str, names: list[str]) -> int:
    """清单 → 曲目 id（文件名匹配）→ 覆盖写「每日推荐」歌单。返回写入数。"""
    songs = nd_songs(token)
    by_name = {}
    for s in songs:
        stem = Path(s.get("path") or "").stem
        by_name[stem.strip().lower()] = s["id"]
    ids, missed = [], []
    for n in names:
        sid = by_name.get(n.strip().lower())
        (ids.append(sid) if sid else missed.append(n))
    if missed:
        log(f"未匹配到 id {len(missed)} 首（未入库/命名差异）: {missed[:3]}...")
    if not ids:
        log("无可用曲目，跳过写歌单")
        return 0
    pl = nd_playlist_find(token)
    new_id = nd_playlist_replace(token, pl, ids)
    log(f"歌单「{PLAYLIST_NAME}」已覆盖写入 {len(ids)} 首（id={new_id}）")
    return len(ids)


def step_retire() -> list[str]:
    r"""下架：daily\ 内 mtime 超 retain_days 的文件 → archive\（keep.txt 命中的跳过）。"""
    ARCHIVE.mkdir(parents=True, exist_ok=True)
    keep = set()
    if KEEP.exists():
        keep = {l.strip() for l in KEEP.read_text(encoding="utf-8").splitlines() if l.strip()}
    cutoff = time.time() - RETAIN_DAYS * 86400
    moved = []
    for p in sorted(MUSIC_DAILY.glob("*.m4a")):
        if p.stat().st_mtime >= cutoff or p.name in keep:
            continue
        dest = ARCHIVE / p.name
        shutil.move(str(p), str(dest))
        moved.append(p.name)
    if moved:
        log(f"下架 {len(moved)} 首 → archive: {moved[:3]}...")
    else:
        log("无到期下架")
    return moved


def step_history(names: list[str], failed: list[str]) -> None:
    data = json.loads(HISTORY.read_text(encoding="utf-8")) if HISTORY.exists() else {"days": {}}
    data["days"].setdefault(date.today().isoformat(), []).extend(names)
    data.setdefault("failed_log", {})[date.today().isoformat()] = failed
    HISTORY.write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")


def main() -> int:
    LOGS.mkdir(parents=True, exist_ok=True)
    today = date.today().isoformat()
    log(f"===== 每日推荐流水线开始 {today} =====")

    # 1. 选歌（确定性：日期种子）
    r = subprocess.run([sys.executable, str(HERE / "daily_recommend.py"), str(MUSIC_ROOT), str(HERE)],
                       capture_output=True, text=True, timeout=300, encoding="utf-8", errors="replace")
    log((r.stdout or r.stderr or "").strip())
    if r.returncode != 0:
        log("选歌失败，流水线终止")
        return 1
    names = [l.strip() for l in (HERE / "today_list.txt").read_text(encoding="utf-8").splitlines() if l.strip()]
    if not names:
        log("今日清单为空（池耗尽？），终止")
        return 2

    # 2. 下载（多轮补漏）
    files = step_download(HERE / "today_list.txt")
    got_names = [p.stem for p in files]
    failed = [n for n in names if n not in got_names]
    log(f"下载完成：成功 {len(got_names)}/{len(names)}")

    # 3. 等扫描 + 4. 写歌单
    token = nd_login()
    step_wait_scan(token, len(got_names))
    written = step_write_playlist(token, got_names)

    # 5. 下架 + 6. 档案
    retired = step_retire()
    step_history(got_names, failed)
    log(f"===== 流水线完成：入歌单 {written}，下架 {len(retired)}，失败 {len(failed)} =====")
    return 0


if __name__ == "__main__":
    sys.exit(main())
