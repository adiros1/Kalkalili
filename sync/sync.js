// כלכלילי סנכרון - מושך תנועות (כולל עסקאות בקליטה) ויתרות מהבנק ומהכרטיסים, ושולח לגיליון Google שלך.
// הרצה רגילה (מתוזמנת):   node sync.js
// כניסה ידנית עם חלון (קוד SMS בפעם הראשונה):   node sync.js --login hapoalim
'use strict';
const fs = require('fs');
const path = require('path');
const { createScraper } = require('israeli-bank-scrapers');
const puppeteer = require('puppeteer');
const { HOME, PROFILES, COMPANIES, loadConfig, log } = require('./lib');

const args = process.argv.slice(2);
const LOGIN = args.includes('--login') ? (args[args.indexOf('--login') + 1] || 'hapoalim') : null;
const FORCE = args.includes('--now') || !!LOGIN;
const DAYS_BACK = 60;
const LOCK = path.join(HOME, 'sync.lock');
const BACKOFF = path.join(HOME, 'backoff.json');
const readBackoff = () => { try { return JSON.parse(fs.readFileSync(BACKOFF, 'utf8')); } catch (e) { return {}; } };
const writeBackoff = b => { try { fs.writeFileSync(BACKOFF, JSON.stringify(b)); } catch (e) {} };

const jlmDay = iso => iso ? new Date(iso).toLocaleDateString('en-CA', { timeZone: 'Asia/Jerusalem' }) : '';

function takeLock() {
  try {
    if (fs.existsSync(LOCK)) {
      const t = +fs.readFileSync(LOCK, 'utf8');
      if (Date.now() - t < 20 * 60 * 1000) return false; // הרצה אחרת עדיין רצה
    }
    fs.writeFileSync(LOCK, String(Date.now()));
    return true;
  } catch (e) { return true; }
}
const freeLock = () => { try { fs.unlinkSync(LOCK); } catch (e) {} };

const ask = q => new Promise(res => { process.stdout.write(q); process.stdin.resume(); process.stdin.once('data', d => { process.stdin.pause(); res(String(d).trim()); }); });

// איזה דפדפן להפעיל: Chrome של puppeteer אם הורד בהצלחה, אחרת Edge (מותקן בכל Windows) או Chrome רגיל
function findBrowser() {
  const cands = [];
  try { cands.push(puppeteer.executablePath()); } catch (e) {}
  const pf = process.env['ProgramFiles'] || 'C:\\Program Files', pf86 = process.env['ProgramFiles(x86)'] || 'C:\\Program Files (x86)', la = process.env.LOCALAPPDATA || '';
  cands.push(path.join(pf86, 'Microsoft', 'Edge', 'Application', 'msedge.exe'), path.join(pf, 'Microsoft', 'Edge', 'Application', 'msedge.exe'),
    path.join(pf, 'Google', 'Chrome', 'Application', 'chrome.exe'), path.join(pf86, 'Google', 'Chrome', 'Application', 'chrome.exe'),
    path.join(la, 'Google', 'Chrome', 'Application', 'chrome.exe'));
  return cands.find(p => p && fs.existsSync(p));
}

// דפדפן שנשאר פתוח מריצה קודמת (נתקעה / נסגרה באמצע) נועל את הפרופיל - סוגרים אותו לפני שמתחילים
function killStale(dir) {
  try {
    const ps = `Get-CimInstance Win32_Process -Filter "name='msedge.exe' or name='chrome.exe'" | Where-Object { $_.CommandLine -like '*${dir.replace(/'/g, "''")}*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }`;
    require('child_process').execFileSync('powershell', ['-NoProfile', '-Command', ps], { stdio: 'ignore', timeout: 20000 });
  } catch (e) {}
  for (const f of ['SingletonLock', 'SingletonCookie', 'SingletonSocket', 'lockfile']) { try { fs.unlinkSync(path.join(dir, f)); } catch (e) {} }
}

async function scrapeOne(companyId, creds, visible) {
  killStale(path.join(PROFILES, companyId));
  const startDate = new Date(Date.now() - DAYS_BACK * 864e5);
  // פרופיל דפדפן קבוע לכל חברה: הבנק "זוכר" את המחשב, ולא מבקש קוד SMS בכל פעם
  const exe = findBrowser();
  if (!exe) throw new Error('No browser found (Edge/Chrome)');
  const browser = await puppeteer.launch({
    executablePath: exe,
    // לא headless: הבנק מזהה דפדפן "בלי מסך" כמכשיר חדש ושולח קוד SMS. ברקע החלון פשוט מחוץ למסך.
    headless: false,
    userDataDir: path.join(PROFILES, companyId),
    defaultViewport: null,
    args: ['--lang=he-IL', '--disable-blink-features=AutomationControlled', ...(visible ? ['--window-position=60,40', '--window-size=1200,850'] : ['--window-position=-32000,-32000', '--window-size=1280,900'])],
  });
  try {
    const scraper = createScraper({
      companyId, startDate, combineInstallments: false, showBrowser: !!visible,
      browser, skipCloseBrowser: true, futureMonthsToScrape: 2,
      defaultTimeout: visible ? 180000 : 60000,
    });
    const r = await scraper.scrape(creds);
    if (visible && !r.success) {
      log(`[${companyId}] login not finished: ${r.errorType} ${r.errorMessage || ''}`);
      await ask('\n>>> If the bank asked for an SMS code: type it in the browser window, finish logging in (tick "remember this device" if offered),\n>>> then come back here and press Enter... ');
    }
    return r;
  } finally {
    await browser.close().catch(() => {});
  }
}

function toRows(companyId, result) {
  return (result.accounts || []).map(acc => ({
    companyId,
    accountNumber: String(acc.accountNumber || ''),
    balance: typeof acc.balance === 'number' ? acc.balance : null,
    txns: (acc.txns || []).map(t => ({
      // אותו מבנה hash כמו כספיון - כדי שלא ייווצרו כפילויות מול השורות הקיימות
      hash: `${t.date}_${t.chargedAmount}_${t.description}_${t.memo || ''}_${companyId}_${acc.accountNumber}`,
      date: jlmDay(t.date),
      amount: t.chargedAmount,
      description: t.description || '',
      memo: t.memo || '',
      category: t.category || '',
      account: String(acc.accountNumber || ''),
      currency: t.originalCurrency || '',
      originalAmount: t.originalAmount,
      chargeDate: jlmDay(t.processedDate),
      id: t.identifier != null ? String(t.identifier) : '',
      type: t.type || '',
      status: t.status || 'completed',
    })),
  }));
}

async function post(cfg, payload) {
  const res = await fetch(cfg.url, {
    method: 'POST', headers: { 'Content-Type': 'text/plain;charset=utf-8' },
    body: JSON.stringify({ key: cfg.secrets.syncKey, ...payload }), redirect: 'follow',
  });
  const text = await res.text();
  let j; try { j = JSON.parse(text); } catch (e) { throw new Error('Unexpected answer from Apps Script: ' + text.slice(0, 200)); }
  if (!j.ok) throw new Error('Apps Script refused: ' + (j.error || 'unknown'));
  return j;
}

async function main() {
  const cfg = loadConfig();
  if (!cfg) { console.log('Not set up yet. Run setup.bat first.'); process.exitCode = 1; return; }
  const h = +new Date().toLocaleString('en-US', { timeZone: 'Asia/Jerusalem', hour: '2-digit', hour12: false });
  if (!FORCE && h >= 1 && h < 6) return; // לא מסנכרנים באמצע הלילה
  if (!takeLock()) { log('another sync is still running - skipping'); return; }
  try {
    const list = LOGIN ? [LOGIN] : cfg.companies;
    const results = [], bo = readBackoff();
    for (const companyId of list) {
      // אחרי כישלון - מחכים 6 שעות לפני ניסיון חוזר ברקע, כדי שהבנק לא ישלח SMS כל שעה
      if (!FORCE && bo[companyId] && Date.now() - bo[companyId] < 6 * 36e5) { log(`[${companyId}] waiting after last failure - skipped (run login.bat / sync-now.bat to retry now)`); continue; }
      const creds = cfg.secrets[companyId];
      if (!creds) { log(`[${companyId}] no credentials - skipping`); continue; }
      const t0 = Date.now();
      try {
        let r = await scrapeOne(companyId, creds, !!LOGIN);
        // כאל: לפעמים כרטיס אחד לא נטען (תקלה זמנית אצלם) - מנסים שוב עד פעמיים, כי הכניסה כבר שמורה ולא עולה SMS
        for (let k = 0; k < 2 && !r.success && /failed to fetch/i.test(String(r.errorMessage || '')); k++) {
          log(`[${companyId}] ${r.errorMessage} - retrying in 20s`);
          await new Promise(res => setTimeout(res, 20000));
          r = await scrapeOne(companyId, creds, !!LOGIN);
        }
        if (r.success) {
          const accounts = toRows(companyId, r);
          const n = accounts.reduce((a, x) => a + x.txns.length, 0), p = accounts.reduce((a, x) => a + x.txns.filter(t => t.status === 'pending').length, 0);
          log(`[${companyId}] OK - ${accounts.length} accounts, ${n} transactions (${p} pending), ${Math.round((Date.now() - t0) / 1000)}s`);
          results.push({ companyId, ok: true, accounts }); delete bo[companyId];
        } else {
          log(`[${companyId}] FAILED - ${r.errorType} ${r.errorMessage || ''}`);
          results.push({ companyId, ok: false, error: r.errorType || 'GENERIC', message: String(r.errorMessage || '').slice(0, 300) });
          // המתנה של 6 שעות רק כשהבעיה בכניסה (קוד SMS / סיסמה / timeout בכניסה). תקלה זמנית במשיכת נתונים - מנסים שוב בשעה הבאה
          if (/TIMEOUT|TWO_FACTOR|INVALID_PASSWORD|CHANGE_PASSWORD|ACCOUNT_BLOCKED/.test(String(r.errorType)) || /redirect/i.test(String(r.errorMessage || ''))) bo[companyId] = Date.now();
        }
      } catch (e) {
        log(`[${companyId}] ERROR - ${e.message}`);
        results.push({ companyId, ok: false, error: 'CRASH', message: String(e.message).slice(0, 300) });
      }
    }
    writeBackoff(bo);
    if (!results.length) return;
    const j = await post(cfg, { action: 'sync', runAt: new Date().toISOString(), results });
    log(`sent to sheet: +${j.added || 0} new, ${j.updated || 0} updated, ${j.pending || 0} pending`);
  } finally {
    freeLock();
  }
}

// יציאה מפורשת: שאריות של דפדפן/טיימרים מהספרייה לא ישאירו את התהליך תקוע
main().catch(e => { log('FATAL ' + e.message); freeLock(); process.exitCode = 1; }).finally(() => setTimeout(() => process.exit(), 1500));
