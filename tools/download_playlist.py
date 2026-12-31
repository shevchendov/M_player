# -*- coding: utf-8 -*-
"""M_player 歌单批量下载工具（music_only）

用法（Task 2 实现 CLI 后可用）:
    python tools/download_playlist.py <歌单.txt> [--out DIR] [--browser chrome] [--limit N]

音源: B站搜索 + yt-dlp，抓 bestaudio m4a（普通音质）。仅个人自用。
歌单格式: UTF-8 文本，每行「歌名 - 歌手」或「歌名」。
"""
import random
import re
import sys
import time
from collections import namedtuple
from pathlib import Path

# ---------- 纯逻辑（无网络依赖） ----------

Song = namedtuple("Song", "title artist raw")

_ILLEGAL = re.compile(r'[\\/:*?"<>|]')
_SPACES = re.compile(r"\s+")

# 命中即 −100 的标题黑名单（不分大小写）
BLACKLIST = (
    "翻唱", "cover", "伴奏", "instrumental", "纯音乐", "铃声",
    "剪辑", "教学", "钢琴", "吉他", "改词", "教程",
)
# 命中降权 −20
DEPRIORITIZE = ("live", "现场", "演唱会")


def parse_line(line: str):
    """「歌名 - 歌手」或「歌名」→ Song；空白行 → None。按首个 ' - ' 切分。"""
    text = line.strip()
    if not text:
        return None
    if " - " in text:
        title, artist = text.split(" - ", 1)
        title, artist = title.strip(), artist.strip()
        return Song(title, artist or None, text)
    return Song(text, None, text)


def sanitize_filename(name: str) -> str:
    """过滤 Windows 非法字符，压缩空白，去结尾点/空格，截断 80 字符。"""
    out = _ILLEGAL.sub("", name)
    out = _SPACES.sub(" ", out).strip()
    return out[:80].rstrip(". ")


def score_candidate(title: str, uploader: str, duration_s, song: Song) -> int:
    """候选评分：标题含歌名 +40；UP主或标题含歌手 +30；黑名单 −100；
    live/现场 −20；时长 <60s 或 >900s −50。"""
    score = 0
    flat_title = title.lower().replace(" ", "")
    want_title = song.title.lower().replace(" ", "")
    if want_title and want_title in flat_title:
        score += 40
    if song.artist and song.artist.lower() in (uploader or "").lower():
        score += 30
    elif song.artist and song.artist.lower() in title.lower():
        score += 30
    low = title.lower()
    if any(w in low for w in BLACKLIST):
        score -= 100
    if any(w in low for w in DEPRIORITIZE):
        score -= 20
    if duration_s is not None and (duration_s < 60 or duration_s > 900):
        score -= 50
    return score


# ---------- 网络执行（yt-dlp） ----------

Pick = namedtuple("Pick", "vid title uploader duration_s score")


def _ydl_opts(cookie_browser, cookie_file=None):
    opts = {"quiet": True, "no_warnings": True, "noplaylist": True}
    if cookie_browser:
        opts["cookiesfrombrowser"] = (cookie_browser, None, None, None)
    elif cookie_file:
        opts["cookiefile"] = str(cookie_file)
    return opts


def search_candidates(song: Song, cookie_browser=None, cookie_file=None, n: int = 5):
    """B站搜索前 n 条结果并评分；任何异常（含无结果）→ 空列表，不抛。"""
    try:
        from yt_dlp import YoutubeDL
        query = f"{song.title} {song.artist or ''}".strip()
        opts = _ydl_opts(cookie_browser, cookie_file)
        opts["extract_flat"] = True
        with YoutubeDL(opts) as ydl:
            info = ydl.extract_info(f"bilisearch{n}:{query}", download=False)
        entries = list((info or {}).get("entries") or [])
    except Exception as e:
        print(f"  [搜索异常] {e}")
        return []
    cands = []
    for e in entries[:n]:
        if not e or not e.get("id"):
            continue
        title = e.get("title") or ""
        uploader = e.get("uploader") or e.get("uploader_id") or ""
        dur = e.get("duration")
        url = (e.get("url") or e.get("webpage_url")
               or f"https://www.bilibili.com/video/{e['id']}")
        cands.append(Pick(url, title, uploader, dur,
                          score_candidate(title, uploader, dur, song)))
    return cands


def pick_best(cands):
    """得分最高者（并列取搜索序靠前）；最高分 < 0 视为全是坏候选 → None。"""
    if not cands:
        return None
    best = max(cands, key=lambda c: c.score)
    return best if best.score >= 0 else None


# ---------- 跨源音质比价（2026-12-08，设计三轮评审通过版） ----------

def _max_audio_abr(info):
    """从 yt-dlp extract_info 结果提取最高纯音频码率（kbps，int）；无可用音频流 → None。

    纯逻辑（离线可测）：只认 acodec 有效且 vcodec 为 none/缺省 的流（B 站音频档），
    取 abr（缺则 tbr）最大值。
    """
    abrs = []
    for f in (info or {}).get("formats") or []:
        if not f or f.get("acodec") in (None, "none"):
            continue
        if f.get("vcodec") not in (None, "none"):
            continue
        rate = f.get("abr") or f.get("tbr")
        if rate:
            abrs.append(float(rate))
    return int(max(abrs)) if abrs else None


def probe_quality(pick: Pick, cookie_browser=None, cookie_file=None):
    """探测候选的最高音频码率（kbps）；任何异常 → None（绝不中断主流程，评审二轮铁条）。"""
    try:
        from yt_dlp import YoutubeDL
        url = (pick.vid if pick.vid.startswith("http")
               else f"https://www.bilibili.com/video/{pick.vid}")
        with YoutubeDL(_ydl_opts(cookie_browser, cookie_file)) as ydl:
            info = ydl.extract_info(url, download=False)
        return _max_audio_abr(info)
    except Exception:
        return None


def choose_best(cands, bitrates):
    """跨源择优（评审 R2）：(码率 desc, 评分 desc, 先序)；码率 None 垫底。

    cands 与 bitrates 按位对齐且非空；相同 key 先见者胜（严格 > 保持稳定序）。
    """
    best, best_key = None, None
    for c, b in zip(cands, bitrates):
        key = (b if b is not None else -1, c.score)
        if best is None or key > best_key:
            best, best_key = c, key
    return best


def download(pick: Pick, song: Song, out_dir, cookie_browser=None, cookie_file=None):
    """yt-dlp 抓 bestaudio m4a；成功返回实际落盘路径，失败抛 RuntimeError。"""
    from yt_dlp import YoutubeDL
    base = sanitize_filename(
        f"{song.title} - {song.artist}" if song.artist else song.title)
    if not base:
        base = "untitled"
    opts = _ydl_opts(cookie_browser, cookie_file)
    opts["format"] = "bestaudio[ext=m4a]/bestaudio"
    opts["outtmpl"] = str(Path(out_dir) / (base + ".%(ext)s"))
    try:
        with YoutubeDL(opts) as ydl:
            target_url = (pick.vid if pick.vid.startswith("http")
                          else f"https://www.bilibili.com/video/{pick.vid}")
            info = ydl.extract_info(target_url, download=True)
            path = Path(ydl.prepare_filename(info))
    except Exception as e:
        raise RuntimeError(f"下载失败: {e}") from e
    if not path.exists():
        raise RuntimeError(f"下载后未找到文件: {path}")
    return path


# ---------- 批量主流程 ----------

def run(playlist_path, out_dir=Path(r"D:\Music\music_only"), cookie_browser=None,
        cookie_file=None, limit=None, search_fn=search_candidates, dl_fn=download,
        search_retry_wait=90.0, quality_probe=2, probe_fn=None):
    """跑完整份歌单，返回 {"ok": n, "skip": n, "fail": n}。

    逐首处理：已存在跳过（不占网络、不限速）→ 搜索 → 选最优 → 下载。
    音质比价（评审 R1-R4）：quality_probe>0 时对评分≥0 的前 N 名探测最高音频码率，
    (码率 desc, 评分 desc, 先序) 择优；全部探测失败退回纯评分最优。0 = 关闭（旧行为）。
    审计写 匹配审计.txt；失败行写 失败清单.txt（无失败不写）。
    限速仅在真实联网请求之间（跳过与收尾不等待）。
    """
    out_dir = Path(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    if probe_fn is None:
        probe_fn = probe_quality
    lines = Path(playlist_path).read_text(encoding="utf-8-sig").splitlines()
    songs = [s for s in (parse_line(l) for l in lines) if s]
    if limit is not None:
        songs = songs[:limit]
    total = len(songs)
    counters = {"ok": 0, "skip": 0, "fail": 0}
    audit_lines, fail_lines = [], []
    for i, song in enumerate(songs, 1):
        base = sanitize_filename(
            f"{song.title} - {song.artist}" if song.artist else song.title)
        target = out_dir / f"{base}.m4a"
        if target.exists():
            counters["skip"] += 1
            audit_lines.append(f"{song.raw} -> 已存在，跳过")
            print(f"[{i}/{total}] [跳过] {song.raw}")
            continue
        hit_network = False
        try:
            try:
                cands = search_fn(song, cookie_browser, cookie_file)
            except Exception:
                # 搜索被风控拒绝（如 412）：等一段时间后重试一次
                if search_retry_wait > 0:
                    print(f"[{i}/{total}] [搜索被拒] {song.raw} -> "
                          f"等 {search_retry_wait:.0f}s 重试一次")
                    time.sleep(search_retry_wait)
                cands = search_fn(song, cookie_browser, cookie_file)
            hit_network = True
            pick = pick_best(cands)
            if pick is None:
                counters["fail"] += 1
                audit_lines.append(f"{song.raw} -> 无候选")
                fail_lines.append(f"{song.raw}\t无候选")
                print(f"[{i}/{total}] [失败] {song.raw} -> 无候选")
            else:
                # 跨源音质比价（评审 R1-R4）：评分≥0 的前 N 名探测，码率择优
                bitrate = None
                if quality_probe > 0:
                    qualified = [c for c in cands if c.score >= 0]
                    order = {c.vid: k for k, c in enumerate(cands)}
                    top = sorted(qualified,
                                 key=lambda c: (-c.score, order[c.vid]))[:quality_probe]
                    if top:
                        bitrates = [probe_fn(c, cookie_browser, cookie_file)
                                    for c in top]
                        pick = choose_best(top, bitrates)
                        bitrate = next(
                            (b for c, b in zip(top, bitrates) if c.vid == pick.vid),
                            None)
                path = dl_fn(pick, song, out_dir, cookie_browser, cookie_file)
                mm, ss = divmod(int(pick.duration_s or 0), 60)
                quality_text = f"音质: {bitrate}k" if bitrate is not None else "音质: 未知"
                audit_lines.append(
                    f"{song.raw} -> 命中: {pick.title} | UP: {pick.uploader}"
                    f" | 时长: {mm:02d}:{ss:02d} | 得分: {pick.score}"
                    f" | {quality_text}"
                    f" | 文件: {Path(path).name}")
                counters["ok"] += 1
                print(f"[{i}/{total}] [OK] {song.raw} -> {Path(path).name}"
                      f"（{quality_text}）")
        except Exception as e:
            counters["fail"] += 1
            reason = f"搜索失败: {e}" if not hit_network else f"下载失败: {e}"
            audit_lines.append(f"{song.raw} -> {reason}")
            fail_lines.append(f"{song.raw}\t{reason}")
            print(f"[{i}/{total}] [失败] {song.raw} -> {reason}")
            if not hit_network:
                # 搜索被风控：失败后冷却，避免风控窗口内继续烧请求
                time.sleep(45)
        if i < total:
            time.sleep(random.uniform(10, 15))
    (out_dir / "匹配审计.txt").write_text(
        "\n".join(audit_lines) + ("\n" if audit_lines else ""), encoding="utf-8")
    if fail_lines:
        (out_dir / "失败清单.txt").write_text(
            "\n".join(fail_lines) + "\n", encoding="utf-8")
    print(f"完成：成功 {counters['ok']} / 跳过 {counters['skip']} / "
          f"失败 {counters['fail']}（共 {total}）")
    return counters


# ---------- CLI ----------

def main(argv=None):
    import argparse
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description="歌单批量下载（B站 + yt-dlp，仅个人自用）")
    parser.add_argument("playlist", help="歌单 txt 路径（每行「歌名 - 歌手」或「歌名」）")
    parser.add_argument("--out", default=r"D:\Music\music_only", help="输出目录")
    parser.add_argument("--browser", default=None,
                        choices=["chrome", "edge", "firefox"], help="读取该浏览器的B站登录态")
    parser.add_argument("--cookies", default=None, dest="cookie_file",
                        help="cookies.txt 文件路径（浏览器直读失败时用扩展导出）")
    parser.add_argument("--limit", type=int, default=None, help="只处理前 N 首")
    parser.add_argument("--quality-probe", type=int, default=2, dest="quality_probe",
                        help="音质比价：对评分前 N 名探测最高音质并择优（0=关闭，默认 2）")
    args = parser.parse_args(argv)
    counters = run(Path(args.playlist), Path(args.out),
                   cookie_browser=args.browser, cookie_file=args.cookie_file,
                   limit=args.limit, quality_probe=args.quality_probe)
    return 0 if counters["fail"] == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
