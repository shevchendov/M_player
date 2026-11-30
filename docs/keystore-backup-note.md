# 签名密钥备份提醒(必读)

M1 收尾时已生成本应用的签名密钥(本地路径,**已从 git 排除**):

```
keystore/mplayer-release.jks     (alias: mplayer, RSA 2048, 有效期 10000 天)
keystore/PASSWORD.txt            (storepass 与 keypass 相同,见此文件)
```

## 为什么必须备份

- 这是应用的**升级身份**:同一个应用必须始终用同一密钥签名才能覆盖安装/升级。
- **密钥或密码丢失 = 无法发布任何后续版本**(只能换包名重装,全部数据/设置作废)。
- 云端不保存这份密钥,本机目录一旦损坏即永久丢失。

## 立即执行(手工)

把下面**两个文件一起**复制到至少一处安全位置:

1. `keystore/mplayer-release.jks`
2. `keystore/PASSWORD.txt`

建议位置(任选,最好两处):密码管理器附件 / 加密 U 盘 / 个人网盘私密目录。

> **当前备份状态(2026-11-30)**:已按用户要求在本项目内留存副本 `backup/`(同名两文件,已被 `.gitignore` 的 `/backup/` 忽略,**不会进 git**)。
> 提醒:`backup/` 与 `keystore/` 都在这台机器、同一个磁盘上——误删/磁盘故障会一起丢失。有条件时仍建议再放一份到本机之外(U 盘/网盘)。

## 使用时机

M5(release 构建)时在 `app/build.gradle.kts` 配置 release signing,用本密钥签名。
本期(M1)不配置 release signing,密钥仅生成与备份。
