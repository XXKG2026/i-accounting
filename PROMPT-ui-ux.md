# 任务：用 UI/UX Pro Max 技能优化 i记账 的界面与交互（只改 UI 层）

项目根目录 = 当前目录（Android / Kotlin / Jetpack Compose / Material3）。

## 0. 先做这一步，不要跳过

你机器上已装好 `ui-ux-pro-max` 技能族：

```
主技能       ~/.agents/skills/ui-ux-pro-max/SKILL.md          （先读完它）
子技能       ~/.agents/skills/{design,design-system,ui-styling,brand}/SKILL.md
检索脚本     python3 ~/.agents/skills/ui-ux-pro-max/scripts/search.py
数据         data/ux-guidelines.csv、data/stacks/jetpack-compose.csv、data/styles.csv、
             data/products.csv、data/colors.csv、data/typography.csv
```

开工前**至少**跑这几条检索，把命中的 guideline 记下来（最终报告要引用条目原文）：

```bash
S="python3 ~/.agents/skills/ui-ux-pro-max/scripts/search.py"
$S "mobile data entry quick add transaction"  --domain ux -n 8
$S "list item density spacing touch target"    --domain ux -n 8
$S "empty state error loading feedback"        --domain ux -n 8
$S "composable state hoisting recomposition"   --stack jetpack-compose -n 8
$S "personal finance bookkeeping mobile app"   --design-system -p "i记账"
```

`--design-system` 的输出只是**参考**：它给的配色（#1E40AF 蓝 + 深色底）和字体（Caveat/Quicksand）
**不要照搬** —— 这个 App 已有既定色板和中文语境，见下面第 2 节。

## 1. 现状

```
app/src/main/java/com/qinkun/accountbook/ui/
  HomeScreen.kt     391 行   首页：概览卡 + 流水列表 + 手动记账笔
  StatsScreen.kt    363 行   统计：饼图 + 分类排行
  SettingsScreen.kt 595 行   设置：分组列表（最大的一屏）
  TxComponents.kt   284 行   流水行/筛选片/共用组件
  DetailScreen.kt   200 行   明细
  Theme.kt          112 行   AppColor 色板 + MaterialTheme 映射 + BalanceStyle + CategoryStyle
  ManualPenIcon.kt   75 行   自绘图标
```

已完成的 UI 基础（**别破坏**）：v4.0 已套上 Material3 主题（曾经是「两套 App 拼起来」的样子，
FilterChip/底栏/对话框按钮走默认紫色，现在统一了）；赤字配色 `BalanceStyle` 做过对比度计算
（深绿底上砖红只有 1.02:1，所以改成深红底白字 7.61:1）。

## 2. 硬约束（违反任何一条都算失败）

1. **颜色只用 `AppColor` 里已有的**：paper #F7F5F0 / surface #FFFFFF / ink #1F2022 / inkSoft #5A5D60 /
   line #E4E1DA / expense #B83B2B / income #2E7D5B / accent #7B9B8E / accentSoft #E3ECE7 /
   accentDeep #4F6F63，以及既有 `AppColor.palette` 与 `BalanceStyle`。**不许新增色值**，
   需要层次就调 alpha / 用现有色的浅色变体（`copy(alpha=…)`）。
2. **不动业务与数据层**：`service/`（采集链路刚修完，含 ScreenPageParser / TwinRules / PaymentAccessibilityService）、
   `data/`（Room/DAO/Repo）、`res/xml/accessibility_service_config.xml` 一律不改。
3. **不改现有测试断言**；新增用例只能加，不能放宽旧的。全量测试必须 0 失败。
4. **不加依赖**（不引入 coil/lottie/accompanist 之类），不引入图片资源，图标仍用 emoji 与自绘 Canvas。
5. **触控目标 ≥ 48dp**（Android 规范，技能 ux-guidelines 里 Touch Target Size 一条）。
6. **动效克制**：只用 Compose 内置 `animate*AsState` / `AnimatedVisibility`，时长 120–200ms，
   尊重系统「移除动画」设置（读 `Settings.Global.ANIMATOR_DURATION_SCALE` 为 0 时不动）。
7. **深色模式不做**（当前只有浅色，别顺手加，会破坏既有对比度计算）。
8. **中文文案**：所有新增文案用中文，写进 `strings.xml` 或直接中文字面量（与现有代码一致即可）。

## 3. 要改的东西（按优先级，全部要落到代码）

### P0 视觉层级与可读性（首页 + 流水行）

- 概览卡的**数字排版**：金额用等宽数字（`FontFeatureSetting` tabular figures 或
  `TextStyle(fontFeatureSettings = "tnum")`），避免数字跳动；金额字号与标签拉开至少 2 级
- 流水行（`TxComponents.kt`）：商户名 / 分类 / 金额三者的**信息层级**要一眼分开 ——
  金额右对齐、负号与颜色一致；同级文字不要超过 3 种字号
- 行高与分隔：列表项纵向内边距统一（建议 12–16dp），分隔线用 `AppColor.line` 且只在需要处出现

### P0 触控与交互（设置页 + 首页）

- 所有可点元素 ≥48dp；`IconButton` 若视觉 24dp，用 `Modifier.size(48.dp)` 包一层
- 相邻可点目标之间至少 8dp 间距（技能 Touch Spacing 条目）
- 设置页长列表（595 行）：
  - 分组之间用**断点标题**分隔，同类开关项视觉成组，不要一排排裸 Switch
  - 破坏性操作（清空/重置/删除）必须二次确认，且视觉上与普通项区分
- 提交类操作（手动记账保存、筛选应用）要有**反馈**：loading → 成功/失败提示
  （技能 Forms / Submit Feedback 条目，Severity High）

### P1 空态 / 加载态 / 错误态

- 首页无流水、统计无数据、筛选无结果：给**空态文案 + 一个明确动作**（如「记一笔」「清除筛选」）
- 列表加载用骨架或轻量占位，不要白屏
- 解析/采集异常不要弹窗打断，用行内提示或 Snackbar

### P1 排版与间距体系

- 定义一份**间距刻度**（4/8/12/16/24/32）在 `Theme.kt` 里常量化，页面里不要散写魔法数字
- 正文字号阶梯收敛为 3–4 档（如 13/15/20/28sp），不要每处随手写
- 数字类文本（金额、统计数）一律等宽

### P2 交互细节

- 筛选片（FilterChip）：选中态用 `accentSoft` 底 + `accentDeep` 字，未选中用 `surface` + `line` 描边
- 长按流水行 → 复制金额/备注（如已有则保留，不要重复加）
- 页面切换用 `AnimatedContent` 或 `Crossfade`，150ms 即可

## 4. 交付要求

1. **别自己跑 Gradle**（你的沙箱写不了 `~/.gradle`，之前报 `Operation not permitted`）。
   你只改代码；编译、全量测试、装包由我来跑。你可以在报告里说明「你自己无法验证的部分」。
2. 报告格式：

```
1. 检索到的 guideline（原文 + 出自哪个 csv 的第几条，≥6 条）
2. 每个文件的改动（文件:行 + 一句话理由 + 对应哪条 guideline）
3. 间距/字号刻度是怎么定的（给出常量表）
4. 触控目标自查：逐个列出改了哪些可点元素、改后尺寸
5. 你认为值得做但这次没做的（说明为什么克制）
6. 你没验证到的部分（如实写）
```

3. **改完在仓库里留一份 `UI-REVIEW.md`**（≤80 行），把「改前问题 → 改后做法 → 依据」写成表，
   我要拿它跟截图逐条核对。
