#!/usr/bin/env python3
r"""合并 pool_parts/*.tsv → candidate_pool.tsv（策展分片 → 单一事实源池）。

去重：归一化「歌名 - 歌手」跨分片比对（样例池候选同规则）。
排除：--exclude-dir 指定曲库目录时，排除其中已有文件（预下载前清池；
      笔记本侧 pool_download.py 还会做 history/暂存区/曲库三层排除，双保险）。
输出：candidate_pool.tsv + 配比统计（语种/年代）。
"""
from __future__ import annotations

import re
import sys
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent
PARTS = HERE / "pool_parts"


def norm(s: str) -> str:
    return re.sub(r"[\s\(\)（）\[\]【】「」『』·・！!？?\-—~～&＆',，。.]+", "", s).lower()


def main() -> int:
    exclude_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else None
    rows, seen = [], set()
    # 合并顺序（2027-01-02 修）：dj.tsv 排最后——DJ 版用原曲名策展，与原池原版撞键时
    # 保留原池标注（摇滚/抒情/民谣…），否则会被改标「舞曲」绕过民谣/伤感 ×0 开关，
    # 且下载命中的多半是原版资源。dj 分片只贡献纯新增的真·DJ 舞曲。
    ordered = sorted(PARTS.glob("*.tsv"), key=lambda f: (f.stem == "dj", f.stem))
    for f in ordered:
        for line in f.read_text(encoding="utf-8").splitlines():
            parts = [p.strip() for p in line.split("\t")]
            if len(parts) < 5 or not parts[0]:
                continue
            key = norm(parts[0])
            if key in seen:
                continue
            seen.add(key)
            rows.append(parts[:5])
    total_parts = len(rows)

    if exclude_dir and exclude_dir.exists():
        excl = {norm(p.stem) for p in exclude_dir.rglob("*.m4a")}
        rows = [r for r in rows if norm(r[0]) not in excl]

    out = HERE / "candidate_pool.tsv"
    out.write_text("\n".join("\t".join(r) for r in rows) + "\n", encoding="utf-8")
    print(f"parts_total={total_parts} merged={len(rows)} excluded={total_parts-len(rows)}")
    print("lang=" + str(dict(Counter(r[1] for r in rows))))
    print("era=" + str(dict(Counter(r[2] for r in rows))))
    return 0


if __name__ == "__main__":
    sys.exit(main())
