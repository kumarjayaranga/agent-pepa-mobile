// Builds ui/v6.html (phone-first shell) from ui/index.html.  node build-v6.mjs
// On the phone, v6.html is installed AS /root/pepa/ui/index.html (the old page is kept there as index-pc.html).
// So never push this folder's index.html to the phone: it would bring back the PC layout. Push v6.html as index.html.
import { readFileSync, writeFileSync } from 'node:fs';
const dir = new URL('.', import.meta.url);
let h = readFileSync(new URL('index.html', dir), 'utf8');
const css = readFileSync(new URL('v6-phone.css', dir), 'utf8');
const must = (cond, what) => { if (!cond) { console.error('build-v6: not found: ' + what); process.exit(1); } };
const swap = (a, b, what) => { must(h.includes(a), what); h = h.replace(a, b); };

// 1. viewport: draw under the system bars, keyboard resizes the page
swap('<meta name="viewport" content="width=device-width, initial-scale=1">',
  '<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover, interactive-widget=resizes-content">', 'viewport');

// 2. drop the old 700px phone patch, add the phone shell
const a = h.indexOf('  /* =====================================================================\n     PHONE LAYOUT');
const b = h.indexOf('</style>', a);
must(a > 0 && b > a, 'old phone block');
h = h.slice(0, a) + css + h.slice(b);

// 3. dock: a MORE key at the end of the nav
const ico = {
  more: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"><rect x="4" y="4" width="6" height="6"/><rect x="14" y="4" width="6" height="6"/><rect x="4" y="14" width="6" height="6"/><rect x="14" y="14" width="6" height="6"/></svg>',
  files: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"><path d="M3 6h7l2 2h9v11H3z"/></svg>',
  skills: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"><path d="M14.7 6.3a4 4 0 0 0 5 5l-8.4 8.4a2.1 2.1 0 0 1-3-3z"/><path d="M14.7 6.3 17 4l3 3-2.3 2.3"/></svg>',
  desktop: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"><rect x="3" y="4" width="18" height="12"/><path d="M8 20h8M12 16v4"/></svg>',
  s5: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"><circle cx="12" cy="12" r="3"/><path d="M12 2v3M12 19v3M2 12h3M19 12h3M4.9 4.9l2.1 2.1M17 17l2.1 2.1M4.9 19.1 7 17M17 7l2.1-2.1"/></svg>',
  ops: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"><path d="M6 9l6 6 6-6"/></svg>',
};
swap('SECTOR 5</a>\n  </nav>', `SECTOR 5</a>\n    <button class="dockmore" id="dockMore" type="button" aria-label="More pages">${ico.more}MORE</button>\n  </nav>`, 'nav end');

// 4. MORE sheet (Files, Skills, Desktop, Sector 5) right after the header; Map is on the dock
swap('</header>\n<div id="strip">', `</header>
<div id="moreShade"></div>
<div class="panel" id="moreSheet"><div class="head"><span class="label">Sectors // more</span></div>
  <div class="keys">
    <a href="#files" data-p="files">${ico.files}FILES</a><a href="#skills" data-p="skills">${ico.skills}SKILLS &amp; TOOLS</a>
    <a href="#desktop" data-p="desktop">${ico.desktop}DESKTOP<span class="dotb" id="moreDesk" hidden></span></a><a href="#settings" data-p="settings">${ico.s5}SECTOR 5</a>
  </div></div>
<div id="strip">`, 'header end');

// 5. ops key (job timer, queue, squad) at the end of the strip
swap('<img class="zmark xlogo" src="/ui/brand/xana-logo.png" alt=""></span>\n</div>',
  `<img class="zmark xlogo" src="/ui/brand/xana-logo.png" alt=""></span>\n  <button id="opsBtn" type="button" title="Job timer, queue and helpers" aria-label="Job details">${ico.ops}</button>\n</div>`, 'strip end');

// 6. desktop: full-screen key + exit
swap('<button class="btn sm pri" id="dStart">▶ START</button>',
  '<button class="btn sm" id="deskFull" type="button" title="Full screen">⛶ FULL SCREEN</button>\n      <button class="btn sm pri" id="dStart">▶ START</button>', 'desktop start');
swap('<div class="panel dview" id="dView">', '<button id="deskExit" type="button" aria-label="Leave full screen">✕</button>\n    <div class="panel dview" id="dView">', 'desktop view');

// 6b. start-up, redesigned for the phone (styles: "START-UP" at the end of v6-phone.css). Full screen instead of the PC's
//     boot window; same ids, so the page's start-up script runs it unchanged apart from the few lines swapped below.
{
  const a = h.indexOf('  <div class="bootwin" id="bootWin">'), b = h.indexOf('  <div class="standby" id="standby">');
  must(a > 0 && b > a, 'boot window');
  h = h.slice(0, a) + `  <div class="pboot" id="bootWin">
    <i class="pb-c tl"></i><i class="pb-c tr"></i><i class="pb-c bl"></i><i class="pb-c br"></i>
    <div class="pb-sweep"></div>
    <div class="pb-top"><span class="glyph"></span><span id="bootTitle">PEPA CORE // COLD START</span><span class="r" id="bootClock"></span></div>
    <div class="pb-hero">
      <div class="core" id="bootCore">
        <svg class="ring1" viewBox="0 0 204 204" aria-hidden="true"><circle cx="102" cy="102" r="99" fill="none" stroke="#6fd6ee" stroke-width="2" stroke-dasharray="3 9" opacity=".8"/></svg>
        <svg class="ring2" viewBox="0 0 204 204" aria-hidden="true"><circle cx="102" cy="102" r="81" fill="none" stroke="#ffb21e" stroke-width="1.5" stroke-dasharray="44 14 6 14" opacity=".65"/></svg>
        <svg class="arc" viewBox="0 0 204 204" aria-hidden="true"><circle cx="102" cy="102" r="88" fill="none" stroke="#1f4650" stroke-width="3"/><circle class="prog" cx="102" cy="102" r="88" fill="none" stroke="#6fd6ee" stroke-width="3" stroke-linecap="round"/></svg>
        <span class="glow"></span><span class="shock"></span>
        <img src="/ui/brand/emblem-512.png?v=teal" alt="">
      </div>
      <div class="pb-name">AGENT PEPA</div>
      <div class="pb-sub">FACTORY // CONTROL ROOM</div>
    </div>
    <div class="pb-status">
      <div class="pb-step"><span id="bootStep">POWER ON</span><span class="pct"><b id="bootPct">0</b>%</span></div>
      <div class="ready-stamp" id="readyStamp">READY</div>
      <div class="pb-line"><i></i></div>
    </div>
    <div class="bootbar" id="bootBar"></div>
    <div class="bootlog" id="bootLog"></div>
    <span id="sndHint" class="sndhint" hidden>🔇 TAP FOR SOUND</span><span id="bootFoot" hidden></span>
  </div>
  <div class="skiphint" id="skipHint">TAP TO SKIP</div>
` + h.slice(b);
}
// the ring and the thin bar follow the same percentage as the PC's bar
swap("$('bootPct').textContent = Math.round(pct);", "$('bootPct').textContent = Math.round(pct); $('sysfx').style.setProperty('--p', Math.round(pct));", 'boot percent');
// its own stage classes (the CRT ones stay with sleep / wake), and a quicker pace: he opens this many times a day
// show the first frame, rings turning, at once: looking for a custom start-up sound asks the bot, which took ~1.5 s of black screen on the phone
swap("const custom = await SND.customStart();", "sfxClass('pb', 'pb-open'); const custom = await SND.customStart();", 'boot first frame');
swap("sfxClass('crt-on'); await sfxWait(short ? 250 : 480);", "sfxClass('pb', 'pb-open'); await sfxWait(short ? 60 : 160);", 'boot stage 1');
swap("sfxClass('crt-on', 'win-open'); await sfxWait(250);", "sfxClass('pb', 'pb-open'); await sfxWait(short ? 80 : 180);", 'boot stage 2');
swap("steps.push(['power', 'ok']);", '', 'boot power line');
swap("['WEB', st.telegram ? 'TELEGRAM' : null, 'WHATSAPP']", "['WEB', st.telegram ? 'TG' : null, 'WA']", 'boot channels');
swap('const per = short ? 45 : 150;', 'const per = short ? 28 : 95;', 'boot pace');
swap('await sfxWait(per + (short ? 0 : Math.random() * 90));', 'await sfxWait(per + (short ? 0 : Math.random() * 40));', 'boot pace 2');
swap('await sfxWait(short ? 120 : 380);', 'await sfxWait(short ? 80 : 260);', 'boot settle');
swap("sfxClass('crt-on', 'win-open', 'ready'); await sfxWait(short ? 300 : 650);",
  "$('readyStamp').textContent = live ? 'READY' : 'OFFLINE'; $('readyStamp').classList.toggle('bad', !live);\n  sfxClass('pb', 'pb-open', 'ready'); await sfxWait(short ? 220 : 560);", 'boot ready');
swap("sfxClass('crt-on', 'win-close', 'ready'); await sfxWait(280);", "sfxClass('pb', 'pb-open', 'pb-close', 'ready'); await sfxWait(short ? 220 : 280);", 'boot close');

// 7. script: dock MORE, ops sheet, keyboard, desktop full screen
const js = `
/* ---------- PHONE SHELL (v6) ---------- */
const PHONE = matchMedia('(max-width: 899px), (max-height: 520px)');
const MORE_PAGES = ['files', 'skills', 'desktop', 'settings'];
function moreOpen(on) { $('moreSheet').classList.toggle('open', on); $('moreShade').classList.toggle('open', on); }
$('dockMore').onclick = () => moreOpen(!$('moreSheet').classList.contains('open'));
$('moreShade').onclick = () => moreOpen(false);
document.querySelectorAll('#moreSheet a').forEach(a => a.addEventListener('click', () => moreOpen(false)));
// the desktop's "running" dot shows on MORE (and inside it) now that Desktop lives there
new MutationObserver(() => { const on = !$('navDesk').hidden; $('moreDesk').hidden = !on; $('dockMore').classList.toggle('dot', on); }).observe($('navDesk'), { attributes: true });
function shellSync() {
  $('dockMore').classList.toggle('on', MORE_PAGES.includes(page));
  document.querySelectorAll('#moreSheet a').forEach(a => a.classList.toggle('on', a.dataset.p === page));
  if (page !== 'console') document.body.classList.remove('ops');
  if (page !== 'desktop') deskFull(false);
}
addEventListener('hashchange', shellSync); shellSync();
$('opsBtn').onclick = () => { if (page !== 'console') location.hash = '#console'; document.body.classList.toggle('ops'); };
document.querySelector('#console > .col:first-child > .panel').addEventListener('click', (e) => { if (PHONE.matches && !e.target.closest('a,button')) document.body.classList.toggle('ops'); });
// keyboard up: hide the dock so the message bar sits right above the keyboard. Judged by the page's real height,
// not by focus: Android's Back closes the keyboard without leaving the text box, and the dock must come back then.
let fullH = 0;
function kbSync() {
  const h = window.visualViewport ? visualViewport.height : innerHeight;
  if (h > fullH) fullH = h;
  document.body.classList.toggle('kb', PHONE.matches && fullH - h > 140);
}
(window.visualViewport || window).addEventListener('resize', kbSync); addEventListener('resize', kbSync);
addEventListener('orientationchange', () => { fullH = 0; setTimeout(kbSync, 300); });
kbSync();
// model and context live in Pepa's card (tap them); the message bar is only for typing
if (PHONE.matches) {
  const host = document.querySelector('#console > .col:first-child'), card = host.querySelector('.panel');
  host.classList.add('cardhost');
  $('input').placeholder = 'Message Pepa…';
  $('agentModel').after($('brainChip'));
  const meter = card.querySelector('.meter');
  meter.classList.add('ctxtap'); meter.setAttribute('role', 'button'); meter.title = 'Context window: tap for details and compact';
  meter.addEventListener('click', (e) => { e.stopPropagation(); $('ctxChip').click(); });
  ['brainMenu', 'ctxMenu'].forEach(id => { const m = $(id); m.classList.add('pmenu'); host.appendChild(m); });
  new MutationObserver(() => meter.classList.toggle('open', !$('ctxMenu').hidden)).observe($('ctxMenu'), { attributes: true, attributeFilter: ['hidden'] });
}
// the job line: a flash of light when a job is DONE
new MutationObserver(() => {
  const d = document.querySelector('#launch .step[data-s=done]'), l = $('launch');
  const on = d.classList.contains('done');
  if (on && !l.dataset.flashed) { l.dataset.flashed = '1'; l.classList.remove('flash'); void l.offsetWidth; l.classList.add('flash'); }
  if (!on) delete l.dataset.flashed;
}).observe($('launch'), { subtree: true, attributes: true, attributeFilter: ['class'] });
// desktop full screen (stays upright: portrait only)
function deskFull(on) {
  document.body.classList.toggle('deskfull', on); setTimeout(deskTell, 50);
  try {
    if (on && document.documentElement.requestFullscreen) document.documentElement.requestFullscreen().then(() => screen.orientation && screen.orientation.lock && screen.orientation.lock('portrait-primary').catch(() => {})).catch(() => {});
    if (!on && document.fullscreenElement) { screen.orientation && screen.orientation.unlock && screen.orientation.unlock(); document.exitFullscreen().catch(() => {}); }
  } catch (e) { }
}
$('deskFull').onclick = () => deskFull(true);
$('deskExit').onclick = () => deskFull(false);
document.addEventListener('fullscreenchange', () => { if (!document.fullscreenElement) document.body.classList.remove('deskfull'); deskTell(); });
// the desktop viewer has its own full-screen key in its bar: it asks this page, and this page tells it the state back
function deskTell() { const f = $('dView').querySelector('iframe'); if (f && f.contentWindow) f.contentWindow.postMessage({ pepaDesk: 'fullState', on: document.body.classList.contains('deskfull') }, 'http://localhost:6085'); }
addEventListener('message', (e) => {
  if (e.origin !== 'http://localhost:6085' || !e.data) return;
  if (e.data.pepaDesk === 'full') deskFull(!document.body.classList.contains('deskfull'));
  if (e.data.pepaDesk === 'size') deskTell();
});
`;
const end = h.lastIndexOf('</script>');
must(end > 0, 'script end');
h = h.slice(0, end) + js + h.slice(end);
writeFileSync(new URL('v6.html', dir), h);
console.log('v6.html written', h.length, 'bytes');
