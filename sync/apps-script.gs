// כלכלילי - הגשר בין הגיליון לאפליקציה (גרסה 2: סנכרון משלנו + יתרות + עסקאות בקליטה)
// המפתחות לא כתובים בקוד: הם נשמרים במאפייני הסקריפט. בפעם הראשונה מריצים setupKeys ומעתיקים מהיומן.
const CASPION = '_caspion';          // הלשונית הישנה של כספיון (נקראת אם קיימת)
const TX = 'kalkalili_tx';           // תנועות מהסנכרון החדש
const ST = 'kalkalili_status';       // יתרות ומצב סנכרון לכל חשבון
const HEAD = ['תאריך', 'סכום', 'תיאור', 'תיאור נוסף', 'קטגוריה', 'מספר חשבון', 'hash', 'מטבע', 'סכום מקורי', 'ת. חיוב', 'מזהה', 'סוג', 'סטטוס', 'מקור'];
const ST_HEAD = ['חברה', 'חשבון', 'יתרה', 'יתרה נכון ל', 'סנכרון מוצלח אחרון', 'ניסיון אחרון', 'שגיאה'];

// ---------- מפתחות ----------
function setupKeys() {
  const p = PropertiesService.getScriptProperties();
  const rnd = () => Utilities.getUuid().replace(/-/g, '') + Utilities.getUuid().replace(/-/g, '').slice(0, 8);
  const read = rnd(), write = rnd();
  p.setProperties({READ_KEY: read, WRITE_KEY: write});
  Logger.log('READ key (לאפליקציה בטלפון): ' + read);
  Logger.log('WRITE key (לתוכנת הסנכרון במחשב): ' + write);
  Logger.log('המפתחות הישנים כבר לא עובדים. אל תשלח את המפתחות לאף אחד.');
}
function key_(name) { return PropertiesService.getScriptProperties().getProperty(name) || ''; }
function same_(a, b) { // השוואה בזמן קבוע
  a = String(a || ''); b = String(b || '');
  if (!a || !b || a.length !== b.length) return false;
  let d = 0; for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return d === 0;
}

// ---------- קריאה (האפליקציה) ----------
function doGet(e) {
  const t = e && e.parameter && e.parameter.token;
  if (!same_(t, key_('READ_KEY'))) return json_({ok: false, error: 'unauthorized'});
  return json_({ok: true, updated: new Date().toISOString(), transactions: mergedTx_(), accounts: readStatus_()});
}

function mergedTx_() {
  const ours = readSheet_(TX), old = readSheet_(CASPION);
  const seen = {}, out = [];
  const nacc = a => String(a).replace(/^0+/, '');
  const k2 = t => [t.date, Math.round(t.amount * 100), nacc(t.account), t.description.trim()].join('|');
  ours.forEach(t => { seen[t.hash] = 1; seen[k2(t)] = 1; out.push(t); });
  // שורות ישנות של כספיון - רק אם אין כבר אותה תנועה מהסנכרון החדש
  old.forEach(t => { if (seen[t.hash] || seen[k2(t)]) return; out.push(t); });
  return out.map(t => { delete t.hash; return t; });
}

function readSheet_(name) {
  const sh = SpreadsheetApp.getActive().getSheetByName(name);
  if (!sh || sh.getLastRow() < 2) return [];
  const rows = sh.getDataRange().getValues();
  const head = rows.shift().map(h => String(h).trim());
  const c = n => head.indexOf(n);
  const C = {date: c('תאריך'), amount: c('סכום'), description: c('תיאור'), memo: c('תיאור נוסף'), category: c('קטגוריה'),
    account: c('מספר חשבון'), hash: head.findIndex(h => /^hash/.test(h)), currency: c('מטבע'), originalAmount: c('סכום מקורי'),
    chargeDate: c('ת. חיוב'), id: c('מזהה'), type: c('סוג'), status: c('סטטוס')};
  const day = v => v instanceof Date ? Utilities.formatDate(v, 'Asia/Jerusalem', 'yyyy-MM-dd') : String(v || '').slice(0, 10);
  const g = (r, k) => C[k] >= 0 ? r[C[k]] : '';
  return rows.filter(r => g(r, 'date') !== '' && g(r, 'amount') !== '').map(r => ({
    date: day(g(r, 'date')), amount: Number(g(r, 'amount')) || 0, description: String(g(r, 'description') || ''),
    memo: String(g(r, 'memo') || ''), category: String(g(r, 'category') || ''), account: String(g(r, 'account') || ''),
    hash: String(g(r, 'hash') || ''), currency: String(g(r, 'currency') || ''), originalAmount: Number(g(r, 'originalAmount')) || null,
    chargeDate: day(g(r, 'chargeDate')), id: String(g(r, 'id') || ''), type: String(g(r, 'type') || ''), status: String(g(r, 'status') || 'completed')
  }));
}

function readStatus_() {
  const sh = SpreadsheetApp.getActive().getSheetByName(ST);
  if (!sh || sh.getLastRow() < 2) return [];
  return sh.getRange(2, 1, sh.getLastRow() - 1, ST_HEAD.length).getValues().map(r => ({
    company: String(r[0]), account: String(r[1]), balance: r[2] === '' ? null : Number(r[2]),
    balanceAt: String(r[3] || ''), lastOk: String(r[4] || ''), lastRun: String(r[5] || ''), error: String(r[6] || '')
  }));
}

// ---------- כתיבה (תוכנת הסנכרון במחשב) ----------
function doPost(e) {
  let body;
  try { body = JSON.parse(e.postData.contents); } catch (x) { return json_({ok: false, error: 'bad request'}); }
  if (!same_(body.key, key_('WRITE_KEY'))) return json_({ok: false, error: 'unauthorized'});
  if (body.action !== 'sync' || !Array.isArray(body.results)) return json_({ok: false, error: 'bad request'});
  const lock = LockService.getScriptLock();
  lock.waitLock(30000);
  try { return json_(Object.assign({ok: true}, writeSync_(body))); }
  finally { lock.releaseLock(); }
}

function sheet_(name, head) {
  const ss = SpreadsheetApp.getActive();
  let sh = ss.getSheetByName(name);
  if (!sh) { sh = ss.insertSheet(name); sh.getRange(1, 1, 1, head.length).setValues([head]).setFontWeight('bold'); sh.setFrozenRows(1); }
  return sh;
}

function writeSync_(body) {
  const sh = sheet_(TX, HEAD), st = sheet_(ST, ST_HEAD);
  sh.getRange('A:N').setNumberFormat('@'); // טקסט - כדי שגוגל לא ישנה תאריכים ומספרי חשבון
  const last = sh.getLastRow();
  let rows = last > 1 ? sh.getRange(2, 1, last - 1, HEAD.length).getValues().map(r => r.map(String)) : [];
  const na = a => String(a).replace(/^0+/, ''); // "0764" ו-764 הם אותו חשבון
  st.getRange('B:B').setNumberFormat('@');
  const touched = {};
  body.results.filter(r => r.ok).forEach(r => (r.accounts || []).forEach(a => touched[na(a.accountNumber)] = 1));
  // עסקאות בקליטה מתחלפות בכל סנכרון: מה שנרשם סופית מגיע כשורה רגילה, ומה שבוטל - נעלם
  rows = rows.filter(r => !(r[12] === 'pending' && touched[na(r[5])]));
  const idx = {}; rows.forEach((r, i) => idx[r[6]] = i);
  let added = 0, updated = 0, pending = 0;
  const now = new Date().toISOString();
  const stRows = [], stIdx = {};
  // קורא את שורות המצב ומאחד כפילויות (אותו חשבון עם/בלי 0 בהתחלה) - נשארת האחרונה
  (st.getLastRow() > 1 ? st.getRange(2, 1, st.getLastRow() - 1, ST_HEAD.length).getValues() : []).forEach(r => {
    r[1] = na(r[1]); const k = r[0] + '|' + r[1];
    if (k in stIdx) stRows[stIdx[k]] = r; else { stIdx[k] = stRows.length; stRows.push(r); }
  });
  const setSt = (company, account, patch) => {
    account = na(account);
    const k = company + '|' + account;
    if (!(k in stIdx)) { stIdx[k] = stRows.length; stRows.push([company, account, '', '', '', '', '']); }
    const r = stRows[stIdx[k]];
    Object.keys(patch).forEach(c => r[ST_HEAD.indexOf(c)] = patch[c]);
  };
  body.results.forEach(res => {
    if (!res.ok) {
      const accs = stRows.filter(r => r[0] === res.companyId);
      if (!accs.length) setSt(res.companyId, '', {});
      stRows.filter(r => r[0] === res.companyId).forEach(r => { r[5] = now; r[6] = res.error + (res.message ? ': ' + res.message : ''); });
      return;
    }
    (res.accounts || []).forEach(a => {
      const acc = String(a.accountNumber);
      setSt(res.companyId, acc, {'ניסיון אחרון': now, 'סנכרון מוצלח אחרון': now, 'שגיאה': ''});
      if (a.balance !== null && a.balance !== undefined) setSt(res.companyId, acc, {'יתרה': a.balance, 'יתרה נכון ל': now});
      (a.txns || []).forEach(t => {
        const row = [t.date, t.amount, t.description, t.memo, t.category, acc, t.hash, t.currency, t.originalAmount == null ? '' : t.originalAmount,
          t.chargeDate, t.id, t.type, t.status, res.companyId].map(v => v == null ? '' : String(v));
        if (t.status === 'pending') { rows.push(row); pending++; return; }
        if (t.hash in idx) { if (rows[idx[t.hash]].join('\u0001') !== row.join('\u0001')) { rows[idx[t.hash]] = row; updated++; } }
        else { idx[t.hash] = rows.length; rows.push(row); added++; }
      });
    });
  });
  const okCo = {}; body.results.forEach(r => { if (r.ok) okCo[r.companyId] = 1; });
  const stOut = stRows.filter(r => !(r[1] === '' && okCo[r[0]])); // שורת "שגיאה כללית" נמחקת כשהחברה הצליחה
  rows.sort((x, y) => String(y[0]).localeCompare(String(x[0])));
  if (last > 1) sh.getRange(2, 1, last - 1, HEAD.length).clearContent();
  if (rows.length) sh.getRange(2, 1, rows.length, HEAD.length).setValues(rows);
  if (st.getLastRow() > 1) st.getRange(2, 1, st.getLastRow() - 1, ST_HEAD.length).clearContent();
  if (stOut.length) st.getRange(2, 1, stOut.length, ST_HEAD.length).setValues(stOut);
  return {added: added, updated: updated, pending: pending};
}

function json_(o) {
  return ContentService.createTextOutput(JSON.stringify(o)).setMimeType(ContentService.MimeType.JSON);
}

// בדיקה: מריצים (▶) ורואים ביומן כמה תנועות האפליקציה תקבל
function testApi() {
  const tx = mergedTx_();
  Logger.log('האפליקציה תקבל ' + tx.length + ' תנועות. חשבונות: ' + JSON.stringify(readStatus_()));
}
