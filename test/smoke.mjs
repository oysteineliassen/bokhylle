// Røyktest av Bokhylle på emulator (kjøres i GitHub Actions). Tar skjermbilder underveis (skjerm-*.png).
// Testes på qa-bygget (krympet som release, med testmottakeren). QUICK=1: bare oppstart og bibliotek (release-bygget).
import { execSync } from 'node:child_process';

const PKG = 'no.oystein.bokhylle';
const QUICK = process.env.QUICK === '1';
const sh = (c) => execSync(c, { encoding: 'utf8', maxBuffer: 64 << 20 }).trim();
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const prefix = QUICK ? 'rel-' : '';

function shot(name) {
  try { sh(`adb shell screencap -p /sdcard/s.png && adb pull /sdcard/s.png skjerm-${prefix}${name}.png`); } catch {}
}
function log() { try { return sh(`adb logcat -d -s Bokhylle:D`); } catch { return ''; } }
function fail(msg) {
  console.error('FEIL: ' + msg);
  try { console.error('UI:\n' + nodes(dump()).map((n) => `${JSON.stringify(n.text)} ${JSON.stringify(n.desc)} [${n.b}]`).join('\n')); } catch {}
  try { console.error(sh('adb shell wm size') + ' ' + sh('adb shell wm density')); } catch {}
  console.error('Bokhylle-logg:\n' + log());
  try { console.error(sh(`adb logcat -d -s AndroidRuntime:E | tail -80`)); } catch {}
  shot('feil');
  process.exit(1);
}
function dump() {
  for (let i = 0; i < 5; i++) {
    try {
      sh('adb shell uiautomator dump /sdcard/ui.xml');
      return sh('adb shell cat /sdcard/ui.xml');
    } catch { }
  }
  return '';
}
function nodes(xml) {
  const out = [];
  for (const m of xml.matchAll(/<node [^>]*>/g)) {
    const a = m[0];
    const text = (a.match(/ text="([^"]*)"/) || [])[1] || '';
    const desc = (a.match(/ content-desc="([^"]*)"/) || [])[1] || '';
    const b = (a.match(/bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/) || []).slice(1).map(Number);
    if (b.length === 4) out.push({ text: text.replace(/&amp;/g, '&').replace(/&quot;/g, '"'), desc, x: (b[0] + b[2]) >> 1, y: (b[1] + b[3]) >> 1, b });
  }
  return out;
}
const visible = () => nodes(dump()).map((n) => n.text || n.desc).filter(Boolean).join(' | ');
async function waitFor(pred, ms = 15000) {
  const end = Date.now() + ms;
  while (Date.now() < end) {
    const n = nodes(dump()).find(pred);
    if (n) return n;
    await sleep(700);
  }
  return null;
}
async function need(re, what, ms) {
  const n = await waitFor((n) => re.test(n.text) || re.test(n.desc), ms);
  if (!n) fail(`fant ikke ${what} (${re}). Synlig: ` + visible());
  return n;
}
const tap = (n) => sh(`adb shell input tap ${n.x} ${n.y}`);
async function hideKeyboard() {
  let shown = false;
  try { shown = /mInputShown=true/.test(sh('adb shell dumpsys input_method')); } catch {}
  if (shown) { sh('adb shell input keyevent KEYCODE_BACK'); await sleep(800); }
}
const type = (t) => sh(`adb shell input text '${t.replace(/ /g, '%s')}'`);
function assertAlive() {
  let pid = '';
  try { pid = sh(`adb shell pidof ${PKG}`); } catch {}
  if (!pid) fail('appen kjører ikke (krasj?)');
  if (sh(`adb logcat -d -s AndroidRuntime:E`).includes(PKG)) fail('krasj i logcat');
}

sh('adb logcat -c');
sh('adb shell input keyevent KEYCODE_WAKEUP');
// Emulatorens startskjerm kan krasje og legge en melding over appen. Krasj i appen fanges av assertAlive.
sh('adb shell settings put global hide_error_dialogs 1');
sh('adb shell wm dismiss-keyguard || true');
sh(`adb shell am start -W -n ${PKG}/.MainActivity`);

// 0. Oppgradering (UPGRADE=1): boka laget i forrige release skal overleve databaseendringer i den nye versjonen.
if (process.env.UPGRADE === '1') {
  await need(/^Testboka$/, 'boka fra forrige versjon etter oppgradering', 30000);
  assertAlive();
  tap(await need(/^Testboka$/, 'boka fra forrige versjon'));
  await need(/^Omslag$/, 'bokskjermen etter oppgradering');
  assertAlive();
  shot('0-oppgradert');
  console.log('Oppgradering fra forrige release OK');
  process.exit(0);
}

// 1. Tomt bibliotek
await need(/Ingen bøker ennå/, 'tomt bibliotek', 30000);
shot('1-bibliotek-tomt');
console.log('Bibliotek OK');

// 2. Ny bok via skjermen
tap(await need(/^Ny bok$/, 'knappen Ny bok'));
tap(await need(/^Tittel$/, 'tittelfelt'));
type('Testboka');
tap(await need(/^Forfatter$/, 'forfatterfelt'));
type('Ola Nordmann');
await hideKeyboard();
tap(await need(/^Opprett bok uten sider$/, 'Opprett bok'));
await need(/^0 sider$/, 'bokskjermen');
shot('2-ny-bok');
// Tilbake til biblioteket (første «tilbake» kan gå med til å skjule tastaturet).
for (let i = 0; i < 3 && !(await waitFor((n) => n.text === 'Testboka' || n.desc === 'Testboka', 1500)); i++) {
  sh('adb shell input keyevent KEYCODE_BACK');
}
await need(/^Testboka$/, 'boka i biblioteket');
assertAlive();
shot('3-bibliotek');
console.log('Ny bok OK');

if (QUICK) {
  console.log('Hurtigtest OK');
  process.exit(0);
}

// 3. Import og OCR av syntetiske boksider (testmottakeren i debug-bygget).
async function report() {
  sh('adb logcat -c');
  sh(`adb shell am broadcast -n ${PKG}/.TestReceiver -a ${PKG}.TEST_REPORT`);
  for (let i = 0; i < 20; i++) {
    await sleep(500);
    const l = log();
    const end = l.match(/RAPPORT-SLUTT (\d+)/);
    if (!end) continue;
    const parts = [...l.matchAll(/RAPPORT\[(\d+)\] (.*)$/gm)].sort((a, b) => a[1] - b[1]).map((m) => m[2]);
    try { return JSON.parse(parts.join('')); } catch (e) { console.log('kunne ikke lese rapport', e.message); }
  }
  return null;
}
sh(`adb shell am broadcast -n ${PKG}/.TestReceiver -a ${PKG}.TEST_IMPORT`);
let rep = null;
const end = Date.now() + 240000;
while (Date.now() < end) {
  await sleep(4000);
  rep = await report();
  const pages = rep?.pages ?? [];
  console.log(`  ${pages.filter((p) => p.status !== 0).length} av ${pages.length} sider behandlet`);
  // Ferdig når alle sider er behandlet og boka er bygget om (sidetall og oppsett er satt; tomt oppsett = ikke ennå).
  if (pages.length > 0 && pages.every((p) => p.status !== 0) && pages.every((p) => p.status !== 1 || p.layout)) break;
}
if (!rep || !rep.pages.length) fail('fikk ingen rapport fra testmottakeren');
console.log(JSON.stringify(rep, null, 1).slice(0, 6000));
const pages = rep.pages;
if (pages.length !== 9) fail(`ventet 9 sider (duplikatet hoppes over, oppslaget blir to), fikk ${pages.length}`);
// Sidetallet kan være lest («9») eller utledet fra naboene («(9)»).
const num = (p) => p.number ?? (p.inferred || '').replace(/[()]/g, '');
const i9 = pages.findIndex((p) => num(p) === '9'), i10 = pages.findIndex((p) => num(p) === '10');
if (i9 < 0 || i10 !== i9 + 1) fail(`oppslaget ble ikke delt i side 9 og 10 i riktig rekkefølge: ${pages.map(num).join(',')}`);
if (!pages.some((p) => p.number === '7')) fail('den liggende siden 7 ble ikke snudd og lest: ' + pages.map(num).join(','));
if (pages.some((p) => p.status !== 1)) fail('noen sider feilet: ' + pages.map((p) => p.status).join(','));
const numbers = pages.map((p) => p.number).filter(Boolean);
if (numbers.length < 7) fail('fant for få sidetall: ' + numbers.join(','));
if (pages.some((p) => !p.crop || p.crop === '0.0,0.0,1.0,0.0,1.0,1.0,0.0,1.0')) fail('siden ble ikke beskåret');
if (!pages.some((p) => /hyllen|bladd/.test(p.text))) fail('OCR-teksten mangler forventede ord');
assertAlive();
console.log('Import og OCR OK');

// 4. Sortering: sidetallene skal stå i stigende rekkefølge, og side 5 mangler.
const order = pages.map((p) => parseInt(p.number ?? p.inferred?.replace(/[()]/g, ''), 10)).filter((n) => !isNaN(n));
for (let i = 1; i < order.length; i++) if (order[i] < order[i - 1]) fail('feil rekkefølge: ' + order.join(','));
const six = pages.find((p) => p.number === '6');
if (six && !/HOPP/.test(six.flags)) fail('side 6 burde vært flagget for hopp (side 5 mangler): ' + six.flags);
// Kontrollskjermen viser manglende side.
sh(`adb shell am force-stop ${PKG}`);
sh(`adb shell am start -W -n ${PKG}/.MainActivity`);
tap(await need(/^Testbok OCR$/, 'testboka i biblioteket', 20000));
tap(await need(/^Kontroller rekkefølge/, 'Kontroller rekkefølge'));
await need(/^Mangler 5$/, 'manglende side 5');
shot('4-kontroll');
// «Rett opp liggende bilder»: alt står nå riktig vei, så ingenting skal snus.
sh('adb logcat -c');
tap(await need(/^Rett opp liggende bilder$/, 'knappen Rett opp liggende bilder'));
let orientLine = '';
for (let i = 0; i < 60 && !orientLine; i++) { await sleep(1000); orientLine = (log().match(/retning: \d+ av \d+ bilder rotert/) || [''])[0]; }
console.log('  ' + (orientLine || 'ingen svar fra retningssjekken'));
if (!/retning: 0 av/.test(orientLine)) fail('retningssjekken snudde sider som allerede sto riktig: ' + orientLine);
assertAlive();
// Velg sider etter sidetall og eksporter dem. Valget skal kunne avsluttes med «tilbake».
tap(await need(/^Velg sider$/, 'knappen Velg sider'));
tap(await need(/^Skriv sidetall$/, 'knappen Skriv sidetall'));
tap(await need(/^F\.eks\. 407/, 'feltet for sidetall'));
type('9-10');
await need(/^2 sider funnet$/, 'sidene som ble funnet');
await hideKeyboard();
tap(await need(/^Velg$/, 'Velg'));
await need(/^2 valgt$/, 'antall valgte');
shot('4b-valgt');
tap(await need(/^Eksporter valgte til chat$/, 'eksportknappen'));
await need(/^Analyser 2 sider på nytt$/, 'eksportvinduet');
await need(/^Del sidefil 1$/, 'Del-knappen');
shot('4c-eksport');
tap(await need(/^Lukk$/, 'Lukk'));
await need(/^Avslutt valg$/, 'valget etter at eksportvinduet er lukket');
await sleep(1000);
// Beskjær bare de valgte, etter tur. Utsnittet lagres uendret, så siden behandles på nytt med samme resultat.
tap(await need(/^Juster beskjæring på valgte$/, 'Juster beskjæring på valgte'));
await need(/^Beskjær side \(?9\)? \(1 av 2\)$/, 'første valgte side');
tap(await need(/^Lagre og neste$/, 'Lagre og neste'));
await need(/^Beskjær side \(?10\)? \(2 av 2\)$/, 'andre valgte side');
sh('adb shell input keyevent KEYCODE_BACK');
await need(/^2 valgt$/, 'valget etter beskjæringen');
assertAlive();
let recropped = null;
for (let k = 0; k < 20; k++) {
  await sleep(2000);
  recropped = (await report())?.pages ?? [];
  if (recropped.length === 9 && recropped.every((p) => p.status === 1 && p.layout)) break;
}
if (recropped.length !== 9 || recropped.some((p) => p.status !== 1)) fail('siden ble ikke behandlet ferdig etter «Lagre og neste»');
if (recropped.map(num).join() !== pages.map(num).join()) fail('sidene endret seg etter ny beskjæring: ' + recropped.map(num).join());
sh('adb shell input keyevent KEYCODE_BACK');
await need(/^Velg sider$/, 'kontrollskjermen etter avsluttet valg');
const [W, H] = sh('adb shell wm size').match(/(\d+)x(\d+)/).slice(1).map(Number);
// Plassen i rutenettet huskes etter beskjæring. Emulatorskjermen er så liten at ni sider må rulles.
const scrollDown = () => sh(`adb shell input swipe ${W >> 1} ${Math.round(H * 0.75)} ${W >> 1} ${Math.round(H * 0.25)} 250`);
// Valget ligger nederst i sidearket, som må rulles på en liten skjerm.
const openCrop = async () => {
  await need(/· nr\. \d+ i boka$/, 'sidearket');
  for (let k = 0; k < 4; k++) {
    const n = await waitFor((n) => /^\s*Juster beskjæring$/.test(n.text) && n.b[3] - n.b[1] > 10 && n.b[3] < H - 10, 1500);
    if (n) return tap(n);
    scrollDown();
    await sleep(700);
  }
  fail('fant ikke Juster beskjæring i sidearket');
};
for (let k = 0; k < 5; k++) { scrollDown(); await sleep(500); }
if (await waitFor((n) => /^Bare flaggede/.test(n.text), 1500)) fail('rutenettet lot seg ikke rulle');
tap(await need(/^Side \(?10\)?$/, 'side 10 nederst'));
await openCrop();
await need(/^Beskjær side \(?10\)?$/, 'beskjæringen av side 10');
sh('adb shell input keyevent KEYCODE_BACK');
await need(/^Side \(?10\)?$/, 'side 10 etter beskjæring (plassen ble glemt)');
// Bla til siden før i beskjæringen.
tap(await need(/^Side \(?10\)?$/, 'side 10'));
await openCrop();
tap(await need(/^Forrige side$/, 'Forrige side'));
await need(/^Beskjær side \(?9\)?$/, 'beskjæringen av side 9');
await need(/^Lagre og neste$/, 'Lagre og neste');
shot('4d-beskjaer');
sh('adb shell input keyevent KEYCODE_BACK');
await need(/^Side \(?9\)?$/, 'side 9 etter beskjæring');
assertAlive();
sh('adb shell input keyevent KEYCODE_BACK');
console.log('Sortering og kontrollskjerm OK');

// 4b. Tekstopprydding (ML Kit): orddeling slått sammen, topptekst fjernet, faktaboks funnet.
const rep4 = await report();
const texts = rep4.pages.map((p) => p.text).join('\n');
if (!/bokhandel/.test(texts)) fail('orddelingen «bok-/handel» ble ikke slått sammen: ' + texts.slice(0, 1500));
if (/TESTBOKA|KAPITTEL EN/.test(texts)) fail('løpende topptekst står fortsatt i teksten');
if (!rep4.pages.some((p) => /"type":"box"/.test(p.layout))) fail('faktaboksen (farget bakgrunn) ble ikke funnet');
console.log('Tekstopprydding OK');

// 5. Claude via testserveren: hele boka som batch, deretter én side som vanlig kall.
const { spawn } = await import('node:child_process');
const mock = spawn('node', [new URL('./mock-claude.mjs', import.meta.url).pathname], { stdio: 'inherit' });
process.on('exit', () => mock.kill());
await sleep(1000);
sh('adb reverse tcp:8089 tcp:8089');
const claudeCmd = (mode) => sh(`adb shell am broadcast -n ${PKG}/.TestReceiver -a ${PKG}.TEST_CLAUDE --es mode ${mode}`);
claudeCmd('batch');
let claudeRep = null;
const claudeEnd = Date.now() + 180000;
let polled = false;
while (Date.now() < claudeEnd) {
  await sleep(5000);
  claudeRep = await report();
  const done = (claudeRep?.pages ?? []).filter((p) => p.source === 'claude').length;
  console.log(`  Claude: ${done} av ${claudeRep?.pages?.length} sider, åpne batcher ${claudeRep?.openJobs}`);
  if (done === pages.length) break;
  if (!polled && claudeRep?.openJobs > 0) { claudeCmd('poll'); polled = true; }
}
if (!claudeRep || claudeRep.pages.some((p) => p.source !== 'claude')) fail('sidene ble ikke analysert av Claude: ' + JSON.stringify(claudeRep).slice(0, 2000));
const lay = claudeRep.pages[0].layout;
if (!/"type":"figure"/.test(lay) || !/"image":"\//.test(lay)) fail('figuren ble ikke klippet ut: ' + lay);
if (!/Visste du\?/.test(lay)) fail('faktaboksen mangler: ' + lay);
if (!(claudeRep.usage.usd > 0)) fail('forbruket ble ikke logget: ' + JSON.stringify(claudeRep.usage));
const numbers2 = claudeRep.pages.map((p) => p.number).filter(Boolean);
if (numbers2.length < 7) fail('sidetallene forsvant etter Claude: ' + numbers2.join(','));
// Testboka bruker «Auto»: siden med faktaboks skal få Sonnet, rene tekstsider Haiku (i samme batch).
const kall = await (await fetch('http://127.0.0.1:8089/kall')).json();
console.log('  modeller i batchen: ' + JSON.stringify(kall.models));
if (!kall.models?.['claude-sonnet-5-5'] || !kall.models?.['claude-haiku-5-5']) fail('«Auto» valgte ikke både Sonnet og Haiku: ' + JSON.stringify(kall.models));
const usdBatch = claudeRep.usage.usd;
claudeCmd('single');
let single = false;
for (let i = 0; i < 20 && !single; i++) {
  await sleep(3000);
  const r = await report();
  single = r && r.usage.usd > usdBatch;
}
if (!single) fail('enkeltkallet til Claude ble ikke logget');
assertAlive();
console.log('Claude OK');

// 5b. Tegn figurene på nytt (SVG fra testserveren), og tilbake til fotoet for én figur.
sh('adb logcat -c');
sh(`adb shell am broadcast -n ${PKG}/.TestReceiver -a ${PKG}.TEST_DRAW`);
let drawLine = '';
for (let i = 0; i < 60 && !drawLine; i++) { await sleep(2000); drawLine = (log().match(/test: tegning .*/) || [''])[0]; }
console.log('  ' + (drawLine || 'ingen svar fra tegnetesten'));
const dm = drawLine.match(/kandidater=(\d+) status=(\w+) tegnet=(\d+) bilde=(\d+)x(\d+) foto=(\w+) tilside=(\w+) igjen=(\d+) etter=(\d+)/);
if (!dm) fail('tegnetesten ga ikke svar: ' + drawLine);
const [, cand, wstate, drawn, bw, bh, photoKept, parked, again, afterRevert] = dm;
if (wstate !== 'SUCCEEDED' || +drawn !== +cand || +drawn < 1) fail(`figurene ble ikke tegnet på nytt: ${drawLine}`);
if (+bw < 800 || +bh < 100) fail('tegningen ble ikke gjort om til et bilde: ' + drawLine);
if (photoKept !== 'true') fail('fotoet ble ikke tatt vare på: ' + drawLine);
if (+afterRevert !== +drawn - 1) fail('«Bruk fotoet igjen» virket ikke: ' + drawLine);
if (parked !== 'true') fail('tegningen ble ikke lagt til side ved «Bruk fotoet igjen»: ' + drawLine);
if (+again !== +drawn) fail('«Bruk tegningen igjen» virket ikke: ' + drawLine);
assertAlive();
console.log('Tegning OK');

// 5b2. Figurer via chat: eksporter figurfilen og importer en tegningsfil (den ene figuren som ble satt tilbake til foto).
sh('adb logcat -c');
sh(`adb shell am broadcast -n ${PKG}/.TestReceiver -a ${PKG}.TEST_FIGURES`);
let figLine = '';
for (let i = 0; i < 30 && !figLine; i++) { await sleep(1500); figLine = (log().match(/test: figurfil .*/) || [''])[0]; }
console.log('  ' + (figLine || 'ingen svar fra figurfiltesten'));
const fm = figLine.match(/eksportert=(\d+) kontekst=(\d+) importert=(\d+) hoppet=(\d+) annenbok=(\w+) oppskrift=(\w+) tegninger=(\d+)/);
if (!fm) fail('figurfiltesten ga ikke svar: ' + figLine);
const [, fExported, fContext, fAdded, fSkipped, fWrongBook, fRecipe, fDrawings] = fm;
if (fRecipe !== 'true') fail('figurfilen mangler oppskriften (LES-MEG.md / tegninger.py): ' + figLine);
if (+fExported !== 1 || +fContext !== 1) fail('figurfilen skulle hatt den ene figuren som ikke er tegnet, med utsnitt: ' + figLine);
if (+fAdded !== 1 || +fSkipped !== 1) fail('tegningene ble ikke lagt inn (eller den ukjente ble ikke hoppet over): ' + figLine);
if (fWrongBook !== 'true') fail('tegninger for en annen bok ble ikke avvist: ' + figLine);
if (+fDrawings !== +drawn) fail('alle figurene skulle nå vært tegninger: ' + figLine);
assertAlive();
console.log('Figurfil OK');

// 5b3. Sideanalyse via chat: eksporter sidefilen og importer analysene (sidenes egne svar, så boka ikke endres).
sh('adb logcat -c');
sh(`adb shell am broadcast -n ${PKG}/.TestReceiver -a ${PKG}.TEST_PAGES`);
let pageLine = '';
for (let i = 0; i < 40 && !pageLine; i++) { await sleep(1500); pageLine = (log().match(/test: sidefil .*/) || [''])[0]; }
console.log('  ' + (pageLine || 'ingen svar fra sidefiltesten'));
const pm = pageLine.match(/sider=(\d+) deler=(\d+) bilder=(\d+) oppskrift=(\w+) medsvar=(\d+) importert=(\d+) hoppet=(\d+) annenbok=(\w+) uendret=(\w+) delt=(\w+)/);
if (!pm) fail('sidefiltesten ga ikke svar: ' + pageLine);
const [, pPages, pParts, pImages, pRecipe, pWith, pAdded, pSkipped, pWrongBook, pSame, pShared] = pm;
if (pShared !== 'true') fail('en analysefil delt rett til appen blir ikke kjent igjen: ' + pageLine);
if (+pPages < 1 || +pParts !== Math.ceil(+pPages / 20)) fail('feil oppdeling av sidefilene: ' + pageLine);
if (+pImages !== Math.min(+pPages, 20)) fail('sidefilen skulle hatt et bilde per side: ' + pageLine);
if (pRecipe !== 'true') fail('sidefilen mangler oppskrift, skjema eller sider.py: ' + pageLine);
if (+pAdded !== +pWith || +pSkipped !== 1) fail('analysene ble ikke lagt inn (eller den ukjente ble ikke hoppet over): ' + pageLine);
if (pWrongBook !== 'true') fail('analyser for en annen bok ble ikke avvist: ' + pageLine);
if (pSame !== 'true') fail('importerte analyser endret seg underveis: ' + pageLine);
assertAlive();
console.log('Sidefil OK');

// 5c. Dollarkursen fra Norges Bank (ekte nett; en ekstern tjeneste som er nede, skal ikke stoppe testen).
sh('adb logcat -c');
sh(`adb shell am broadcast -n ${PKG}/.TestReceiver -a ${PKG}.TEST_RATE`);
let rateLine = '';
for (let i = 0; i < 20 && !rateLine; i++) { await sleep(1500); rateLine = (log().match(/test: kurs .*/) || [''])[0]; }
console.log('  ' + (rateLine || 'ingen svar fra kurstesten'));
if (/test: kurs \d/.test(rateLine)) console.log('Kurs OK'); else console.log('ADVARSEL: fikk ikke hentet kursen fra Norges Bank');
assertAlive();

// 6. Leseren: åpne boka, bla med trykk i høyre tredjedel, åpne menyen i midten.
sh(`adb shell am force-stop ${PKG}`);
sh(`adb shell am start -W -n ${PKG}/.MainActivity`);
tap(await need(/^Testbok OCR$/, 'testboka', 20000));
tap(await need(/^Les$/, 'Les-knappen'));
await need(/Tekst fra Claude for side/, 'teksten i leseren', 20000);
const before = visible();
sh(`adb shell input tap ${Math.round(W * 0.9)} ${Math.round(H / 2)}`);
await sleep(1500);
const after = visible();
shot('6-leser');
if (before === after) fail(`trykk til høyre bladde ikke: ${before}`);
// Trykk midt på en tekstlinje: midten av en figur åpner figuren i fullskjerm, ikke menyen.
const line = nodes(dump()).find((n) => n.text && n.b[1] > H * 0.05 && n.b[3] < H * 0.9 && !/^\d|\//.test(n.text));
sh(`adb shell input tap ${Math.round(W / 2)} ${line ? line.y : Math.round(H * 0.1)}`);
await need(/^Vis original$/, 'menyen (Vis original)');
await need(/^Skrift$/, 'skriftvalg i menyen');
shot('7-meny');
// Bytt skrifttype og skriftstørrelse: gir ny paginering med et annet antall skjermsider (krasjet før).
tap(await need(/^Sans$/, 'skrifttypen Sans'));
await sleep(2500);
assertAlive();
for (let k = 0; k < 3; k++) { tap(await need(/^Større skrift$/, 'A+')); await sleep(1200); }
assertAlive();
tap(await need(/^Serif$/, 'skrifttypen Serif'));
await sleep(2500);
assertAlive();
tap(await need(/^Vis original$/, 'Vis original'));
await need(/^Marker område$/, 'originalbildet');
shot('8-original');
sh('adb shell input keyevent KEYCODE_BACK');
assertAlive();
// Figurvisningen: «Tegn på nytt»/«Bruk fotoet igjen» skal synes på skjermen (lå før under kanten).
let fig = null;
for (let k = 0; k < 8 && !fig; k++) {
  fig = await waitFor((n) => n.desc === 'En tegning av en bokhylle', 1500);
  if (!fig) { sh(`adb shell input tap ${Math.round(W * 0.9)} ${Math.round(H / 2)}`); await sleep(800); }
}
if (!fig) fail('fant ingen figur i leseren');
tap(fig);
const figButton = await need(/^(Tegn på nytt|Bruk fotoet igjen)$/, 'knappen i figurvisningen');
if (figButton.b[3] > H || figButton.b[1] < 0) fail('knappen i figurvisningen er utenfor skjermen: ' + figButton.b.join(','));
shot('9-figur');
sh('adb shell input keyevent KEYCODE_BACK');
await sleep(800);
assertAlive();
// Langt trykk på en tekstlinje: marker setningen, og så (samme sted) sett bokmerke. Bla videre og gå tilbake til bokmerket.
const longPress = (n) => sh(`adb shell input swipe ${n.x} ${n.y} ${n.x} ${n.y} 900`);
const textLine = await need(/Tekst fra Claude for side/, 'en tekstlinje');
longPress(textLine);
tap(await need(/^Marker teksten$/, 'markeringsvalget etter langt trykk'));
await sleep(1200);
longPress(textLine);
await need(/^Fjern markeringen$/, 'den lagrede markeringen');
tap(await need(/^Sett bokmerke her$/, 'bokmerkevalget'));
await sleep(1200);
for (let k = 0; k < 2; k++) { sh(`adb shell input tap ${Math.round(W * 0.9)} ${Math.round(H / 2)}`); await sleep(900); }
tap(await need(/^Gå til bokmerke$/, 'knappen for å gå til bokmerket'));
await sleep(1200);
if (await waitFor((n) => n.desc === 'Gå til bokmerke', 1500)) fail('gikk ikke til bokmerket');
shot('10-bokmerke');
// Bunnlinjen viser bokens sidetall og appens eget skjermsidenummer.
await need(/^s\. .+ \d+ \/ \d+$/, 'bunnlinjen med sidetall og skjermsidenummer');
assertAlive();
console.log('Leser OK');

// 7. Eksport/import og sikkerhetskopi (tur-retur på telefonen).
sh('adb logcat -c');
sh(`adb shell am broadcast -n ${PKG}/.TestReceiver -a ${PKG}.TEST_BACKUP`);
let backupLine = '';
for (let i = 0; i < 40 && !backupLine; i++) { await sleep(1500); backupLine = (log().match(/test: backup .*/) || [''])[0]; }
console.log(backupLine);
if (!backupLine) fail('sikkerhetskopi-testen ga ikke svar');
if (!/uuid=true/.test(backupLine) || !/sider=(\d+)\/\1 /.test(backupLine) || !/tekst=true/.test(backupLine)) fail('eksport/import ga ikke samme bok: ' + backupLine);
if (/figurer=0 /.test(backupLine)) fail('figurene ble ikke med i eksporten');
if (!/skadet=true/.test(backupLine)) fail('skadet fil ble ikke avvist');
if (!/tegninger=true/.test(backupLine)) fail('tegnede figurer fulgte ikke med i eksporten');
const epubSize = +(backupLine.match(/epub=(\d+)/) || [0, 0])[1];
if (epubSize < 1000) fail('EPUB-filen er for liten');
let epubLine = '';
for (let i = 0; i < 20 && !epubLine; i++) { epubLine = (log().match(/test: epubinnhold .*/) || [''])[0]; if (!epubLine) await sleep(1000); }
console.log('  ' + (epubLine || 'ingen svar fra EPUB-testen'));
if (!/gyldig=true br=true/.test(epubLine)) fail('EPUB-en er ikke gyldig XHTML, eller mangler linjeskift: ' + epubLine);
const [, coverW, coverH] = epubLine.match(/omslag=(\d+)x(\d+)/) || [];
if (Math.abs(coverW - 420) > 6 || +coverH !== 630) fail('de hvite margene rundt omslaget ble ikke fjernet: ' + epubLine);
if (!/lenker=4\/4 /.test(epubLine)) fail('lenkene til fotnoter og kilder i EPUB-en virker ikke: ' + epubLine);
if (!/DEL 1: SOLEN <ol> 1 Lys 2 Varme <\/ol> Kilder /.test(epubLine) || /SOLEN 9/.test(epubLine)) fail('innholdslisten i EPUB-en er feil: ' + epubLine);
let breakLine = '';
for (let i = 0; i < 20 && !breakLine; i++) { breakLine = (log().match(/test: skille .*/) || [''])[0]; if (!breakLine) await sleep(1000); }
console.log('  ' + (breakLine || 'ingen svar fra skilletesten'));
if (!/sider=a\*\|a\*a epub=2/.test(breakLine)) fail('stjernen mellom to deler av teksten mangler: ' + breakLine);
let indentLine = '';
for (let i = 0; i < 20 && !indentLine; i++) { indentLine = (log().match(/test: innrykk .*/) || [''])[0]; if (!indentLine) await sleep(1000); }
console.log('  ' + (indentLine || 'ingen svar fra innrykktesten'));
if (!indentLine.includes('blokker=-,first,hanging_inset9,hanging_inset9,first,-+,first ')) fail('innrykkene i boka ble ikke funnet: ' + indentLine);
if (!/leser=00:vanlig,i0:tett,iik:tett,i(ik)?:tett,i0:tett,00:luft,i0:tett /.test(indentLine)) fail('innrykkene vises feil i leseren: ' + indentLine);
if (!indentLine.includes('epub=-,inn,heng inne,heng inne,inn,luft,inn')) fail('innrykkene mangler i EPUB-en: ' + indentLine);
const txtSize = +(backupLine.match(/txt=(\d+)/) || [0, 0])[1];
if (txtSize < 100) fail('tekstfilen er for liten');
assertAlive();
console.log('Sikkerhetskopi OK');

console.log('Alt OK');
process.exit(0); // ellers holder mock-serveren (barneprosessen) node i live
