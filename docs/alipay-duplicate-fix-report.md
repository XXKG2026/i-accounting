# 支付宝重复记账修复报告

## 结论：部分修复，重复采集问题未完成

已完成现场日志读取、故障定位、自动缴费收入/支出方向修复，以及真实回归测试和APK构建。未修改手机账单、未安装APK。不能把当前APK称为重复记账完整修复版。

## 已确认根因

- 昨晚17:54:51.805支付宝交易提醒与17:54:53.134无障碍付款成功页各自记入同额支出，均没有明确订单号；不同事件ID无法关联。用户21:36手动删除过其中流水。
- 今早08:20:41.710自动缴费扣款通知的“预计次日到账”触发通用收入关键词，错误记成收入；25ms后交易提醒又记支出。两条通知不是同一通知重复回调。
- 现场采用只读、含WAL和SHM的两次稳定快照，SQLite quick_check=ok。私有原文不写入此报告。

## 本次已实现

TransactionParser 针对自动缴费/自动扣款上下文：确认扣款成功时不再因为机构到账状态被当作收入；仅预计到账、未确认扣款时不生成收入。真实收款、已到账和成功退款仍保留原方向优先级。

新增 AlipayDebitDirectionTest 六项回归。先执行测试，6项中3项发生预期行为失败；实现后6项通过。不是把编译/环境失败当作RED。

## 实际验证

使用现有JDK21，命令局部JAVA_HOME：

```
JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest :app:assembleDebug --rerun-tasks --console=plain
```

BUILD SUCCESSFUL，44项任务执行；JUnit XML汇总402 tests，0 failures，0 errors，0 skipped。git diff --check通过。

APK：app/build/outputs/apk/debug/app-debug.apk，ZIP完整性检查通过。
SHA256：4b2297913964d5af07e44df5c656b750a00e35906d110b437973207d9a27c195。
保留原版本号41/4.4，未安装，因此手机仍是原版。

已有警告：AGP8.7.3未正式测试compileSdk36；PaymentWatcher与测试代码使用弃用API；libandroidx.graphics.path.so未strip直接打包。

## 未完成及具体卡点

双通道无明确交易身份，金额/时间接近不足以保证是同一支付。直接恢复同金额时间窗口合并会误吞真实独立交易；直接禁用页面/进度入账会漏掉无交易提醒的支付，未擅自实施这类覆盖率退化方案。

当前方向修复后，今早这类场景仍可能形成两笔支出；昨晚通知+页面重复也仍可能发生，尚未解决。需补充可靠的支付身份/可验证关联证据，或由用户确认明确的单一权威采集通道策略及其漏记取舍，再设计持久证据与端到端回归。

Codex CLI曾受workspace-write沙箱限制，Gradle socket bind报Operation not permitted；停止反复受限调用后在父工具中直接运行Gradle，已完成上述真实RED/GREEN及全量验证。子代理未实现的设计草案没有计为完成。

历史两条错误账目没有自动更正、没有删除，需另行授权处理；本次只改源码，不改变手机数据。
