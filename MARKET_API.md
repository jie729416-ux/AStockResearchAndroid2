# A股看盘网页 - 行情 API 契约

## 当前状态
网页前端已建立（market.html），但仓库尚未部署行情后端。没有 API 地址时页面明确显示未连接，不伪造价格。

## 接口
GET /api/quotes?symbols=sh600519,sz000858

必须通过 HTTPS 提供，并允许网页域名跨域访问（CORS）。建议响应：

```json
{
  "source": "授权行情数据源名称",
  "serverTime": "2026-12-14T09:30:15+08:00",
  "data": [
    {
      "code": "sh600519",
      "name": "贵州茅台",
      "price": 1400.00,
      "change": 3.20,
      "changePct": 0.23,
      "amount": 123456789,
      "updatedAt": "09:30:15",
      "intraday": [
        {"time": "09:30", "price": 1398.2},
        {"time": "09:31", "price": 1400.0}
      ]
    }
  ]
}
```

字段说明：
- code: 交易所前缀 + 六位代码，sh/sz/bj。
- price/change/changePct/amount: 数值；不可用时返回 null，不得填造数据。
- intraday: 可选分时序列；没有时返回空数组。
- source/serverTime: 必须标明数据源与服务器时间，方便判断延迟。

## 安全与运行要求
1. 行情供应商 API Key 只能放在服务端环境变量/密钥管理中，禁止写入 market.html。
2. 服务端校验 symbols，限制单次代码数、请求频率和并发。
3. 返回 CORS 白名单，仅允许已部署的网页域名。
4. 保留原始行情时间戳、数据源名称、延迟与错误状态。
5. 自动刷新仅在页面打开期间运行；网页关闭后不承诺后台刷新。
6. 免费公开行情源可能延迟、限流或变更；商用/稳定实时行情需取得供应商授权。

## 网页入口
GitHub Pages 部署完成后访问仓库 Pages 根域名下的 /market.html。
