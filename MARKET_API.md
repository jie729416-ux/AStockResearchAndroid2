# A股看盘网页 - 行情 API

## 已提交内容
- `market.html`：手机适配的行情看盘前端，支持自选股、手动刷新、15/30/60秒刷新和接口配置。
- `worker/src/index.js`：Cloudflare Worker 行情代理，调用腾讯公开行情接口并转换为网页统一 JSON。
- `worker/wrangler.toml`：Worker 部署配置。

## 部署网页
GitHub Pages 工作流会在网页文件更新后自动部署。成功后在仓库 Settings → Pages 查看实际域名，访问该域名下的 `/market.html`。

## 部署行情 API（需要你自己的 Cloudflare 账号）
1. 在电脑或手机浏览器登录 Cloudflare Dashboard，创建 Worker。
2. 将 `worker/src/index.js` 内容粘贴到 Worker 编辑器，部署名称可使用 `astock-market-api`。
3. Worker 部署成功后，得到类似 `https://astock-market-api.<你的子域>.workers.dev` 的 HTTPS 地址。
4. 网页行情 API 根地址填写 Worker 地址后缀 `/api`，例如 `https://astock-market-api.<你的子域>.workers.dev/api`。
5. 打开 `market.html`，保存接口地址，点击“立即刷新”。

也可在本地安装 Wrangler 后，从仓库 `worker` 目录运行 `npx wrangler deploy`。需要先完成 Cloudflare 登录。

## API 约定
GET `/api/quotes?symbols=sh600519,sz000858`

成功响应：
```json
{
  "source": "腾讯公开行情接口（非交易所直连）",
  "serverTime": "2026-12-14T01:30:15.000Z",
  "data": [
    {
      "code": "sh600519",
      "name": "贵州茅台",
      "price": 1400.0,
      "change": 3.2,
      "changePct": 0.23,
      "amount": null,
      "updatedAt": "09:30:15",
      "intraday": []
    }
  ],
  "missing": []
}
```

当前代理从腾讯公开接口读取快照报价，支持最新价、较昨收涨跌额、涨跌幅和报价时间。成交额及分时序列暂不提供，页面会如实显示缺失，不会造数。后续可接入获授权的行情供应商，补齐分时、K线、成交额和更稳定的数据质量。

## 重要限制
- 当前使用腾讯公开行情接口作个人原型验证，不是交易所直连，不保证实时性、连续可用性、准确性或商业使用权；可能延迟、限流、屏蔽或改变格式。
- 15秒自动刷新只在网页打开时执行；休市期间报价通常不会变化。
- 需要稳定、低延迟或商业用途时，应更换为获得授权的证券行情 API。
- Worker 当前为公开只读接口。正式长期使用前应设置 CORS 来源白名单、速率限制和访问保护；不要在前端写入任何密钥。
- 该网页和接口仅供研究参考，不构成投资建议。
