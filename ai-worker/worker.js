/** Kalkalili AI (deploy 1) - a small Cloudflare Worker between the Kalkalili app and the Claude API (separate from the fitness app).
 * The API key lives here as a secret (never inside the app).
 * Secrets: ANTHROPIC_API_KEY, APP_KEY (optional - same value goes into the app). Vars: MODEL, DEALS_LIMIT. KV binding LIMITS (daily limit).
 */
const cors = { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Methods': 'GET, POST, OPTIONS', 'Access-Control-Allow-Headers': 'Content-Type, X-App-Key' };
const json = (o, s = 200) => new Response(JSON.stringify(o), { status: s, headers: { 'Content-Type': 'application/json; charset=utf-8', ...cors } });
const apiKey = env => { const raw = String(env.ANTHROPIC_API_KEY || ''), m = raw.match(/sk-ant-[A-Za-z0-9_-]{20,}/); return m ? m[0] : raw.replace(/[^\x21-\x7E]/g, ''); };
export default {
  async fetch(req, env) {
    try {
      if (req.method === 'OPTIONS') return new Response(null, { headers: cors });
      const p = new URL(req.url).pathname;
      if (p === '/deals') return await deals(req, env);
      if (p === '/test') return json({ ok: true, key: !!env.ANTHROPIC_API_KEY, kv: !!env.LIMITS, model: env.MODEL });
      return json({ error: 'not found' }, 404);
    } catch (e) { return json({ error: 'תקלה בשרת', detail: String(e && e.message || e).slice(0, 200) }, 500); }
  }
};
/* ---------- deals (Kalkalili smart shopping) ---------- */
const DEALS_SYS = `You are a careful shopping-deals researcher for a shopper in Israel. Use web search to find where the requested item can be bought NOW at the lowest real price, from stores that ship to Israel or have Israeli branches.
How to search (use several different searches, not one):
- Search in Hebrew AND in English, with the exact model, and add words like "מבצע", "אאוטלט", "sale", "outlet", "הנחה".
- Also check the Israeli stores that fit the product type (given below as "stores to check"), and the brand's Israeli site; Zap price listings are useful for any type; Amazon/AliExpress only if they ship to Israel with known shipping. Don't waste searches on stores that don't sell this type of product.
- If the shopper lists stores they trust, check each of them specifically (site: search).
- If the shopper already found a price, try hard to beat it; if you can't, say so in "advice".
Rules:
- Prefer the exact model/size the user gave. If the description is vague, pick the most likely common variant and say so in "assumption".
- Only report prices you actually saw in search results or pages; never invent prices, stores or links. Prices in ILS (convert from USD/EUR only if needed and say "~").
- Mark coupon/club-only prices in "note". Flag suspicious deals.
- "market" = the typical price range you saw across stores.
Answer with ONE JSON object only, no prose, no code fences:
{"assumption":"","market":{"low":0,"typical":0,"high":0},"offers":[{"store":"","price":0,"url":"","note":""}],"advice":"one or two short Hebrew sentences: is now a good time to buy, or wait (e.g. a sale season soon)"}
Up to 5 offers, cheapest first. All text fields in Hebrew except store names and URLs.`;
async function deals(req, env) {
  if (req.method !== 'POST') return json({ error: 'POST only' }, 405);
  if (env.APP_KEY && req.headers.get('X-App-Key') !== env.APP_KEY) return json({ error: 'מפתח השרת לא נכון' }, 401);
  let b; try { b = await req.json(); } catch { return json({ error: 'bad json' }, 400); }
  const item = String(b.item || '').slice(0, 120).trim(), details = String(b.details || '').slice(0, 300), target = +b.target || 0, id = String(b.id || '').slice(0, 40);
  const KIND = { wear: 'arba4.co.il, shoesonline.co.il, Terminal X, Factory 54, Foot Locker IL, Mega Sport, Next IL',
    elec: 'KSP, Ivory, Bug, Payngo, Machsanei Hashmal, Zap, iDigital, Office Depot IL', home: 'IKEA IL, ACE, Home Center, Fox Home, Golf&Co, Zap, Machsanei Hashmal',
    sport: 'Mega Sport, Decathlon IL, Foot Locker IL, Zap', other: 'Zap, KSP, Ivory, Terminal X' };
  const kind = KIND[b.kind] ? b.kind : 'other';
  const stores = (Array.isArray(b.stores) ? b.stores : []).map(x => String(x).slice(0, 60)).slice(0, 12), found = b.found && +b.found.price > 0 ? {store: String(b.found.store || '').slice(0, 60), price: Math.round(+b.found.price)} : null;
  if (!item) return json({ error: 'אין מוצר' }, 400);
  const limit = +env.DEALS_LIMIT || 15; let key = null, used = 0;
  if (env.LIMITS) {
    key = 'DEALS:' + (id || 'anon') + ':' + new Date().toISOString().slice(0, 10);
    used = +(await env.LIMITS.get(key)) || 0;
    if (used >= limit) return json({ error: `הגעת ל-${limit} חיפושים היום. נמשיך מחר` }, 429);
  }
  const ask = `מוצר: ${item}${details ? `\nפרטים: ${details}` : ''}${target ? `\nמחיר יעד של הקונה: ${target} ש"ח` : ''}\nstores to check for this type: ${KIND[kind]}${stores.length ? `\nחנויות שהקונה סומך עליהן (לבדוק כל אחת): ${stores.join(', ')}` : ''}${found ? `\nהקונה כבר מצא: ${found.price} ש"ח ב-${found.store} - נסה למצוא זול יותר` : ''}`;
  let messages = [{ role: 'user', content: ask }], out = {}, text = '';
  for (let turn = 0; turn < 3; turn++) {
    const r = await fetch('https://api.anthropic.com/v1/messages', { method: 'POST',
      headers: { 'x-api-key': apiKey(env), 'anthropic-version': '2023-06-01', 'content-type': 'application/json' },
      body: JSON.stringify({ model: env.MODEL || 'claude-haiku-5-5', max_tokens: 4000, system: DEALS_SYS, messages,
        tools: [{ type: 'web_search_20250305', name: 'web_search', max_uses: 10 }] }) });
    out = await r.json().catch(() => ({}));
    if (!r.ok) return json({ error: 'החיפוש לא זמין כרגע', detail: out.error && out.error.message }, 502);
    text = (out.content || []).filter(x => x.type === 'text').map(x => x.text).join('\n');
    if (out.stop_reason !== 'pause_turn') break;
    messages = [...messages, { role: 'assistant', content: out.content }];
  }
  if (key) await env.LIMITS.put(key, String(used + 1), { expirationTtl: 60 * 60 * 48 });
  const m = text.match(/\{[\s\S]*\}/); let data = null; try { data = m && JSON.parse(m[0]); } catch {}
  if (!data) return json({ error: 'לא הצלחתי לקרוא את התוצאות', raw: text.slice(0, 500) }, 502);
  const okUrl = u => /^https?:\/\//.test(String(u || ''));
  data.offers = (Array.isArray(data.offers) ? data.offers : []).filter(o => o && o.store && +o.price > 0).slice(0, 5)
    .map(o => ({ store: String(o.store).slice(0, 60), price: Math.round(+o.price), url: okUrl(o.url) ? String(o.url).slice(0, 500) : '', note: String(o.note || '').slice(0, 160) }));
  return json({ ...data, left: key ? limit - used - 1 : null, at: new Date().toISOString() });
}
