# 歌单批量下载工具 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 单文件 Python 工具：读纯文本歌单，经 B站搜索 + yt-dlp 批量下载普通音质 m4a 到本机，带失败清单与匹配审计。

**Architecture:** `tools/download_playlist.py` 单文件脚本，纯逻辑（行解析/文件名净化/候选评分）与网络执行（yt-dlp 封装）分层；`run()` 以函数注入（search_fn/dl_fn）保证可测；CLI 参数极简（歌单路径必填，out/browser/limit 可选）。

**Tech Stack:** Python 3.14（stdlib unittest + urllib）+ yt-dlp（唯一新 pip 依赖，纯 Python 无需 ffmpeg）。

**Spec:** `docs/superpowers/specs/2026-12-02-music-only-downloader-design.md`

## Global Constraints

- 仅个人自用；不改动 app/（零触碰）
- 新 pip 依赖仅 yt-dlp；不装 ffmpeg
- 输出目录默认 `D:\Music\music_only\`（`--out` 可覆盖）；文件名 `歌名 - 歌手.m4a`，Windows 非法字符过滤
- 歌单：UTF-8（utf-8-sig 兼容 BOM），每行 `歌名 - 歌手` 或 `歌名`；空行/纯空白跳过
- 每首间隔 3~5 秒随机；控制台输出中文，`sys.stdout.reconfigure(encoding="utf-8")`
- 分支 `music_only`；**每任务 commit 清单先经用户确认**（全局铁律）
- 评分阈值、黑名单关键词、格式串等精确值以本计划为准

## Review Focus

1. **搜到翻唱/剪辑版**：黑名单 −100 + 全负分判无候选 → 记失败而非静默下错。测试：Task 1 `test_score_blacklist_dominates`、Task 2 `test_pick_best_all_negative_returns_none`
2. **歌名含 Windows 非法字符**（`\/:*?"<>|` 及结尾点/空格）：净化后可安全落盘。测试：Task 1 `test_sanitize_strips_illegal`
3. **歌单脏行**（空行/纯空格/重复行）：空行返回 None；重复行不去重（重复=用户想要两份，靠已存在跳过兜底）。测试：Task 1 `test_parse_line_blank_returns_none`
4. **单首失败拖垮整批**：`run()` 逐首 try/except，异常入失败清单继续。测试：Task 2 `test_run_continues_after_failure`（fake dl_fn 抛错）
5. **B站风控/搜索无结果**：search 返回空 → 审计记「无候选」+ 失败清单，不崩溃。测试：Task 2 `test_run_no_candidates`（fake search_fn 返回空）

---

### Task 0: 环境与可行性验证

**Files:**
- Create: `docs/superpowers/specs/2026-12-02-music-only-downloader-design.md`（已写）
- Create: `docs/superpowers/plans/2026-12-02-music-only-downloader.md`（本文件）

- [ ] **Step 1: 确认分支** —— `git branch --show-current` 输出 `music_only`；非则停下报告用户
- [ ] **Step 2: 安装 yt-dlp** —— `pip install -U yt-dlp`；`yt-dlp --version` 有版本号
- [ ] **Step 3: 验证 B站搜索支持** —— `yt-dlp --list-extractors` 含 `BiliBiliSearch`（即 `bilisearch` 前缀可用）；缺失则在本文件记录降级决定：Task 2 的 search 降级为「搜索页 HTML 解析」并重写该任务 Step 1
- [ ] **Step 4: Commit**（清单先经用户确认）`docs: music_only downloader spec and plan`

### Task 1: 纯逻辑 + 单元测试

**Files:**
- Create: `tools/download_playlist.py`（仅纯逻辑部分 + `main()` 占位）
- Test: `tools/test_download_playlist.py`（stdlib unittest，`python -m unittest discover -s tools -v`）

**Interfaces（后续任务依赖，签名逐字）:**

```python
from collections import namedtuple

Song = namedtuple("Song", "title artist raw")     # artist: str | None

def parse_line(line: str) -> Song | None
# strip 后空/纯空白 → None；含 " - " → 按首个 " - " 切 (title, artist)；否则 (line, None)

def sanitize_filename(name: str) -> str
# 去 \/:*?"<>| 九字符、去首尾空格与点、连续空白压成单个空格、超 80 字符截断

def score_candidate(title: str, uploader: str, duration_s: int | None, song: Song) -> int
# +40 标题含 song.title（忽略大小写/空格）；+30 uploader 或标题含 song.artist
# -100 标题命中黑名单（不分大小写）：翻唱 cover 伴奏 instrumental 纯音乐 铃声 剪辑 教学 钢琴 吉他 改词 教程
# -20 标题含 live/现场/演唱会；-50 duration_s 非 None 且 (<60 或 >900)
```

- [ ] **Step 1: 写失败测试**，用例名与断言：
  - `test_parse_line_with_artist`：`parse_line("晴天 - 周杰伦")` → `("晴天", "周杰伦")`
  - `test_parse_line_title_only`：`parse_line("晴天")` → `("晴天", None)`；`parse_line("  ")` → None
  - `test_parse_line_multi_dash_takes_first`：`parse_line("歌 A - 歌手 B - Live")` → title=`"歌 A"`，artist=`"歌手 B - Live"` 剩余归 artist
  - `test_sanitize_strips_illegal`：`sanitize_filename('a/b\\c:d*e?f"g<h>i|j .mp3')` 不含九非法字符、不以点结尾
  - `test_sanitize_collapses_spaces_truncates`：连续空白压一个；81 字符输入输出 ≤80
  - `test_score_title_and_artist`：title=`"晴天 MV"`, uploader=`"周杰伦官方"`, song=(晴天,周杰伦) → ≥70
  - `test_score_blacklist_dominates`：标题 `"晴天 翻唱"` 即使含歌名 → 总分 < 0
  - `test_score_duration_outlier`：duration_s=30 且其余匹配 → 比 duration_s=240 时低 50
- [ ] **Step 2: 跑测试确认失败**（`python -m unittest discover -s tools -v`，ImportError/AttributeError）
- [ ] **Step 3: 实现** 三个纯函数（评分黑名单精确按 Interfaces 清单）
- [ ] **Step 4: 测试全绿**
- [ ] **Step 5: Commit**（清单先经用户确认）`feat: playlist downloader pure logic`

### Task 2: 下载执行 + CLI 主流程

**Files:**
- Modify: `tools/download_playlist.py`（追加网络执行与 CLI）
- Test: `tools/test_download_playlist.py`（追加 run() 注入测试）

**Interfaces:**

```python
Pick = namedtuple("Pick", "vid title uploader duration_s score")

def search_candidates(song: Song, cookie_browser: str | None = None, n: int = 5) -> list[Pick]
# yt-dlp API: extract_info(f"bilisearch{n}:{query}", process=False) 平铺 entries
# query = f"{song.title} {song.artist or ''}".strip()；逐 entry score_candidate
# 异常（含无 extractor）→ 返回 []，不抛

def pick_best(cands: list[Pick]) -> Pick | None
# score 最高；并列取搜索序靠前；最高分 < 0 → None

def download(pick: Pick, song: Song, out_dir: Path, cookie_browser: str | None = None) -> Path
# yt-dlp API: format="bestaudio[ext=m4a]/bestaudio"，
# outtmpl=str(out_dir / (sanitize_filename(f"{song.title} - {song.artist}" if song.artist else song.title) + ".%(ext)s"))
# cookie_browser 非 None → cookiesfrombrowser=(cookie_browser, None, None, None)
# noplaylist=True, quiet=True；成功返回实际落盘路径（ydl.prepare_filename(info) 换实际 ext）
# 失败抛 RuntimeError（含 yt-dlp stderr 摘要）

def run(playlist_path: Path, out_dir: Path = Path(r"D:\Music\music_only"),
        cookie_browser: str | None = None, limit: int | None = None,
        search_fn=search_candidates, dl_fn=download) -> dict
# utf-8-sig 逐行 parse_line → 每首：
#   目标文件已存在 → "skip"，审计记「已存在，跳过」
#   search_fn → 空或 pick_best None → "fail"，审计记「无候选」
#   dl_fn 异常 → "fail"，失败清单行「raw\t异常摘要」
#   成功 → "ok"，审计记「命中: 标题 | UP: xxx | 时长: mm:ss | 得分: N」
# 首与首之间 random.uniform(3,5) 秒 sleep（最后一首后不睡）
# 写 out_dir/匹配审计.txt 与 out_dir/失败清单.txt（utf-8；失败清单无失败则不写）
# 返回 {"ok": n, "skip": n, "fail": n}；控制台中文汇总
def main(argv: list[str]) -> int
# argparse：playlist（位置参数）、--out、--browser（chrome/edge/firefox，默认不传=无 cookie）、--limit
# 入口先 sys.stdout.reconfigure(encoding="utf-8", errors="replace")
```

- [ ] **Step 1: 写失败测试**（fake 注入，零网络）：
  - `test_run_continues_after_failure`：3 行歌单，dl_fn 对第 2 首抛 RuntimeError → 汇总 `{"ok":2,"skip":0,"fail":1}`，失败清单恰 1 行含 raw 与异常摘要
  - `test_run_no_candidates`：search_fn 返回 [] → 全 fail，审计含「无候选」
  - `test_run_skips_existing`：预建目标同名文件 → "skip"，不调 search_fn（fake search_fn 带调用计数断言 0）
  - `test_run_respects_limit`：5 行歌单 limit=2 → 只处理 2 首
- [ ] **Step 2: 跑测试确认失败**
- [ ] **Step 3: 实现** search/pick/download/run/main（真实网络路径本任务不单测，Task 3 试点验证）
- [ ] **Step 4: 单测全绿**
- [ ] **Step 5: 真网络冒烟** —— 临时歌单（`C:\Users\37999\AppData\Local\Temp\opencode\sample_playlist.txt`，内容 `平凡之路 - 朴树` 两行）执行 `python tools\download_playlist.py <sample> --limit 1`：预期 out 目录出现 1 个 m4a 或失败清单有记录，进程不崩
- [ ] **Step 6: Commit**（清单先经用户确认）`feat: playlist downloader cli and download flow`

### Task 3: 音质试点（决定 cookie 策略）

**Files:** 无新建；结论记录到对话与执行台账

- [ ] **Step 1: 无 cookie 试点** —— 用 `平凡之路 - 朴树`（或用户歌单首曲）经 search/download 全流程（`--browser` 不传），读取落盘文件 yt-dlp 报告的 `tbr/abr/format_note`
- [ ] **Step 2: Chrome cookie 试点** —— 同曲 `--browser chrome` 重跑（换 --out 到临时目录避免跳过）；若 Chrome cookie 解密失败（App-Bound Encryption 报错），报告用户并降级：请用户用「Get cookies.txt LOCALLY」扩展导出 cookies.txt，脚本临时加 `--cookies <path>` 支持（改动最小化：cookie_browser 参数旁加 cookie_file）
- [ ] **Step 3: 对比定策略** —— chrome tbr > 无登录 tbr → 批量用 `--browser chrome`；相同 → 不带登录。结论回报用户，**批量正式下载等用户给歌单并确认后再跑**

### Task 4: 正式批量下载（待用户提供歌单）

**Files:** 无代码改动；产物在 `D:\Music\music_only\`

- [ ] **Step 1: 歌单落盘** —— 用户在对话中给歌单 → 存 `C:\Users\37999\AppData\Local\Temp\opencode\playlist.txt`（UTF-8）
- [ ] **Step 2: 批量执行** —— `python tools\download_playlist.py playlist.txt [--browser chrome]`（按 Task 3 结论）
- [ ] **Step 3: 报告** —— 汇总 ok/skip/fail 数；展示失败清单与匹配审计供用户核对下错的曲目；漏的歌人工定补下方案
- [ ] **Step 4: 收尾** —— 工具使用方法写入脚本 docstring（已在实现中）；最终 commit（如有）清单先经用户确认

## 执行注意（给实施者）

- Windows 控制台 GBK：脚本入口必须 reconfigure stdout；测试运行用 `python -m unittest discover -s tools -v`
- yt-dlp Python API 取 `from yt_dlp import YoutubeDL`；`extract_info(url, process=False)` 对搜索页返回 `entries` 生成器，需 `playlist_items`/遍历取前 n 个
- `prepare_filename` 返回含 `%(ext)s` 已解析的路径；直接 `Path(...)` 校验存在
- sleep 在 run() 内，fake 测试注入 `time.sleep` 可覆盖（或 `dl_fn` 前检查调用间隔——单测里直接 monkeypatch `random.uniform` 与 `time.sleep`）
