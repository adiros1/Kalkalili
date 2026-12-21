// כלכלילי סנכרון - כלים משותפים: הגדרות, הצפנה (DPAPI של Windows), לוג
'use strict';
const fs = require('fs');
const path = require('path');
const os = require('os');
const { spawnSync } = require('child_process');

const HOME = path.join(process.env.APPDATA || path.join(os.homedir(), 'AppData', 'Roaming'), 'kalkalili-sync');
const CONFIG = path.join(HOME, 'config.json');
const LOG = path.join(HOME, 'sync.log');
const PROFILES = path.join(HOME, 'profiles');
fs.mkdirSync(PROFILES, { recursive: true });

const COMPANIES = {
  hapoalim: { name: 'Bank Hapoalim', fields: [['userCode', 'User code (קוד משתמש)'], ['password', 'Password', true]] },
  visaCal: { name: 'Visa Cal', fields: [['username', 'Username'], ['password', 'Password', true]] },
  isracard: { name: 'Isracard', fields: [['id', 'ID number (תעודת זהות)'], ['card6Digits', 'Last 6 digits of the card'], ['password', 'Password', true]] },
  max: { name: 'Max', fields: [['username', 'Username'], ['password', 'Password', true]] },
  amex: { name: 'American Express', fields: [['id', 'ID number (תעודת זהות)'], ['card6Digits', 'Last 6 digits of the card'], ['password', 'Password', true]] },
};

// הצפנה עם DPAPI: רק המשתמש הזה במחשב הזה יכול לפענח. הסיסמאות לא נשמרות בטקסט גלוי בשום מקום.
function ps(script, input) {
  const r = spawnSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', script], {
    env: { ...process.env, KK_IN: input }, encoding: 'utf8', windowsHide: true, maxBuffer: 10 * 1024 * 1024,
  });
  if (r.status !== 0) throw new Error('PowerShell failed: ' + (r.stderr || '').trim());
  return (r.stdout || '').trim();
}
function protect(text) {
  const b64 = Buffer.from(text, 'utf8').toString('base64');
  return ps('$s = ConvertTo-SecureString $env:KK_IN -AsPlainText -Force; ConvertFrom-SecureString $s', b64);
}
function unprotect(blob) {
  const b64 = ps('$s = ConvertTo-SecureString $env:KK_IN; $p = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($s); try { [Runtime.InteropServices.Marshal]::PtrToStringBSTR($p) } finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($p) }', blob);
  return Buffer.from(b64, 'base64').toString('utf8');
}

function loadConfig() {
  if (!fs.existsSync(CONFIG)) return null;
  const c = JSON.parse(fs.readFileSync(CONFIG, 'utf8'));
  c.secrets = c.secretsEnc ? JSON.parse(unprotect(c.secretsEnc)) : {};
  return c;
}
function saveConfig(c) {
  const { secrets, ...rest } = c;
  rest.secretsEnc = protect(JSON.stringify(secrets || {}));
  fs.writeFileSync(CONFIG, JSON.stringify(rest, null, 2));
}

function log(...a) {
  const line = new Date().toLocaleString('he-IL', { timeZone: 'Asia/Jerusalem' }) + '  ' + a.join(' ');
  console.log(line);
  try {
    if (fs.existsSync(LOG) && fs.statSync(LOG).size > 300 * 1024) fs.renameSync(LOG, LOG + '.old');
    fs.appendFileSync(LOG, line + '\n');
  } catch (e) { /* לוג הוא לא קריטי */ }
}

module.exports = { HOME, CONFIG, LOG, PROFILES, COMPANIES, protect, unprotect, loadConfig, saveConfig, log };
