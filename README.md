# A股智能投研终端（Android）

Kotlin + Jetpack Compose 原生 Android MVP。以离线研究和本地记录为主，不伪造实时行情。

## 功能
- 总览、股票库、选股、研究、自选、预警、风控、笔记
- 示例股票检索与自选管理
- 本地保存自选股、研究笔记和预警规则
- 五维手动研究评分
- 仓位与止损风险估算

## 数据边界
当前未接入实时行情、财务数据或自动预警推送。示例资料仅用于演示；评分由用户手动填写，不构成自动评级或投资建议。

## 云端构建
GitHub Actions 在 push 到 main 或手动触发时构建 Debug APK。完成后从 Actions 运行记录的 Artifacts 下载 AStockResearchAndroid-debug-apk。


Build workflow updated to use current Android SDK command-line tools.
