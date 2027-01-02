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
import re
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
RETAIN_DAYS = 7          # 兜底值；实际读 user_profile.json「下架天数」
DL_TIMEOUT_SEC = 90 * 60
# 预下载缓存池(2026-12-31 三轮评审定稿):策展/下载/上架三解耦
POOL_STORAGE = Path(r"D:\navidrome\pool_storage")
WATERMARK_DAYS = 45      # 兜底值；实际读 user_profile.json「水位线天数」

sys.path.insert(0, str(HERE))
from download_playlist import sanitize_filename  # 与下载工具同款文件名清洗,取件名严格一致
from daily_recommend import norm_name, load_profile, PROFILE_PATH


def profile_val(key: str, fallback):
    """读画像单值（2027-01-02 配置化定稿：下架期/水位线与选歌同源 user_profile.json，
    消掉「pipeline 硬编码 7 天、json 改了不生效」的两处不同源）。坏/缺回落 fallback。"""
    try:
        return load_profile(PROFILE_PATH).get(key, fallback)
    except Exception:
        return fallback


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


def nd_playlist_delete_all(token: str) -> int:
    """删除所有同名「每日推荐」歌单，返回删除数。

    背景(2027-01-02 修)：Navidrome 0.66 的 createPlaylist(existingPlaylistId)
    实测是**复制建新不删旧**——每次流水线覆盖写都堆一个新同名歌单，而
    app getPlaylists 按名取第一个(最旧)→ 永远显示最旧清单。改为先删光再建。
    """
    req = urllib.request.Request(f"{BASE}/api/playlist?_end=200&_start=0",
                                 headers={"x-nd-authorization": f"Bearer {token}"})
    stale = [pl["id"] for pl in json.loads(urllib.request.urlopen(req, timeout=30).read())
             if pl.get("name") == PLAYLIST_NAME]
    n = 0
    for pid in stale:
        params = {"u": _nd_user(), "t": _nd_token(token[:16]), "s": "dailysalt",
                  "v": "1.16.1", "c": "dailyRecommend", "f": "json", "id": pid}
        urllib.request.urlopen(f"{BASE}/rest/deletePlaylist?{urllib.parse.urlencode(params)}",
                               timeout=30).read()
        n += 1
    if n:
        log(f"清理同名旧歌单 {n} 个")
    return n


def nd_playlist_replace(token: str, song_ids: list[str]) -> str:
    """覆盖写歌单(2027-01-02 修)：先删光同名 → 全新建（不用 existingPlaylistId，
    那会复制堆积旧歌单）。"""
    nd_playlist_delete_all(token)
    params = {"u": _nd_user(), "t": _nd_token(token[:16]), "s": "dailysalt",
              "v": "1.16.1", "c": "dailyRecommend", "f": "json", "name": PLAYLIST_NAME}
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

def step_fulfill(names: list[str]) -> list[str]:
    """取件（预下载缓存池模式）：暂存区复制 → daily；缺的回源下载（多轮补漏兜底）。

    正常路径零下载（池先跑批预下），每日上架与 B站风控彻底解耦。
    返回今日清单中已落实的**原始清单名**（冷却档案/写歌单都用原始名）。
    """
    copied, fulfilled, missing = 0, [], []
    for n in names:
        fname = f"{sanitize_filename(n)}.m4a"
        dst = MUSIC_DAILY / fname
        if dst.exists():
            fulfilled.append(n)
            continue
        src = POOL_STORAGE / fname
        if src.exists():
            shutil.copy2(src, dst)
            copied += 1
            fulfilled.append(n)
        else:
            missing.append(n)
    log(f"取件：暂存区复制 {copied}，已存在 {len(fulfilled)-copied}，池缺 {len(missing)}")
    if missing:
        # 回源兜底（池缺货/终败剔除歌）：写清单走既有多轮补漏
        src_list = HERE / "backfill_list.txt"
        src_list.write_text("\n".join(missing) + "\n", encoding="utf-8")
        step_download_backfill(src_list)
        for n in missing:
            if (MUSIC_DAILY / f"{sanitize_filename(n)}.m4a").exists():
                fulfilled.append(n)
    return fulfilled


def step_download_backfill(today_list: Path) -> list[Path]:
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


def step_wait_scan(token: str, wanted_fnames: set) -> int:
    """轮询等待 Navidrome 扫描入库（按**今日文件名集合**精确确认）。

    实测(2026-12-31)：/api/song 返回的 path 是相对 MusicFolder 的路径
    （如 daily\\xxx.m4a），按相对形态归一后匹配,不能用绝对前缀。
    按名集合而非 daily 总数：daily 里还有前几日未下架的文件，总数比对会误判。
    """
    deadline = time.time() + SCAN_TIMEOUT_SEC
    while time.time() < deadline:
        songs = nd_songs(token)
        seen = {Path(s.get("path") or "").name for s in songs
                if "daily/" in (s.get("path") or "").replace("\\", "/").lower()}
        cnt = len(seen & wanted_fnames)
        if cnt >= len(wanted_fnames):
            log(f"扫描确认：今日 {cnt}/{len(wanted_fnames)} 入库")
            return cnt
        log(f"等待扫描… 今日可见 {cnt}/{len(wanted_fnames)}")
        time.sleep(30)
    log("扫描等待超时（按当前可见量继续）")
    return -1


def _match_key(s: str) -> str:
    """歌单匹配键：仅保留字母/数字/汉字（\\W 与下划线全去，Unicode 下汉字保留）。

    比裸 lower 强：对唱歌「A/B」清单名 vs Windows 文件名「A＆B」（sanitize 改写
    `/`）等标点差异全兜住——「罗大佑/张艾嘉」与「罗大佑＆张艾嘉」归同键。
    """
    return re.sub(r"[\W_]+", "", s).lower()


def step_write_playlist(token: str, names: list[str]) -> int:
    """清单 → 曲目 id（强归一化名字匹配）→ 覆盖写「每日推荐」歌单。返回写入数。"""
    songs = nd_songs(token)
    by_name = {}
    for s in songs:
        stem = Path(s.get("path") or "").stem
        by_name[_match_key(stem)] = s["id"]
    ids, missed = [], []
    for n in names:
        sid = by_name.get(_match_key(n))
        (ids.append(sid) if sid else missed.append(n))
    if missed:
        log(f"未匹配到 id {len(missed)} 首（未入库/命名差异）: {missed[:3]}...")
    if not ids:
        log("无可用曲目，跳过写歌单")
        return 0
    new_id = nd_playlist_replace(token, ids)
    log(f"歌单「{PLAYLIST_NAME}」已覆盖写入 {len(ids)} 首（id={new_id}）")
    return len(ids)


def step_retire() -> list[str]:
    r"""下架：daily\ 内 mtime 超 retain_days 的文件 → archive\（keep.txt 命中的跳过）。

    缓存池模式下暂存区有原件：直接删工作副本（archive 不再累积增长）；
    暂存区没有的（旧模式歌/回源歌）保持移 archive 兼容。
    """
    ARCHIVE.mkdir(parents=True, exist_ok=True)
    keep = set()
    if KEEP.exists():
        keep = {l.strip() for l in KEEP.read_text(encoding="utf-8").splitlines() if l.strip()}
    retain = profile_val("下架天数", RETAIN_DAYS)
    cutoff = time.time() - retain * 86400
    moved = []
    for p in sorted(MUSIC_DAILY.glob("*.m4a")):
        if p.stat().st_mtime >= cutoff or p.name in keep:
            continue
        if (POOL_STORAGE / p.name).exists():
            p.unlink()
        else:
            shutil.move(str(p), str(ARCHIVE / p.name))
        moved.append(p.name)
    if moved:
        log(f"下架 {len(moved)} 首: {moved[:3]}...")
    else:
        log("无到期下架")
    return moved


def step_watermark() -> int:
    """水位线保供（三轮评审定稿）：暂存区「未推过」件数 → 可支撑天数。

    低于 [WATERMARK_DAYS] 天写告警 flag（automation 巡检读 flag 触发续池，
    水位驱动而非定时——余量结构性 >45 天，永不断供）；回到水位上自动清 flag。
    """
    if not POOL_STORAGE.exists():
        log("⚠️ 暂存区不存在，水位告警")
        (HERE.parent / "pool_low_watermark.flag").write_text("0", encoding="utf-8")
        return 0
    pushed: set = set()
    if HISTORY.exists():
        data = json.loads(HISTORY.read_text(encoding="utf-8"))
        for day_names in data.get("days", {}).values():
            pushed.update(norm_name(n) for n in day_names)
    watermark = profile_val("水位线天数", WATERMARK_DAYS)
    fresh = sum(1 for p in POOL_STORAGE.glob("*.m4a") if norm_name(p.stem) not in pushed)
    days_left = fresh // COUNT
    log(f"水位线：暂存区可用 {fresh} 首 ≈ {days_left} 天")
    flag = HERE.parent / "pool_low_watermark.flag"
    if days_left < watermark:
        flag.write_text(str(days_left), encoding="utf-8")
        log(f"⚠️ 低于 {watermark} 天水位，写告警 flag（触发续池）")
    else:
        flag.unlink(missing_ok=True)
    return days_left


def step_history(names: list[str], failed: list[str]) -> None:
    """当天档案**覆盖**语义（选歌 seed 幂等，重跑同一天结果相同）——
    extend 会把补跑变成重复记录，冷却比对虽然 set 化无害但脏数据。"""
    data = json.loads(HISTORY.read_text(encoding="utf-8")) if HISTORY.exists() else {"days": {}}
    data.setdefault("days", {})[date.today().isoformat()] = list(names)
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

    # 2. 取件（暂存区复制优先，缺才回源）——预下载缓存池模式
    fulfilled = step_fulfill(names)
    log(f"取件完成：今日落实 {len(fulfilled)}/{len(names)}")

    # 3. 等扫描（按今日文件名集合精确确认）+ 4. 写歌单
    token = nd_login()
    today_fnames = {f"{sanitize_filename(n)}.m4a" for n in fulfilled}
    step_wait_scan(token, today_fnames)
    written = step_write_playlist(token, fulfilled)

    # 5. 下架 + 6. 水位线 + 7. 档案
    retired = step_retire()
    step_watermark()
    failed = [n for n in names if n not in fulfilled]
    step_history(fulfilled, failed)
    log(f"===== 流水线完成：入歌单 {written}，下架 {len(retired)}，缺 {len(failed)} =====")
    return 0


if __name__ == "__main__":
    sys.exit(main())
