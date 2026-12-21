// כלכלילי סנכרון - אשף הגדרה חד-פעמי
'use strict';
const path = require('path');
const { spawnSync } = require('child_process');
const readline = require('readline');
const { COMPANIES, loadConfig, saveConfig, HOME } = require('./lib');

const rl = readline.createInterface({ input: process.stdin, output: process.stdout });
let muted = false;
rl._writeToOutput = function (s) { if (muted && !/\n|\r/.test(s)) rl.output.write('*'); else rl.output.write(s); };
const q = (text, hidden) => new Promise(res => { rl.question(text, a => { muted = false; if (hidden) rl.output.write('\n'); res(a.trim()); }); muted = !!hidden; });
const yes = async text => /^y/i.test(await q(text + ' (y/n): '));

function line() { console.log('-'.repeat(60)); }

async function main() {
  if (process.argv.includes('--schedule')) return scheduleOnly();
  // הוספת חשבון אחד בלבד (למשל: node setup.js --add amex) - בלי לעבור שוב על כל השלבים
  const ai = process.argv.indexOf('--add');
  if (ai > -1) {
    const id = process.argv[ai + 1], c = COMPANIES[id];
    if (!c) { console.log('Unknown account. Options: ' + Object.keys(COMPANIES).join(', ')); process.exit(1); }
    const cfg = loadConfig(); if (!cfg) { console.log('Run setup first.'); process.exit(1); }
    console.log(`\n  Add ${c.name}\n`);
    const creds = {};
    for (const [f, label, hidden] of c.fields) creds[f] = await q(`  ${label}: `, hidden);
    cfg.secrets[id] = creds; if (!cfg.companies.includes(id)) cfg.companies.push(id);
    saveConfig(cfg); rl.close();
    console.log('\nSaved (encrypted). Running a sync now...\n');
    spawnSync(process.execPath, [path.join(__dirname, 'sync.js'), '--now'], { stdio: 'inherit' });
    return;
  }
  console.log('\n  KALKALILI SYNC - setup\n');
  console.log('  Your passwords are encrypted with Windows (DPAPI) and stored only on this computer,');
  console.log('  readable only by your Windows user. Nothing is sent anywhere except your own Google Sheet.\n');
  const old = loadConfig() || { companies: [], secrets: {} };
  const cfg = { companies: old.companies || [], secrets: old.secrets || {}, url: old.url || '' };

  line();
  console.log('STEP 1: connection to your Google Sheet (from the Apps Script you deployed)');
  const url = await q(`Web app URL (ends with /exec)${cfg.url ? ' [Enter = keep current]' : ''}: `);
  if (url) cfg.url = url;
  if (!/^https:\/\/script\.google\.com\/macros\/s\/.+\/exec$/.test(cfg.url)) { console.log('That does not look like an Apps Script /exec URL. Run setup again.'); process.exit(1); }
  const key = await q(`SYNC key (WRITE key from the Apps Script log)${cfg.secrets.syncKey ? ' [Enter = keep current]' : ''}: `, true);
  if (key) cfg.secrets.syncKey = key;

  line();
  console.log('STEP 2: bank and credit card logins');
  for (const [id, c] of Object.entries(COMPANIES)) {
    const has = !!cfg.secrets[id];
    if (!(await yes(`${c.name}${has ? ' (already set - change it?)' : ' - add?'}`))) {
      if (!has) cfg.companies = cfg.companies.filter(x => x !== id);
      continue;
    }
    const creds = {};
    for (const [f, label, hidden] of c.fields) creds[f] = await q(`  ${label}: `, hidden);
    cfg.secrets[id] = creds;
    if (!cfg.companies.includes(id)) cfg.companies.push(id);
  }
  if (!cfg.companies.length) { console.log('No accounts selected.'); process.exit(1); }
  saveConfig(cfg);
  console.log('\nSaved (encrypted) in ' + HOME);

  line();
  console.log('STEP 3: first sync. A browser window may open for Bank Hapoalim -');
  console.log('if the bank sends an SMS code, type it in that window (once). Next times it will remember this computer.\n');
  await q('Press Enter to start...');
  rl.close();
  const node = process.execPath;
  if (cfg.companies.includes('hapoalim')) spawnSync(node, [path.join(__dirname, 'sync.js'), '--login', 'hapoalim'], { stdio: 'inherit' });
  spawnSync(node, [path.join(__dirname, 'sync.js'), '--now'], { stdio: 'inherit' });

  return scheduleOnly();
}

async function scheduleOnly() {
  rl.close();
  const rl2 = readline.createInterface({ input: process.stdin, output: process.stdout });
  const q2 = t => new Promise(r => rl2.question(t, a => r(a.trim())));
  line();
  console.log('STEP 4: automatic sync every hour (07:00-01:00), also when the computer wakes up');
  const vbs = path.join(__dirname, 'run-hidden.vbs');
  const ps = `$a = New-ScheduledTaskAction -Execute 'wscript.exe' -Argument '"${vbs}"';` +
    `$t = New-ScheduledTaskTrigger -Once -At (Get-Date).Date.AddHours(7) -RepetitionInterval (New-TimeSpan -Hours 1) -RepetitionDuration (New-TimeSpan -Days 3650);` +
    `$s = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit (New-TimeSpan -Minutes 20) -MultipleInstances IgnoreNew;` +
    `Register-ScheduledTask -TaskName 'Kalkalili Sync' -Action $a -Trigger $t -Settings $s -Force | Out-Null; Write-Host 'Scheduled: every hour'`;
  spawnSync('powershell.exe', ['-NoProfile', '-Command', ps], { stdio: 'inherit' });

  const cas = spawnSync('schtasks', ['/query', '/fo', 'csv', '/nh'], { encoding: 'utf8' }).stdout || '';
  const tasks = [...new Set(cas.split(/\r?\n/).map(l => (l.split('","')[0] || '').replace(/^"/, '')).filter(n => /caspion/i.test(n)))];
  if (tasks.length) {
    console.log('\nFound Caspion scheduled tasks: ' + tasks.join(', '));
    console.log('Once you see the new sync working in the app, the Caspion tasks are no longer needed.');
    if (/^y/i.test(await q2('Disable them now? (y/n): '))) for (const t of tasks) spawnSync('schtasks', ['/change', '/tn', t, '/disable'], { stdio: 'inherit' });
  }
  rl2.close();
  line();
  console.log('DONE. Log file: ' + path.join(HOME, 'sync.log'));
  console.log('Hapoalim asks for a code again some day? Double-click login.bat.');
}
main().catch(e => { console.error('Setup failed:', e.message); process.exit(1); });
