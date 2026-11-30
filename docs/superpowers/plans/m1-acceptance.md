# M1 验收记录(2026-11-30)

M1 目标:可安装、可扫库、可播放、可断点恢复的骨架。
验收方式:单元测试 + 构建产物验证 + 真机/模拟器手测。
**当前状态:自动化验证全部通过;带 ⏳ 的手测项待设备到位后执行(本机无模拟器/真机,见台账裁决)。**

## 自动化验证(已通过)

| 验证项 | 方式 | 结果 |
| --- | --- | --- |
| 工程构建 | `.\gradlew assembleDebug` | BUILD SUCCESSFUL,`app-debug.apk` 14MB+ |
| 单元测试(26 例) | `.\gradlew testDebugUnitTest` | 全部通过 |
| 队列恢复纯逻辑(坏条目剔除/索引钳制/全坏→null) | `QueueRestoreTest`(7 例) | ✅ |
| 曲库对账(增量/消失删除/下载源不删/addedAt 保留) | `LibraryReconcilerTest`(7 例) | ✅ |
| Room DAO(CRUD/快照读写/uri 幂等) | `DaoTest`(5 例) | ✅ |
| 快照编解码(往返/坏 JSON→null/空队列) | `QueueSnapshotCodecTest`(3 例) | ✅ |
| 曲库状态机(拒权/授权/空库/刷新) | `LibraryViewModelTest`(4 例) | ✅ |

## 手测清单(设备到位后执行)

| # | 项 | 状态 | 说明 |
| --- | --- | --- | --- |
| ① | 安装启动无崩溃 | ⏳ | Android 8.0 模拟器 + 小米真机(HyperOS) |
| ② | 拒权空态(PERMISSION DENIED → [授予权限]) | ⏳ | 状态机已有单测,待 UI 手测 |
| ③ | 扫描列表(系统音乐可见、时长<30s 过滤) | ⏳ | 对账逻辑已单测 |
| ④ | 播放/暂停/切歌/seek | ⏳ | Media3 接线完成 |
| ⑤ | 通知控制(播放/暂停/上一首/下一首) | ⏳ | MediaSession 默认提供 |
| ⑥ | 后台播放(锁屏/切后台不中断) | ⏳ | 前台服务 mediaPlayback |
| ⑦ | 杀进程恢复:`adb shell am kill` 后队列/进度/模式恢复且暂停态;删文件后该首被跳过 | ⏳ | 恢复逻辑已单测,待整机验证 |
| ⑧ | 深浅色(黑白反转,无彩色) | ⏳ | 主题双 scheme 已实现 |
| ⑨ | 空态占位 `NO TRACKS` | ✅(代码级) | `EMPTY QUEUE` 属队列页(M2+),M1 不适用 |

## 设备矩阵

- Android 8.0 模拟器(minSdk 边界)——**未就绪**,需命令行安装 emulator + system-image
- 小米真机 HyperOS 4.0+(主力机)——**未接入**,需用户开启 USB 调试

## 已知裁撤(见执行台账)

- 手测项统一推迟至设备就绪(Task 9 台账裁决)
- 恢复时 http(s) 直链不做网络探测(失效留播放期处理)
- 杀进程前最后 ≤2s 进度为 best-effort 快照
