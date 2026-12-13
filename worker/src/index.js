export default {
  async fetch(request) {
    const url = new URL(request.url);
    const origin = request.headers.get("Origin") || "*";
    const cors = {
      "Access-Control-Allow-Origin": origin,
      "Access-Control-Allow-Methods": "GET, OPTIONS",
      "Access-Control-Allow-Headers": "Content-Type",
      "Vary": "Origin"
    };
    if (request.method === "OPTIONS") return new Response(null, { headers: cors });
    if (request.method !== "GET" || url.pathname !== "/api/quotes") {
      return json({ error: "Not found" }, 404, cors);
    }
    const raw = url.searchParams.get("symbols") || "";
    const symbols = [...new Set(raw.split(",").map(normalizeSymbol).filter(Boolean))].slice(0, 60);
    if (!symbols.length) return json({ error: "Provide A-share symbols" }, 400, cors);
    try {
      const endpoint = "https://qt.gtimg.cn/q=" + encodeURIComponent(symbols.join(",")) + "&_=" + Date.now();
      const upstream = await fetch(endpoint, {
        headers: { "User-Agent": "Mozilla/5.0", "Referer": "https://gu.qq.com/" },
        cf: { cacheTtl: 0, cacheEverything: false }
      });
      if (!upstream.ok) throw new Error("Upstream HTTP " + upstream.status);
      const body = new TextDecoder("gb18030").decode(await upstream.arrayBuffer());
      const quotes = [];
      const re = /v_(sh|sz|bj)(\d{6})="([^"]*)";/g;
      for (const match of body.matchAll(re)) {
        const f = match[3].split("~");
        if (f.length < 33) continue;
        const price = Number(f[3]);
        const previousClose = Number(f[4]);
        const pct = Number(f[32]);
        if (![price, previousClose, pct].every(Number.isFinite)) continue;
        const change = price - previousClose;
        const rawTime = f[30] || "";
        const updatedAt = /^\d{14}$/.test(rawTime)
          ? rawTime.slice(8, 10) + ":" + rawTime.slice(10, 12) + ":" + rawTime.slice(12, 14)
          : rawTime;
        quotes.push({
          code: match[1] + match[2],
          name: f[1] || match[2],
          price,
          change: Number(change.toFixed(4)),
          changePct: pct,
          amount: null,
          updatedAt,
          intraday: []
        });
      }
      return json({
        source: "腾讯公开行情接口（非交易所直连）",
        serverTime: new Date().toISOString(),
        data: quotes,
        missing: symbols.filter(s => !quotes.some(q => q.code === s))
      }, 200, cors);
    } catch (error) {
      return json({ error: "行情上游请求失败", detail: String(error.message || error) }, 502, cors);
    }
  }
};

function normalizeSymbol(value) {
  const s = String(value || "").trim().toLowerCase();
  const m = s.match(/^(sh|sz|bj)?(\d{6})$/);
  if (!m) return null;
  const code = m[2];
  const market = m[1] || (/^[69]/.test(code) ? "sh" : /^[48]/.test(code) ? "bj" : "sz");
  return market + code;
}

function json(data, status, cors) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { ...cors, "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" }
  });
}
