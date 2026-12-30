# 发版 SOP（M_player）

> 2026-12-29 自动发版流水线交付时固化。发版 = 一次完整闭环，缺步不可。
> 流水线机制与踩坑详录见 `.superpowers/sdd/2026-12-29-auto-release-pipeline/progress.md`。

## 前置条件

- 代码已合并双推（master + music_only @ 同一 commit），编译/单测绿
- 本机 DNS 故障时的网络兜底（重要）：
  - git push 一律带 `git -c http.curloptResolve="github.com:443:<IP>"`
  - IP 由 DoH 现查：`curl.exe -s "https://223.5.5.5/resolve?name=github.com&type=A"`
  - **api.github.com 是独立域名，必须单独查**，不能复用 github.com 的 IP

## 发版步骤（缺一不可）

1. **定版本号**：衔接既有 tag 序列（`git tag --list` / `git describe --tags`）。惯例：bug 修复批 +0.0.x，功能批 +0.x.0
2. **打 tag 并推送**（触发 CI：云端构建 → 自动建 Release → 传 APK）：
   ```
   git tag vX.Y.Z
   git -c http.curloptResolve="github.com:443:<IP>" push origin vX.Y.Z
   ```
3. **盯 CI**（构建约 3-8 分钟）：
   - 查状态：`GET /repos/shevchendov/M_player/actions/runs?per_page=1`（public 仓库免 token；**不要整体 ConvertFrom-Json，会炸**，用 Select-String 抠 `"status"` / `"conclusion"` 字段）
   - 建 automation 每 5 分钟轮询汇报，绿/红均汇报后删任务，设 expires 兜底
   - **automation 的 prompt 必须内嵌动作链（2026-12-30 固化，防跳步）：绿 → 删任务 → PATCH Release 说明（第 4 步）→ 再下载 APK 装机（第 5 步）**。不允许只汇报「构建成功」就把第 4 步留给之后
   - 红则拉日志：`GET .../runs/{id}/logs`（要 token：`git credential fill` 取，**全程不回显**）
4. **写 Release 说明（必做，不得只留自动 notes）**：
   - CI 自动 notes 只认 PR，直接 push 的 commit 不进列表——**必须 PATCH body**
   - **CI 绿后立即执行本步，先于装机验证，不等用户提醒**（v0.5.0/v0.5.1 连漏两次，事故级）
   - 宣告发版完成前自查：`GET /releases/tags/vX.Y.Z?cachebust=<时间戳>` 确认 body 非空
   - 先给用户过目文案，确认后执行：
     ```
     GET /releases/tags/vX.Y.Z → 取 release id
     PATCH /releases/{id}，-d @body.json（Content-Type: application/json）
     ```
   - **技术坑（实测）**：
     - PowerShell 5.1 写 JSON 必须 UTF8 **无 BOM**：`[IO.File]::WriteAllText($p, $s, [Text.UTF8Encoding]::new($false))`——带 BOM 返回 400
     - PATCH 200 后立即 GET 可能读到**旧缓存**（假象）——回读时 URL 加 `?cachebust=时间戳` 再验
5. **装机验证**：
   - 下载 Release 资产：302 跳 objects.githubusercontent.com，curl 需**双 --resolve**（github.com + objects.githubusercontent.com 各自 DoH 查 IP）
   - `adb install -r` 覆盖装（成功 = 同签名实证，数据无损）→ `dumpsys package` 核对 versionName/versionCode → 启动

## Release 说明文案模板

```markdown
## vX.Y.Z 更新内容（vX.Y.Z-1 以来 N 个提交）

### Bug 修复
- （用户视角描述，不写代码细节）

### 新功能
- …

### 工程化
- …

**安装包说明**：debug 签名（自用），覆盖安装不影响播放数据
```

## 历史坑（勿重踩）

- **gradlew 执行位**：Windows git 不维护执行位，仓库里必须是 100755（`git ls-files -s gradlew` 检查）；Windows 上重新生成 wrapper 后会丢，`git update-index --chmod=+x gradlew` 修回。workflow 里已有 `chmod +x` 防御
- **release keystore 严禁入库**：仓库里的 `.github/keystore/debug.keystore.b64` 是 debug 签名（密码为公开常量 android，无安全功能），正式签名密钥将来只能走 GitHub Secrets
- **删远端 tag 必须带 curloptResolve**：漏了会静默失败（报错易被过滤），后续 tag 推送被拒 already exists
