# UI 复核清单

| 改前问题 | 改后做法 | 依据 |
|---|---|---|
| 首页概览金额与标签层级接近，数字宽度会变 | 标签 12sp、金额 20sp，金额和统计数字启用 tnum | ux-guidelines.csv No.74 “Use consistent modular scale” |
| 流水金额未明确右对齐，备注截断后不易继续查看 | 行铺满宽度；金额右对齐、符号与收支颜色一致；长按复制金额和备注 | ux-guidelines.csv No.84 “Truncate with ellipsis and expand option” |
| 可点元素偏小、芯片排列紧密 | 点击目标至少 48dp，横纵间隔至少 8dp | ux-guidelines.csv No.22 “Use 44pt on iOS and 48dp on Android”；No.23 “Minimum 8px gap between touch targets” |
| 筛选片状态色缺少组件级统一定义 | 选中 accentSoft/accentDeep，未选中 surface/line | 既有 AppColor 色板约束 |
| 无效金额反馈弱，保存后无状态 | 字段下方显示错误；保存按钮显示处理中，完成后 Snackbar 报成功或失败 | ux-guidelines.csv No.33 “Show clear error messages near problem”；No.61 “Show loading then success/error state” |
| 删除和清空可能误触 | 删除流水、清空抓取记录都先二次确认；清空显示处理中和结果 | ux-guidelines.csv No.35 “Confirm before delete/irreversible actions” |
| 首页、统计、筛选为空时缺少后续动作 | 提供“记一笔”或“清除筛选” | ux-guidelines.csv No.79 “Show helpful message and action”；No.80 “Provide clear next steps” |
| 设置长页缺少分组层级 | 按权限、自动采集、数据、排查等分段并用卡片组织 | stacks/jetpack-compose.csv No.2 “Split into components” |
| 页面切换突兀，关闭系统动画时仍运动 | 使用 150ms Crossfade；系统动画缩放为 0 时直接切页 | ux-guidelines.csv No.9 “Check prefers-reduced-motion media query” |

## 间距与字号

间距：4/8/12/16/24/32dp（`UiSpace`）；字号：12/15/20/28sp（`UiType`）。查询期间显示占位骨架，查询完成后再显示空态或流水。
