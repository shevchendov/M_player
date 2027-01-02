#!/usr/bin/env python3
"""从 candidate_pool.tsv 剔除终败不可下载歌（pool_missing.txt，202 首结构性无音源）。"""
from __future__ import annotations

import re
import sys
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent
POOL = HERE / "candidate_pool.tsv"
MISSING = Path(sys.argv[1])


def key(s: str) -> str:
    """强归一化键（与流水线 _match_key 同语义：仅字母数字汉字）。"""
    return re.sub(r"[\W_]+", "", s).lower()


dead = {key(l.strip()) for l in MISSING.read_text(encoding="utf-8").splitlines() if l.strip()}
rows, kept, dropped = [], [], []
for line in POOL.read_text(encoding="utf-8").splitlines():
    parts = line.split("\t")
    if len(parts) < 5 or not parts[0].strip():
        continue
    if key(parts[0]) in dead:
        dropped.append(parts[0])
    else:
        kept.append(parts)

POOL.write_text("\n".join("\t".join(r) for r in kept) + "\n", encoding="utf-8")
print(f"pool={len(kept)+len(dropped)} kept={len(kept)} dropped={len(dropped)}")
print("lang=" + str(dict(Counter(r[1] for r in kept))))
