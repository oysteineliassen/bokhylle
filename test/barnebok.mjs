// Røyktest av Barnebokhylla på emulator. Tar skjermbilder underveis (skjerm-*.png). QUICK=1: bare oppstart (release-bygget).
import { execSync } from 'node:child_process';

const PKG = 'no.oystein.barnebok';
const sh = (c) => execSync(c, { encoding: 'utf8', maxBuffer: 64 << 20 }).trim();
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const shot = (name) => { try { sh(`adb shell screencap -p /sdcard/s.png && adb pull /sdcard/s.png skjerm-${process.env.QUICK ? 'rel-' : ''}${name}.png`); } catch {} };
const log = () => { try { return sh('adb logcat -d -s Barnebok:D'); } catch { return ''; } };
function nodes() {
  for (let i = 0; i < 5; i++) {
    try {
      sh('adb shell uiautomator dump /sdcard/ui.xml');
      return [...sh('adb shell cat /sdcard/ui.xml').matchAll(/<node [^>]*>/g)].flatMap(([a]) => {
        const get = (k) => (a.match(new RegExp(` ${k}="([^"]*)"`)) || [])[1] || '';
        const b = (get('bounds').match(/\d+/g) || []).map(Number);
        return b.length === 4 ? [{ text: get('text'), desc: get('content-desc'), x: (b[0] + b[2]) >> 1, y: (b[1] + b[3]) >> 1, b }] : [];
      });
    } catch {}
  }
  return [];
}
const visible = () => nodes().map((n) => n.text || n.desc).filter(Boolean).join(' | ');
function fail(msg) {
  console.error(`FEIL: ${msg}\nSynlig: ${visible()}\n${log()}`);
  try { console.error(sh('adb shell dumpsys activity activities | grep -E "ResumedActivity|mCurrentFocus" | head -5')); } catch {}
  try { console.error(sh('adb shell cat /sdcard/ui.xml').slice(0, 6000)); } catch {}
  try { console.error(sh(`adb logcat -d -t 400 | grep -iE "barnebok|ANR|Skipped" | tail -40`)); } catch {}
  try { console.error(sh('adb logcat -d -s AndroidRuntime:E | tail -60')); } catch {}
  shot('feil');
  process.exit(1);
}
async function need(re, what, ms = 15000) {
  for (const end = Date.now() + ms; Date.now() < end; await sleep(600)) {
    const all = nodes();
    // Emulatorens startskjerm kan henge og legge en dialog over appen («Pixel Launcher isn't responding»).
    const wait = all.some((n) => /isn(&apos;|')t responding/.test(n.text)) && all.find((n) => n.text === 'Wait');
    if (wait && !all.some((n) => /Barnebokhylla isn/.test(n.text))) { tap(wait); continue; }
    const n = all.find((n) => re.test(n.text) || re.test(n.desc));
    if (n) return n;
  }
  fail(`fant ikke ${what} (${re})`);
}
const tapAt = (x, y) => sh(`adb shell input tap ${Math.round(x)} ${Math.round(y)}`);
const tap = (n) => tapAt(n.x, n.y);
const back = () => sh('adb shell input keyevent KEYCODE_BACK');
// uiautomator låser retningen mens den leser skjermen, så emulatoren kan overse at den skal snus. Prøv til den har snudd.
async function rotate(to) {
  for (let i = 0; i < 6; i++) {
    sh(`adb shell settings put system user_rotation ${1 - to}`);
    sh('adb shell settings put system accelerometer_rotation 0');
    sh(`adb shell settings put system user_rotation ${to}`);
    await sleep(2500);
    if (new RegExp(`mCurrentRotation=ROTATION_${to ? 90 : 0}\\b`).test(sh('adb shell dumpsys window displays'))) return;
  }
  fail('emulatoren lot seg ikke snu');
}
function alive() {
  try { sh(`adb shell pidof ${PKG}`); } catch { fail('appen kjører ikke (krasj?)'); }
  if (sh('adb logcat -d -s AndroidRuntime:E').includes(PKG)) fail('krasj i logcat');
}

sh('adb shell wm size 540x1170');
sh('adb shell wm density 210');
sh('adb logcat -c');
sh('adb shell input keyevent KEYCODE_WAKEUP');
sh('adb shell wm dismiss-keyguard || true');
sh('adb shell settings put global hide_error_dialogs 1');
sh('adb shell settings put system accelerometer_rotation 0');
sh('adb shell settings put system user_rotation 0');
sh(`adb shell am start -W -n ${PKG}/.MainActivity`);
await need(/Ingen bøker ennå/, 'tom bokhylle', 30000);
shot('1-tom');

// Ny bok via skjermen, og slett den igjen.
tap(await need(/^Ny bok$/, 'knappen Ny bok'));
tap(await need(/^Tittel$/, 'tittelfeltet'));
sh("adb shell input text 'Prove'");
tap(await need(/^Lag boka$/, 'Lag boka'));
await need(/^Velg bilder|Velg bilder$/, 'importknappene');
shot('2-ny-bok');
if (process.env.QUICK) { alive(); console.log('Hurtigtest OK'); process.exit(0); }
tap(await need(/^Slett boka$/, 'Slett boka'));
tap(await need(/^Slett$/, 'bekreft sletting'));
await need(/Ingen bøker ennå/, 'tom bokhylle etter sletting');
console.log('Ny bok OK');

// Import og behandling.
sh(`adb shell am broadcast -n ${PKG}/.TestReceiver -a ${PKG}.TEST_IMPORT`);
let rows = [];
for (const end = Date.now() + 150000; Date.now() < end;) {
  await sleep(3000);
  sh(`adb shell am broadcast -n ${PKG}/.TestReceiver -a ${PKG}.TEST_REPORT`);
  await sleep(1000);
  const last = log().split('test: slutt').slice(-2)[0] ?? '';
  rows = [...last.matchAll(/test: oppslag (\d+) status=(\d) str=(\d+)x(\d+) deling=(\S+) v=\[(.*?)\] h=\[(.*?)\]/g)].slice(-3);
  if (rows.length === 3 && rows.every((r) => r[2] !== '0')) break;
}
rows.forEach((r) => console.log('  ' + r[0]));
if (!/import nye=3 doble=1 feil=0/.test(log())) fail('importen ga ikke 3 nye og 1 dobbel');
if (rows.length !== 3 || rows.some((r) => r[2] !== '1')) fail('oppslagene ble ikke behandlet');
const [cover, day, night] = rows;
if (cover[5] !== 'null') fail('forsiden skal ikke deles');
if (Math.abs(+day[5] - 0.5) > 0.05 || !/tur/.test(day[6]) || !/skogen/.test(day[7])) fail('oppslaget ble ikke delt riktig');
// Mørk høyreside: hele oppslaget må fortsatt være med.
if (+night[3] < +night[4] * 1.3 || !/natt/.test(night[6]) || !/sov/.test(night[7])) fail('siden med mørk illustrasjon ble kuttet bort');
alive();
console.log('Import OK');

// Lesing stående: forsiden, så venstre og høyre side.
await need(/^Bjørnen$/, 'boka i hylla');
shot('3-hylle');
tap(await need(/^Les Bjørnen$/, 'omslaget'));
await need(/^1 av 3$/, 'leseren');
shot('4-forside');
const [w, h] = [...sh('adb shell wm size').matchAll(/(\d+)x(\d+)/g)].at(-1).slice(1).map(Number);
tapAt(w * 0.93, h * 0.5);
await need(/Bjørnen gikk en tur/, 'teksten på venstre side');
shot('5-staende');
sh(`adb shell input swipe ${w * 0.8 | 0} ${h * 0.3 | 0} ${w * 0.2 | 0} ${h * 0.3 | 0} 200`);
await need(/i den store skogen/, 'teksten på høyre side');
// Snu telefonen: samme oppslag, begge tekstene.
await rotate(1);
await need(/Bjørnen gikk en tur/, 'venstre tekst liggende');
await need(/i den store skogen/, 'høyre tekst liggende');
shot('6-liggende');
tapAt(h * 0.5, w * 0.4);
await need(/^2 av 3$/, 'knappene liggende');
tap(await need(/^Skjul teksten$/, 'Skjul teksten'));
await sleep(800);
if (/en tur/.test(visible())) fail('teksten ble ikke skjult');
shot('7-uten-tekst');
await rotate(0);
await need(/^2 av 3$/, 'samme oppslag etter å ha snudd tilbake');
back();
await need(/^Ny bok$/, 'tilbake i hylla');
alive();
console.log('Lesing OK');

// Rette tekst og endre delingen.
tap(await need(/^Rediger Bjørnen$/, 'Rediger'));
await need(/^Les boka$/, 'bokskjermen');
shot('8-bok');
tap(await need(/· Bjørnen gikk/, 'oppslaget'));
await need(/^Tekst på venstre side$/, 'tekstfeltene');
shot('9-oppslag');
back();
await need(/^Les boka$/, 'bokskjermen igjen');
alive();
console.log('Redigering OK');
