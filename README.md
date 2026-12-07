# M_PLAYER

单机版极简音乐播放器(安卓):无广告、无登录、无社交,黑白线条极客风,离线为主 + 免费正版在线源 + 自建源。

<p align="center">
  <img src="docs/img/library.png" width="260" alt="乐库"/>
  <img src="docs/img/online-download.png" width="260" alt="在线搜索与下载"/>
  <img src="docs/img/vinyl.png" width="260" alt="黑胶唱盘"/>
</p>

## 特性

- **本地乐库** —— 自动扫描媒体库,歌曲 / 歌手 / 专辑 / 文件夹 / 歌单
- **歌单** —— 新建 / 改名 / 删除 / 详情;乐库长按批量加入;乐库按歌单筛选(筛选态播放入队、切 Tab、旋转均不丢,与搜索叠加取交集)
- **歌词** —— 本地 lrc / 同名文件 / 在线歌词,逐行高亮;无歌词时播放页以黑胶唱盘补位(真实 33⅓ 转速,播放缓入、暂停缓停)
- **在线音乐** —— Jamendo(免费正版)/ WebDAV / 自定义 API
- **应用内下载** —— 实时百分比进度、真暂停、断点续传、已下载标记、长按删除
- **极客风 UI** —— 黑白线条 + 等宽字体,纯矢量零位图

## 下载安装

从 [Releases](https://github.com/shevchendov/M_player/releases/latest) 下载最新 APK:

- 系统要求:Android 8.0+(minSdk 26)
- 当前为调试签名包,安装时需允许「未知来源应用」

## 构建

```bash
git clone https://github.com/shevchendov/M_player.git
cd M_player
./gradlew assembleDebug   # Windows: gradlew.bat assembleDebug
```

依赖仅 AndroidX 官方件(Jetpack Compose / Media3 / Room)与 Kotlin 官方库,零第三方 SDK。

## 文档

- 设计文档:`docs/superpowers/specs/2026-11-30-mplayer-design.md`
- 实施计划与里程碑验收记录:`docs/superpowers/plans/`(m1 / m2 / m3-acceptance)

## License

[MIT](LICENSE)
