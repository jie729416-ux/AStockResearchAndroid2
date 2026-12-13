# A股智能投研终端（Android）

Kotlin + Jetpack Compose 原生 Android MVP。以离线研究和本地记录为主，不伪造实时行情。

## 功能
- 总览、股票库、选股、研究、自选、投资组合、预警、风控、笔记
- 本地持仓台账：现金、股数、成本价、手动参考价、参考市值、浮动盈亏与组合占比
- 本地交易流水：买入/卖出日期、代码、股数、价格、费用和交易备注
- 示例股票检索与自选管理
- 本地保存自选股、研究笔记和预警规则
- 五维手动研究评分
- 仓位与止损风险估算

## 数据边界
当前未接入实时行情、财务数据或自动预警推送。组合参考价需用户手动维护，不是实时行情。示例资料仅用于演示；评分由用户手动填写，不构成自动评级或投资建议。

## 云端构建
GitHub Actions 在 push 到 main 或手动触发时构建 Debug APK。完成后从 Actions 运行记录的 Artifacts 下载 AStockResearchAndroid-debug-apk。


Build workflow updated to use current Android SDK command-line tools.

## 版本说明
- 1.7.0：新增本地投资组合持仓管理与盈亏估算；不包含券商账户同步或自动行情更新。
- 1.8.0：新增本地买卖交易流水与成交额、费用汇总；暂不自动计算已实现盈亏或同步券商。
