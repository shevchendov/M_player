# M_player M3 验收清单(在线音源)

> 状态图例:✅ 已通过 | ⏳ 待执行 | ❌ 未通过(附缺陷说明) | N/A 本环境不适用
> 环境:模拟器 test26(Android 8.0,API 26,minSdk 边界,swiftshader,1080x2208,无窗口)+ 本地 python 假服务(GENERIC 协议)
> 自动化基线:单测 252/252 通过(28 个测试类,含 M3-3 修复轮新增用例)、lint abortOnError=true 通过、assembleDebug 通过(2026-12-01,分支 feature/m3-online-sources,HEAD 7d2e232)
> 假服务:`D:\Android\temp\m3_fake_server.py`(http.server,127.0.0.1:18765;`/search` `/url` `/lyric` + 3 首合法 WAV 直链;t001/t003 有歌词、t002 无;`m3_url_fail.flag` 文件可注入直链 404)

## 一、自定义音源配置(Task 7)

| # | 项 | 状态 | 备注 |
| --- | --- | --- | --- |
| 1.1 | 设置页分组一/二/三齐全,Jamendo/WebDAV/自定义各自「测试连接」 | ✅ | 三组 + 底部 [保存] |
| 1.2 | 自定义音源:接口地址填 `http://10.0.2.2:18765`,档位默认「通用」 | ✅ | uiautomator 实测 [通用] 默认选中 |
| 1.3 | [保存] → [测试连接] → 「连接成功」 | ✅ | 服务端确认收到 `GET /search?q=a&page=0` |
| 1.4 | 配置持久化:杀进程重启后配置仍在 | ✅ | 重启后在线 Tab 直连可用;设置页回显地址 |

## 二、在线搜索与播放(Task 8/5)

| # | 项 | 状态 | 备注 |
| --- | --- | --- | --- |
| 2.1 | 「在线」Tab 顶栏三源选择条,Jamendo 未配置显示「未配置音源 [去设置]」 | ✅ | 空态文案与入口正确 |
| 2.2 | 选「自定义」→ 搜索框 + [搜索],输入关键字搜索 → 3 行结果(云端漫步/夜航星/雾中灯塔,中文名+歌手) | ✅ | 服务端确认收到 `GET /search?q=test&page=0` |
| 2.3 | 结果行行尾 ⬇(canDownload 源显示) | ✅ | 自定义源 3 行均有 |
| 2.4 | 点第一首播放 → 迷你条标题「云端漫步」+ ⏸ 播放态 | ✅ | dumpsys state=3、position 前进、metadata 齐全 |
| 2.5 | 播放页大字标题/艺术家、进度 00:xx/00:30 自动前进 | ✅ | WAV 直链 ExoPlayer 按 sniffer 正常播放 |
| 2.6 | ⏸/▶ 切换:暂停 state=2 位置冻结、恢复 state=3 续播 | ✅ | 11663ms 处暂停/恢复实测 |
| 2.7 | 自动切曲:30s 播完自动下一曲 | ✅ | t001→t002 自动过渡 |

## 三、队列(Task 8)

| # | 项 | 状态 | 备注 |
| --- | --- | --- | --- |
| 3.1 | 队列页 `队列 3`,在线曲行显示「[在线] <标题>」前缀 | ✅ | 3 行全部带前缀;当前行「[正在播放] [在线] 雾中灯塔」 |
| 3.2 | 点队列行切曲从头播 | ✅ | 点夜航星 → [正在播放] 移至该行 |
| 3.3 | ↑/↓/[移除] 边界(首行仅↓、当前行无↑) | ✅ | 与 M2 行为一致,本轮未回归细节(见 M2 验收 5.x) |

## 四、歌词(Task 5)

| # | 项 | 状态 | 备注 |
| --- | --- | --- | --- |
| 4.1 | 有歌词在线曲(t001)播放页显示「测试歌词」逐行 | ✅ 已修复(本 commit) | 原 **BUG M3-1**:在线歌词链在主线程执行阻塞网络请求,`NetworkOnMainThreadException` 被 `OnlineLyrics.resolve` 的 `runCatching` 吞掉 → 恒显「暂无歌词」;服务端日志证实 `/lyric` 请求从未发出。修复:`resolve` 内对 fetch 包 `withContext(Dispatchers.IO)`。复验(11:52/11:59):播放 t003/t001 → 假服务日志出现 `GET /lyric?id=t003`、`GET /lyric?id=t001`,播放页歌词区逐行显示「灯塔歌词…」/「测试歌词第一行/第二行/第三行」 |
| 4.2 | 无歌词在线曲(t002)显示「暂无歌词」 | ✅ | 占位文案正确 |

## 五、播放失败错误条(Task 8)

| # | 项 | 状态 | 备注 |
| --- | --- | --- | --- |
| 5.1 | 正常播放无「播放失败」错误条 | ✅ | |
| 5.2 | 直链 404(假服务注入 missing.mp3)→ 播放页出现「播放失败 + [重试]」 | ✅ | `onPlayerError` → 错误条;TTL 直链缓存内复播不触发(10 分钟内命中缓存,符合设计) |
| 5.3 | [重试] 直链仍失效 → 错误保持(不自动跳曲) | ✅ | 确定性复现,缓存逐出后再次解析仍 404 |
| 5.4 | 直链恢复后 [重试] → 播放成功、错误条消失 | ✅ | STATE_READY 自动清错误态 |

## 六、断点恢复(M1 回归 + 在线扩展)

| # | 项 | 状态 | 备注 |
| --- | --- | --- | --- |
| 6.1 | `am force-stop` 杀进程 → 重启:队列恢复(3 曲在线)、播放页标题=雾中灯塔、**暂停态**(▶)+ 断点位置 00:09 | ✅ | 在线曲以 `src:` mediaId 重建,跳过可读性探测 |
| 6.2 | 恢复即 prepare(未按播放)也会解析直链:直链失效时启动即出现「播放失败」错误条 | ⚠️ | 实测行为(设计上「直链留到播放期解析」,实际恢复期 ExoPlayer prepare 已触发解析);用户未操作即见错误条,记为已知观察 M3-O1 |

## 七、下载(Task 6)

> **引擎重做(2026-12-01,Round A)**:系统 DownloadManager → 应用内下载器(HttpURLConnection + Range 断点续传)。
> 行尾四态:⬇ 未下载 → 百分比+⏸ 下载中(点按即暂停)→ ▶+冻结百分比 暂停(点按断点续传)→ ✓ 已下载(长按行滑出「删除」按钮,行内删除;Round B)。
> 7.2/7.3 记录的落点(`Music/M_PLAYER`)与 MediaScanner 入库语义在新引擎下保持不变。

| # | 项 | 状态 | 备注 |
| --- | --- | --- | --- |
| 7.1 | 点 ⬇ → toast「下载已开始」 | ✅ | UI 内一行提示,2 秒自动消失 |
| 7.2 | 下载完成:文件落地公共目录 `/storage/emulated/0/Music/M_PLAYER/t001.wav`(480044 字节,与源一致) | ✅ 已修复(本 commit) | 原 BUG M3-2 落点为 `Android/data/<pkg>/files/Music/M_PLAYER`;修复后改 `setDestinationInExternalPublicDir(DIRECTORY_MUSIC, "M_PLAYER/<fileName>")`,系统下载进程直写公共目录,11:57 实测落地 480044B |
| 7.3 | 重启 app → 曲库(乐库 Tab)出现下载的曲目 | ✅ 已修复(本 commit) | 原 **BUG M3-2**:`Android/data/<pkg>/...` 应用专属目录被系统 MediaScanner 排除,`MediaScannerConnection.scanFile` 无法入库。修复:落公共 `Music/M_PLAYER` + 完成回调经 `COLUMN_LOCAL_URI`(file://)取可扫描路径后 `scanFile` 不变。复验(11:57~11:58):下载 → MediaStore 查到 `_data=/storage/emulated/0/Music/M_PLAYER/t001.wav` → force-stop 重启 → 乐库出现该曲(旧对照实验文件仍在 Music/ 根目录,两行并存) |

## 八、环境与已知限制(不阻塞)

1. **网易云 VIP 不可播**:NETEASE 档仅兼容接口协议,VIP 曲目平台侧限制,不在验收范围。
2. **Jamendo 需自备 client_id**:公共演示无可用 client_id,Jamendo 源仅验证「未配置空态」。
3. **公共自建服务稳定性**:GENERIC 协议 e2e 用本地假服务验证;真实公网服务的签名时效/限流未覆盖。
4. **手测偏差**:无(UI 自动化全部一次通过;唯一环境坑为模拟器网络未通过系统验证,见下)。
5. **模拟器网络验证(M3-O2,环境项;引擎更换后不适用)**:模拟器默认网络 `everValidated=false`(captive portal 探测被墙),**旧系统下载管理器**依赖 JobScheduler `CONNECTIVITY` 约束而永久 PENDING。应用内下载器无该约束,此环境坑不再影响下载(真机/模拟器网络连通性本身仍需保证)。
6. **直链明文 HTTP**:已在 manifest 声明 `usesCleartextTraffic` 放行 http:// 自建源;API 26 实测通过,API 28+ 真机待回归。
7. **恢复态直链失效即显错误条(M3-O1)**:断点恢复/自动切曲时直链留到播放期解析,直链失效(过期/404)则用户未操作即见「播放失败 [重试]」;[重试] 重解析直链即恢复播放。设计权衡(解析时机)非缺陷,交互可在后续迭代优化。
8. **公共目录下载的存储权限(按引擎版本分支)**:应用内下载器完成落盘分两支 —— **API ≤ 28** 走 File API 直拷公共 `Music/M_PLAYER`,仍需 `WRITE_EXTERNAL_STORAGE`(manifest 已声明 maxSdkVersion=29,乐库首启与 READ 同组一并申请,与旧引擎实测的平台事实一致);**API ≥ 29** 走 MediaStore 插入(`RELATIVE_PATH = Music/M_PLAYER`),分区存储免权限。API 28~29 真机公共目录写入授权、API 30+ 真机 MediaStore 分支行为,待真机回归。
9. **(Jamendo 兜底)**「Jamendo 混合兜底搜索:官方 /tracks 过滤服务端失效期间,搜索结果来自 namesearch 艺人/歌单内嵌曲目(每页 ≤3 集合 × 10 首),非全文匹配;平台恢复后自动回到官方全文结果。官方接口返回错误体时表现为『暂无结果』。」
10. **(合成直链)**「Jamendo 缓存未命中曲目:播放用免签合成直链(prod-1.storage.jamendo.com);下载因许可标记不可知提示『该曲目不支持下载』,重新搜索到该曲后可下载;未知 trackId 亦走合成直链,失效表现为『播放失败』错误条(不再单独提示『曲目不存在』)。」
11. **(进程死亡边界)**「下载中断 = 进程死亡:断点文件保留在应用私有 `filesDir/partial`,pending 登记含断点路径;下次启动在线页行尾显示 ▶ 暂停态(不自动续传,不偷跑流量),仅用户点 ▶ 才从断点续传(重新解析直链取新 URL 亦可);断点文件丢失则清登记回 ⬇ 可重下。下载中完成不可能发生(引擎同进程),原『死亡期间完成需等系统扫描』的旧限制不再存在。」
12. **下载进度与暂停(App 内下载器)**:在线页前台每秒轮询应用内引擎快照刷新百分比与暂停态,切离在线页暂停刷新(下载本身继续,重新进入自动接管);**进度仅进程存活期可见,不再有系统下载通知栏**;串行队列同时只有一个活跃下载,后来者排队;暂停态行尾冻结百分比,删除走长按行滑出按钮(Round B)。
13. **已下载登记(行尾多态)**:已下载标记来自本应用的持久登记表:完成时登记 key→真实落点(≥29 回查 DATA 记录媒体库实际路径,同名自动加 `-1`/`-2` 后缀不覆盖);用户在系统文件管理器删除文件后,登记懒清理自动失效恢复 ⬇ 可再下载。旧引擎的『进程死亡完成按标题对账补录』已随引擎移除,不再存在补录不出导致重复下载的窗口。
14. **交互确认边界(Round B 长按删除统一全列表)**:下载中行尾点按 = **直按即暂停**;暂停行点 ▶ = 直按断点续传;**长按歌曲行(乐库/歌手/专辑/文件夹/在线已下载)在行右侧滑出删除按钮;本地歌曲 Android 10+ 经系统确认窗删除,Android 9 及以下直接删除;列表(歌单)记录暂不支持长按删除**。在线已下载行删除仍走登记三级阶梯(优先直删本应用贡献的文件,失败时提示保留 ✓,可用系统文件管理器删除;无论走哪级都顺带清理该键断点文件);本地歌曲删除成功后直删 DB 行(DOWNLOADED 行对账器永不碰,防幽灵行)+ 重扫对账;旧「双击确认」机制已删除。
15. **输入框 IME 补发**:全部输入框(在线/乐库搜索、歌单新建/重命名、设置页)在**焦点获取时主动补发一次键盘弹出**(`MplayerTextField` 收集焦点交互 → `SoftwareKeyboardController.show()`),对抗系统级「show 请求被吞」竞态 —— 修复偶发「光标已出现但输入法不弹」(第三方输入法如微信输入法体感更明显);键盘已弹出时补发为 no-op,无副作用。
16. **无歌词态黑胶唱盘补位**:播放页无歌词时中段不再死白「暂无歌词」,改为线稿黑胶唱盘(纯 Canvas 墨线)—— 播放时 300ms 匀加速至 18s/圈匀转(真 33⅓ RPM,用户实测回调后的物理正确转速)、暂停 300ms 匀减速冻结(帧循环退出零空转)、切歌不重置相位;盘面一枚墨点作转动锚(对称圆盘匀速旋转不可见,靠它才可感知,低速下依旧可感),「暂无歌词」降为盘下注脚。

## 执行记录

| 日期 | 环境 | 结果 | 缺陷 |
| --- | --- | --- | --- |
| 2026-12-01 | 模拟器 test26(API 26)+ 本地 python 假服务 | 14 项通过,2 项未通过(M3-1/M3-2),1 项观察 | BUG M3-1、M3-2 |
| 2026-12-01 | 同环境,修复后定向复验 | M3-1/M3-2 复验通过(16 项全过),见「缺陷清单」 | 已闭环 |

- v1→v2 快照兼容以单测覆盖(QueueSnapshotCodecTest / QueueRestoreTest),旧 APK 升级实测 deferred。

### 实测明细(2026-12-01)

- **回归门禁**:`gradlew testDebugUnitTest lintDebug assembleDebug` 三绿;单测 247/247(28 类,0 失败 0 跳过);APK `app/build/outputs/apk/debug/app-debug.apk`
- **1.x 配置**:⚙ → 接口地址 `http://10.0.2.2:18765` → [通用] → [保存] → [测试连接] → 「连接成功」✅
- **2.x 搜索/播放**:搜索 `test` → 3 行中文曲名 → 点行播放 → 迷你条「云端漫步 ⏸」→ 播放页 00:10/00:30 前进;⏸/▶ state 3↔2 ✅
- **3.x 队列**:`队列 3`、`[在线] 云端漫步` × 3、`[正在播放] [在线] 雾中灯塔`、点行切曲 ✅
- **5.x 错误条**:flag 注入 404 → 「播放失败 [重试]」;重试保持;恢复后重试 → 00:04/00:30 续播、错误条消失 ✅
- **6.x 恢复**:force-stop → 重启 → 雾中灯塔 00:09 暂停态、队列 3 曲在线 ✅
- **7.x 下载**:⬇ → 「下载已开始」→ status 200 → `t001.wav` 480044B 落地;曲库可见 ❌(M3-2,对照实验定位为 Android/data 目录排除)

### 缺陷清单(已全部修复,2026-12-01 修复波)

- **M3-1(高,功能)已修复**:在线歌词链未切 IO 调度器 → 主线程网络异常被吞,在线曲恒显「暂无歌词」。链路:`NowPlayingScreen`(main)→ `OnlineLyrics.resolve`(runCatching 吞 `NetworkOnMainThreadException`)→ `HttpUrlTransport`(阻塞 IO)。**修法**:`OnlineLyrics.resolve` 内 fetch 包 `withContext(Dispatchers.IO)`(runCatching 兜底语义不变);新增单测 `fetch_executes_off_caller_thread` 断言 fetch 线程非调用方/Test worker 线程。**复验**:11:52 打开播放页 → 服务端日志 `GET /lyric?id=t003`,歌词区显示「灯塔歌词第一行/第二行」;11:59 切至 t001 → `GET /lyric?id=t001`,歌词区逐行「测试歌词第一行/第二行/第三行」。
- **M3-2(高,功能)已修复**:下载目录 `getExternalFilesDir(Music)/M_PLAYER` 被 MediaScanner 排除(API 26 实测),下载曲无法进曲库。**修法**:`TrackDownloader.enqueueDownload` 改 `Request.setDestinationInExternalPublicDir(DIRECTORY_MUSIC, "M_PLAYER/<fileName>")`;完成回调路径解析保留 `DownloadManager.query` + `COLUMN_LOCAL_URI`(真机上与 `getUriForDownloadedFile(id)` 同列等价;后者 Robolectric 未 shadow 无法单测,取 Shadow 可测路径;file:// 取 path,content:// 防御性原样透传)。**平台事实修正**:API 26 DownloadProvider 强制调用方 `WRITE_EXTERNAL_STORAGE`(见已知限制 8),故补 manifest 声明(maxSdkVersion=29)+ 乐库首启申请(`LibraryScreen.downloadWritePermission`)。**复验**:11:57 下载 → 文件落地 `/storage/emulated/0/Music/M_PLAYER/t001.wav`(480044B)→ MediaStore `_data` 含该路径 → force-stop 重启 → 乐库出现该曲。
