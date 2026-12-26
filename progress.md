# 任务进度

## 已完成及文件清单

- audit.md 记录 12 条准确性和脱敏发现、源码行号、样例、影响、建议、优先级及验证范围。未修改解析、分类、去重、入账逻辑或 Room 表结构。
- app/build.gradle.kts 加入 AndroidX Security Crypto 和仅测试使用的 JSON 实现。
- app/src/main/AndroidManifest.xml 声明 INTERNET，app/src/main/res/values/strings.xml 更新无障碍说明。
- app/src/main/java/com/qinkun/accountbook/ 下的改动如下。
  - ui/SettingsScreen.kt 接入同步卡片并更新隐私说明。
  - ui/GitHubSyncCard.kt 提供仓库与密码输入、二次确认、加密保存及清除、后台执行与状态反馈。
  - data/GitHubSync.kt 先验证私有仓库，再读取 data/transactions.json 的 SHA。文件不存在时创建，存在时带 SHA 更新。禁止 HTTP 跳转，失败提示不回显请求或响应正文。
  - data/Backup.kt 只修正权限注释。
- app/src/test/java/com/qinkun/accountbook/GitHubSyncTest.kt 新增 6 项模拟测试。
- README.md、PERMISSIONS.md 说明权限、设置流程、覆盖行为和隐私边界。
- progress.md 记录交付情况，done.marker 为完成标记。

## 验证

本机安装 OpenJDK 21，SDK 36 在仓库外的 /data/workspace/ia-check/sdk，路径写入受 Git 忽略的 local.properties。执行 ./gradlew --max-workers=3 :app:assembleDebug :app:testDebugUnitTest，Debug 构建成功，508 项测试通过，无跳过。产物位于 app/build/outputs/apk/debug/app-debug.apk。

## 未完成项与限制

- 未在真机验证 Android Keystore 和界面交互，未使用真实 Token 向 GitHub 写入数据。网络流程使用模拟响应验证。
- 同步为默认分支的全量单向覆盖，空账本会写入空数组。为减少隐私暴露，上传全部记录但省略 rawText；备注和商户仍是明文，旧版本可留在 Git 历史中。
- 全量读取及 JSON 编码在内存中完成，未做超大账本压力测试。审计修复建议按任务要求留待后续处理。

## 4.9.3 P1 修复与发版准备

已更新版本号至 4.9.3，并整理本轮 P1 修复范围：金额与余额识别、转账方向、付款页实付优先、满减过滤、双通道与跨会话去重、日志和手机号脱敏，以及 GitHub 私有仓库同步。新增跨模块黑盒回归测试源码，待主控合并全部分支后统一验证。
