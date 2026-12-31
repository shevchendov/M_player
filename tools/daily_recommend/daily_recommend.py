#!/usr/bin/env python3
"""每日推荐选歌器（纯画像因子驱动，服务器侧 2026-12-31 设计定稿）。

输入：
  candidate_pool.tsv   候选池（TSV：歌名 - 歌手 \\t 语种 \\t 年代 \\t 风格 \\t 情绪）
  user_profile.json    画像 + 因子权重（lang_quota 可调 = 因子表驱动，加因子不改核心）
  history.json         已推历史 {"days": {"YYYY-MM-DD": ["歌名 - 歌手", ...]}}
  --music-dir          曲库目录（排除曲库已有歌；daily 子目录 = 推荐落盘区）
输出：
  today_list.txt       今日清单（每行「歌名 - 歌手」，给 download_playlist.py）
  today_detail.json    推荐明细（配额/得分/排除统计，可追溯）

因子体系（复审定稿）：
  语种配额   画像地区先验（广州 → 粤 .35 / 国 .40 / 英 .15 / 日 .10）+ 日期种子 ±抖动
  年代窗口   1989 生 → 童年窗 1994-2004 ×1.4 + 青春窗 2004-2014 ×1.5；1980s ×1.0 经典保底；
             其余 ×0.8-1.0
  情绪场景   恋爱中 → 情歌 ×1.1
  教育弱先验 本科 → 民谣 ×1.05
排除：
  - 曲库已有（文件名归一化精确匹配，含 daily 子目录）
  - 已推历史（30 天冷却；某语种桶不足时自动放宽 15/7/0 天，保供优先）
确定性：
  seed = 当天日期 → 同一天重跑产出同一清单（幂等，可追溯可重放）
"""
from __future__ import annotations

import json
import random
import re
import sys
from collections import defaultdict
from datetime import date, timedelta
from pathlib import Path

# 子进程 pipe 输出统一 UTF-8（父流水线按 utf-8 解码；Windows 默认 GBK 必须显式覆写）
if sys.stdout.encoding and sys.stdout.encoding.lower() not in ("utf-8", "utf8"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.stderr.reconfigure(encoding="utf-8", errors="replace")

# ---------- 归一化 ----------

_STRIP_RE = re.compile(r"[\s\(\)（）\[\]【】「」『』·・！!？?\-—~～&＆',，。.」]")


def norm_name(s: str) -> str:
    """文件名/歌名归一化：去空白/括号/标点 + 小写（中日英通用比对）。"""
    return _STRIP_RE.sub("", s).lower()


# ---------- 加载 ----------

def load_pool(path: Path):
    """读候选池 TSV → [(name, lang, era, style, mood)]，跳过表头/空行/缺列。"""
    rows = []
    for line in path.read_text(encoding="utf-8").splitlines():
        parts = [p.strip() for p in line.split("\t")]
        if len(parts) < 5 or parts[0] in ("歌名 - 歌手", ""):
            continue
        rows.append((parts[0], parts[1], parts[2], parts[3], parts[4]))
    return rows


def load_history(path: Path, exclude_days: int) -> set:
    """冷却窗口内的已推歌名集合（norm 比对）。"""
    if not path.exists():
        return set()
    data = json.loads(path.read_text(encoding="utf-8"))
    cutoff = date.today() - timedelta(days=exclude_days)
    out = set()
    for day_str, names in data.get("days", {}).items():
        try:
            if date.fromisoformat(day_str) >= cutoff:
                out.update(norm_name(n) for n in names)
        except ValueError:
            continue
    return out


def load_music_dir(music_dir: Path) -> set:
    """曲库现有文件名（归一化，不含后缀）= 排除集（仅基础库）。

    daily 子目录（推荐落盘区）不计入：同日重跑须与首跑同清单（seed 幂等），
    若把当天已落盘的算进排除集，重跑清单会漂移；跨天防重由 history 冷却负责。
    """
    out = set()
    if not music_dir.exists():
        return out
    daily_dir = music_dir / "daily"
    for p in music_dir.rglob("*.m4a"):
        if daily_dir in p.parents:
            continue
        out.add(norm_name(p.stem))
    return out


# ---------- 因子打分 ----------

def era_score(profile: dict, era: str) -> float:
    birth = profile.get("birth_year", 1989)
    childhood = (birth + 5, birth + 15)   # 1994-2004
    youth = (birth + 15, birth + 25)      # 2004-2014
    decade = int(era.rstrip("s")) if era.rstrip("s").isdigit() else None
    if decade is None:
        return 1.0
    lo, hi = decade, decade + 9
    if childhood[0] <= lo and hi <= youth[1]:
        # 与青春窗重叠度更高按 1.5，与童年窗重叠按 1.4
        if lo >= youth[0] - 9:
            return 1.5
        return 1.4
    if era == "1980s":
        return 1.0  # 经典保底
    return 0.9


def style_score(profile: dict, style: str) -> float:
    s = 1.0
    if profile.get("education") == "本科" and style == "民谣":
        s *= 1.05
    return s


def mood_score(profile: dict, mood: str) -> float:
    s = 1.0
    if profile.get("relationship") == "恋爱中" and mood == "情歌":
        s *= 1.1
    return s


def score_track(profile: dict, track) -> float:
    _, lang, era, style, mood = track
    return era_score(profile, era) * style_score(profile, style) * mood_score(profile, mood)


# ---------- 配额 ----------

def quota_for_day(profile: dict, today: date) -> dict:
    """语种基座配比 + 日期种子 ±15% 抖动 → 四舍五入凑满 count。"""
    count = profile.get("count", 30)
    base = profile.get("lang_quota", {})
    rng = random.Random(f"quota-{today.isoformat()}")
    jittered = {k: v * rng.uniform(0.85, 1.15) for k, v in base.items()}
    total = sum(jittered.values()) or 1.0
    raw = {k: count * v / total for k, v in jittered.items()}
    q = {k: int(v) for k, v in raw.items()}
    # 余数按小数部分降序补齐
    rest = count - sum(q.values())
    for k in sorted(raw, key=lambda k: raw[k] - int(raw[k]), reverse=True)[:rest]:
        q[k] += 1
    return q


# ---------- 抽取 ----------

def pick(profile: dict, pool, today: date, music_names: set, hist_names: set):
    """按语种配额分桶加权抽取。返回 (chosen, stats)。"""
    rng = random.Random(f"pick-{today.isoformat()}")
    quota = quota_for_day(profile, today)
    buckets = defaultdict(list)
    for t in pool:
        buckets[t[1]].append(t)

    # 冷却放宽阶梯：30 → 15 → 7 → 0 天
    steps = [profile.get("exclude_days", 30), 15, 7, 0]
    hist_by_step = {}
    for d in steps:
        hist_by_step[d] = load_history(HISTORY_PATH, d) if HISTORY_PATH.exists() else set()

    chosen, stats = [], {"pool": len(pool), "excluded_music": 0, "cooldown_relaxed_to": None}
    used = set()
    for lang in sorted(quota, key=lambda k: -quota[k]):
        want = quota[lang]
        bucket = [t for t in buckets.get(lang, []) if norm_name(t[0]) not in used]
        # 排除：曲库已有
        avail = [t for t in bucket if norm_name(t[0]) not in music_names]
        stats["excluded_music"] += len(bucket) - len(avail)
        # 冷却放宽
        for d in steps:
            if d == steps[0]:
                stats["cooldown_relaxed_to"] = d
            cand = [t for t in avail if norm_name(t[0]) not in hist_by_step[d]]
            if len(cand) >= want or d == steps[-1]:
                break
        # 桶内按分加权抽（不含替换）
        weights = [score_track(profile, t) for t in cand]
        take = min(want, len(cand))
        if take <= 0:
            continue
        picked = set()
        for _ in range(take):
            idx_pool = [i for i in range(len(cand)) if i not in picked]
            if not idx_pool:
                break
            w = [weights[i] for i in idx_pool]
            i = rng.choices(idx_pool, weights=w, k=1)[0]
            picked.add(i)
        for i in picked:
            chosen.append(cand[i])
            used.add(norm_name(cand[i][0]))
        stats[f"quota_{lang}"] = want
        stats[f"got_{lang}"] = len(picked)
    stats["total"] = len(chosen)
    return chosen, stats


# ---------- 主入口 ----------

HERE = Path(__file__).resolve().parent
POOL_PATH = HERE / "candidate_pool.tsv"
PROFILE_PATH = HERE / "user_profile.json"
HISTORY_PATH = HERE / "history.json"


def main() -> int:
    music_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(r"D:\navidrome\music")
    out_dir = Path(sys.argv[2]) if len(sys.argv) > 2 else HERE
    out_dir.mkdir(parents=True, exist_ok=True)
    if not POOL_PATH.exists():
        print(f"[select] 候选池不存在: {POOL_PATH}")
        return 1
    profile = json.loads(PROFILE_PATH.read_text(encoding="utf-8"))
    pool = load_pool(POOL_PATH)
    today = date.today()
    chosen, stats = pick(profile, pool, today, load_music_dir(music_dir), load_history(HISTORY_PATH, profile.get("exclude_days", 30)))

    list_path = out_dir / "today_list.txt"
    list_path.write_text("\n".join(t[0] for t in chosen) + ("\n" if chosen else ""), encoding="utf-8")
    detail = {
        "date": today.isoformat(),
        "stats": stats,
        "tracks": [
            {"name": t[0], "lang": t[1], "era": t[2], "style": t[3], "mood": t[4], "score": round(score_track(profile, t), 3)}
            for t in chosen
        ],
    }
    (out_dir / "today_detail.json").write_text(json.dumps(detail, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"[select] {today} 选中 {stats['total']} 首 → {list_path}")
    print(f"[select] stats: {stats}")
    return 0 if stats["total"] > 0 else 2


if __name__ == "__main__":
    sys.exit(main())
