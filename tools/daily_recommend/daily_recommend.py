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

因子体系（2027-01-02 配置化定稿：全部系数收进 user_profile.json「因子」节，代码零口味硬编码）：
  语种配额   画像先验（语种配比 节）+ 日期种子 ±抖动（因子.抖动）
  年代窗口   相对出生年滑动窗（因子.年代窗口 偏移量）→ 青春/童年权重（因子.年代权重）；
             1980s 经典保底 = 经典80s 权重；其余 = 其它 权重
  风格/情绪  查表（因子.风格权重 / 情绪权重），未登记类目回落 1.0
排除：
  - 曲库已有（文件名归一化精确匹配，含 daily 子目录）
  - 黑名单（画像.黑名单 单曲点名，永久排除）
  - 已推历史（冷却天数；某语种桶不足时自动放宽 15/7/0 天，保供优先）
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


# ---------- 因子配置（2027-01-02 配置化定稿：口味全在 user_profile.json，代码零硬编码） ----------

# 缺省因子：json 缺项/缺节/损坏时逐级兜底（值 = 配置化前现网真实生效值，回归基准；
# 民谣 1.05 = 旧实现「本科 ×1.05」在现网画像下的实际生效值，情歌 1.1 同理）
DEFAULT_FACTORS = {
    "年代权重": {"青春": 1.5, "童年": 1.4, "经典80s": 1.0, "其它": 0.9},
    "年代窗口": {"童年偏移": [5, 15], "青春偏移": [15, 25]},
    "风格权重": {"流行": 1.0, "摇滚": 1.0, "抒情": 1.0, "R&B": 1.0, "民谣": 1.05, "舞曲": 1.0},
    "情绪权重": {"情歌": 1.1, "伤感": 1.0, "思念": 1.0, "励志": 1.0, "欢快": 1.0, "治愈": 1.0, "感悟": 1.0, "青春": 1.0},
    "抖动": 0.15,
}


def _clamp_w(v) -> float:
    """权重防呆 clamp 0~3.0（评审修订：下限 0——0=类目永不选，负数同义拦到 0）。"""
    try:
        v = float(v)
    except (TypeError, ValueError):
        return 1.0
    return min(3.0, max(0.0, v))


def load_profile(path: Path) -> dict:
    """读画像 + 因子合并兜底：缺项回落 DEFAULT_FACTORS，json 损坏全量回落并告警。

    读取层 clamp（架构定稿）：防呆必须做在读取层，使用层不再各自防。
    """
    p = dict(DEFAULT_FACTORS)
    profile: dict = {}
    try:
        profile = json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        print(f"[profile] 画像不存在，全量默认因子: {path}")
    except (json.JSONDecodeError, UnicodeDecodeError) as e:
        print(f"[profile] ⚠️ 画像解析失败({e})，全量默认因子——请检查 user_profile.json")
    f = profile.get("因子") or {}
    if not isinstance(f, dict):
        f = {}
    for k, dv in DEFAULT_FACTORS.items():
        if k == "年代窗口":
            win = f.get(k) if isinstance(f.get(k), dict) else {}
            dvw = dict(dv)
            for wk in ("童年偏移", "青春偏移"):
                v = win.get(wk)
                if (isinstance(v, list) and len(v) == 2
                        and all(isinstance(x, (int, float)) for x in v)):
                    dvw[wk] = [int(v[0]), int(v[1])]
            p[k] = dvw
        elif k == "抖动":
            try:
                p[k] = min(0.5, max(0.0, float(f.get(k, dv))))
            except (TypeError, ValueError):
                p[k] = dv
        else:  # 年代权重/风格权重/情绪权重：逐项 clamp 合并
            merged = dict(dv)
            src = f.get(k) if isinstance(f.get(k), dict) else {}
            for wk in set(merged) | set(src):
                if wk in src:
                    merged[wk] = _clamp_w(src[wk])
            p[k] = merged
    profile["因子"] = p
    # 画像级兜底（因子之外的骨干字段）：缺/坏 json 也必须能出完整清单，绝不空转
    defaults = {
        "出生年": 1989, "地区": "", "学历": "", "感情状态": "",
        "语种配比": {"粤": 0.35, "国": 0.40, "英": 0.15, "日": 0.10},
        "每日数量": 30, "冷却天数": 30, "下架天数": 7, "水位线天数": 45,
        "黑名单": [],
    }
    for k, dv in defaults.items():
        if k not in profile or profile[k] is None:
            profile[k] = dv
        elif k == "语种配比" and not isinstance(profile[k], dict):
            profile[k] = dv
    return profile


# ---------- 因子打分（乘法模型不变，系数来自 因子 节） ----------

def era_score(profile: dict, era: str) -> float:
    factors = profile["因子"]
    w = factors["年代权重"]
    birth = profile.get("出生年", 1989)
    c_off = factors["年代窗口"]["童年偏移"]
    y_off = factors["年代窗口"]["青春偏移"]
    childhood = (birth + c_off[0], birth + c_off[1])
    youth = (birth + y_off[0], birth + y_off[1])
    decade = int(era.rstrip("s")) if era.rstrip("s").isdigit() else None
    if decade is None:
        return 1.0
    lo, hi = decade, decade + 9
    if childhood[0] <= lo and hi <= youth[1]:
        # 与青春窗重叠度更高按 青春权重，与童年窗重叠按 童年权重（原判断顺序复刻）
        if lo >= youth[0] - 9:
            return w["青春"]
        return w["童年"]
    if era == "1980s":
        return w["经典80s"]  # 经典保底
    return w["其它"]


def style_score(profile: dict, style: str) -> float:
    return profile["因子"]["风格权重"].get(style, 1.0)


def mood_score(profile: dict, mood: str) -> float:
    return profile["因子"]["情绪权重"].get(mood, 1.0)


def score_track(profile: dict, track) -> float:
    _, lang, era, style, mood = track
    return era_score(profile, era) * style_score(profile, style) * mood_score(profile, mood)


# ---------- 配额 ----------

def quota_for_day(profile: dict, today: date) -> dict:
    """语种基座配比 + 日期种子 ±抖动（幅度=因子.抖动）→ 四舍五入凑满 count。"""
    count = profile.get("每日数量", 30)
    base = profile.get("语种配比", {})
    jitter = profile["因子"]["抖动"]
    rng = random.Random(f"quota-{today.isoformat()}")
    jittered = {k: v * rng.uniform(1.0 - jitter, 1.0 + jitter) for k, v in base.items()}
    total = sum(jittered.values()) or 1.0
    raw = {k: count * v / total for k, v in jittered.items()}
    q = {k: int(v) for k, v in raw.items()}
    # 余数按小数部分降序补齐
    rest = count - sum(q.values())
    for k in sorted(raw, key=lambda k: raw[k] - int(raw[k]), reverse=True)[:rest]:
        q[k] += 1
    return q


# ---------- 抽取 ----------

def pick(profile: dict, pool, today: date, music_names: set, blacklist: set | None = None):
    """按语种配额分桶加权抽取。返回 (chosen, stats)。

    排除三层：曲库已有 / 冷却放宽 / 黑名单（单曲点名，永不选）。
    全零桶兜底：桶内加权和为 0（如整桶都是权重 0 的类目）→ 均匀抽取，绝不抛异常。
    """
    rng = random.Random(f"pick-{today.isoformat()}")
    quota = quota_for_day(profile, today)
    blacklist = blacklist or set()
    buckets = defaultdict(list)
    for t in pool:
        buckets[t[1]].append(t)

    # 冷却放宽阶梯：冷却天数 → 15 → 7 → 0 天
    steps = [profile.get("冷却天数", 30), 15, 7, 0]
    hist_by_step = {}
    for d in steps:
        hist_by_step[d] = load_history(HISTORY_PATH, d) if HISTORY_PATH.exists() else set()

    chosen, stats = [], {"pool": len(pool), "excluded_music": 0, "excluded_blacklist": 0,
                         "cooldown_relaxed_to": None}
    used = set()
    for lang in sorted(quota, key=lambda k: -quota[k]):
        want = quota[lang]
        bucket = [t for t in buckets.get(lang, []) if norm_name(t[0]) not in used]
        # 排除：曲库已有
        avail = [t for t in bucket if norm_name(t[0]) not in music_names]
        stats["excluded_music"] += len(bucket) - len(avail)
        # 排除：黑名单（单曲级，不参与冷却放宽）
        noblack = [t for t in avail if norm_name(t[0]) not in blacklist]
        stats["excluded_blacklist"] += len(avail) - len(noblack)
        avail = noblack
        # 冷却放宽
        for d in steps:
            if d == steps[0]:
                stats["cooldown_relaxed_to"] = d
            cand = [t for t in avail if norm_name(t[0]) not in hist_by_step[d]]
            if len(cand) >= want or d == steps[-1]:
                break
        # 桶内按分加权抽（不含替换）；全零桶 → 均匀抽取兜底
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
            if sum(w) <= 0:
                i = rng.choice(idx_pool)
            else:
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
    profile = load_profile(PROFILE_PATH)
    f = profile["因子"]
    print(f"[profile] 生效因子: 年代={f['年代权重']} 风格={f['风格权重']} 情绪={f['情绪权重']} 抖动={f['抖动']}")
    blacklist = {norm_name(n) for n in profile.get("黑名单", []) if str(n).strip()}
    if blacklist:
        print(f"[profile] 黑名单 {len(blacklist)} 首（永久排除）")
    pool = load_pool(POOL_PATH)
    today = date.today()
    chosen, stats = pick(profile, pool, today, load_music_dir(music_dir), blacklist)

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
