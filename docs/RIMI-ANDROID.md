# 日弥输入法 · 手机版路线图

形态：fork Trime（Android 输入法框架 + librime），换品牌 + 内置日弥方案/词库 + 接 wumi 词库云同步。

## M1 — 跑通真机（已完成 2026-11-04）

- [x] fork osfans/trime → amdhelper/rimi-android，本机工具链跑通（SDK37 / NDK30 / CMake4.1.2 / Gradle 9.8.1）
- [x] 品牌化：applicationId `com.rimi.ime`、应用名「日弥输入法」、日字图标
- [x] 内置日弥方案与词库（8105 字表 + 基础词库 + 医学/易经/紫微八字/术数四库 + 英文 melt_eng）
- [x] 深色键盘主题（Catppuccin Mocha，与桌面 rimi_dark 同色板）
- [x] HarmonyOS 4.3 真机（PLR-AL30）安装、启用、部署、nihao→你好 / baizhu→白术 实测

## M2 — 首启体验（已完成 2026-11-04）

- [x] 预置编译产物（`assets/shared/build/*.bin`）：真机部署一次的 table/prism/reverse 固化进 APK，
      首启不再重编译 18MB 词库表；实测首启部署 8 秒内完成（之前 40s+）
- [x] 默认方案锁定日弥：`schema_list` 第一位 = rimi，首次启动无 `previously_selected_schema` 时必落 rimi
- [x] 引导页文案去 Trime 化：「同文输入法」→「日弥输入法」（简/繁/英三套）
- [x] 默认存储模式改为「应用专属存储空间」，向导第 1 步不再要求先选外部目录
- [ ] 键盘布局细节品牌化（空格键已显示「日弥」，候选栏圆角/间距再打磨）

## M3 — wumi 账户与词库同步

- [ ] wumi 登录（Ed25519 challenge/sign → JWT，与桌面 rimid 同一套密钥体系）
- [ ] 用户词库双向同步（RIME userdb ↔ `/rimi/dict/push|pull`，错误码 32xxxx）
- [ ] 打字记忆备份/恢复

## M4 — 语音输入

- [ ] 长按麦克风键录音 → 上传/本地识别 → 候选或直接上屏
- [ ] 复用桌面 ASR 通道（paraformer-large）与医学术语矫正

## M5 — 发布

- [ ] release 签名（keystore 走 CI secret）
- [ ] GitHub Actions 出 arm64 APK + 更新检查
- [ ] 隐私说明 / 开源合规（GPL-3.0 衍生，附源码获取方式）

## M6 — 备份与离线包（P2-8）

- 设置 → 高级 → 「备份与恢复」：
  - 导出 JSON：`format: "rimi-backup"` / `version: 1` / `platform` / `app_version` /
    `exported_at`（epoch ms）/ `settings{booleans,ints,longs,floats,strings}` /
    `blocked_candidates[]`。凭证类 key（token/secret/seed/password/...）与设备专属 key
    一律过滤，不进备份。
  - 导入先与本机比对（冲突 / 新增 / 相同），弹窗确认后可选「覆盖恢复」或「只补缺」，
    已屏蔽候选取并集。实现：`data/backup/RimiBackup.kt` + `RimiBackupStore.kt`。
- 离线包：`./gradlew :app:assembleOffline`（buildType `offline` 继承 release，
  `app/src/offline/AndroidManifest.xml` 移除 INTERNET / ACCESS_NETWORK_STATE 权限，
  应用名带「离线」；云端同步/在线语音不可用）。
