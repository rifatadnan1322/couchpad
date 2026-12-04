/* CouchPad phone controller.
 * Draws a touch gamepad from a layout, turns touches into an Xbox 360 state and
 * streams it to the PC over a WebSocket. No libraries, works offline on your LAN. */
(() => {
'use strict';

// ------------------------------------------------------------------ constants
const BIT = {
  UP: 0x1, DOWN: 0x2, LEFT: 0x4, RIGHT: 0x8, START: 0x10, BACK: 0x20, LS: 0x40, RS: 0x80,
  LB: 0x100, RB: 0x200, GUIDE: 0x400, A: 0x1000, B: 0x2000, X: 0x4000, Y: 0x8000,
  LT: 0x10000, RT: 0x20000,           // triggers: sent as analog values, not bits
};
const INPUTS = [
  ['A', 'A'], ['B', 'B'], ['X', 'X'], ['Y', 'Y'],
  ['LB', 'LB (left bumper)'], ['RB', 'RB (right bumper)'],
  ['LT', 'LT (left trigger)'], ['RT', 'RT (right trigger)'],
  ['START', 'Start / Menu'], ['BACK', 'Back / View'],
  ['LS', 'Left stick click'], ['RS', 'Right stick click'],
  ['UP', 'D-pad up'], ['DOWN', 'D-pad down'], ['LEFT', 'D-pad left'], ['RIGHT', 'D-pad right'],
  ['GUIDE', 'Guide (Xbox button)'],
];
const KEY_TEXT = { START: '☰', BACK: '⧉', LS: 'L3', RS: 'R3', UP: '▲', DOWN: '▼', LEFT: '◀', RIGHT: '▶', GUIDE: '⊛' };
const CHIP_TEXT = { START: '☰ Start', BACK: '⧉ Back', LS: 'L3', RS: 'R3', UP: '▲ Up', DOWN: '▼ Down',
                    LEFT: '◀ Left', RIGHT: '▶ Right', GUIDE: '⊛ Guide' };
const SWATCHES = ['#3fbf5f', '#e0473e', '#3b82f6', '#f2b632', '#a06cf0', '#f07ab8', '#3fc7c7', '#8a93a6'];
const DEFAULT_COLOR = { A: '#3fbf5f', B: '#e0473e', X: '#3b82f6', Y: '#f2b632' };
const SEND_INTERVAL = 12;   // ms between stick updates (buttons are sent instantly)

// Layout positions: x/y = centre in % of screen width/height. size = % of screen height.
const PLAYER_COLORS = ['#2f80ed', '#e5484d', '#30a46c', '#f5a524'];

const PRESETS = {
  party: { name: 'Party (AirConsole-style)', theme: 'party', controls: [
    { type: 'stick', side: 'L', x: 24, y: 58, size: 54, floating: true },
    { type: 'button', input: 'A', label: 'Grab', x: 84, y: 70, size: 38 },
    { type: 'button', input: 'X', label: 'Chop', x: 63, y: 62, size: 30 },
    { type: 'button', input: 'B', label: 'Dash', x: 84, y: 28, size: 24 },
    { type: 'button', input: 'LB', label: '', x: 24, y: 14, size: 14, shape: 'pill' },
    { type: 'button', input: 'START', label: '', x: 8, y: 12, size: 10, shape: 'pill' },
  ]},
  partyZones: { name: 'Party zones (giant buttons)', theme: 'party', controls: [
    { type: 'stick', side: 'L', x: 25, y: 58, size: 50, floating: true },
    { type: 'button', input: 'B', label: '', shape: 'zone', x: 75.5, y: 30, w: 47, h: 38 },
    { type: 'button', input: 'A', label: '', shape: 'zone', x: 75.5, y: 75, w: 47, h: 46 },
    { type: 'button', input: 'START', label: '', x: 8, y: 12, size: 10, shape: 'pill' },
  ]},
  overcooked: { name: 'Overcooked 2', controls: [
    { type: 'stick', side: 'L', x: 20, y: 62, size: 40, floating: true },
    { type: 'button', input: 'A', label: 'Grab', x: 86, y: 74, size: 32 },
    { type: 'button', input: 'X', label: 'Chop', x: 70, y: 64, size: 27 },
    { type: 'button', input: 'B', label: 'Dash', x: 88, y: 36, size: 22 },
    { type: 'button', input: 'Y', label: '', x: 72, y: 31, size: 16 },
    { type: 'button', input: 'LB', label: '', x: 12, y: 15, size: 14, shape: 'pill', color: '#8a93a6' },
    { type: 'button', input: 'BACK', label: '', x: 38, y: 15, size: 11, shape: 'pill' },
    { type: 'button', input: 'START', label: '', x: 62, y: 15, size: 11, shape: 'pill' },
  ]},
  xbox: { name: 'Full controller', controls: [
    { type: 'button', input: 'LT', label: '', x: 7, y: 13, size: 15, shape: 'pill', color: '#8a93a6' },
    { type: 'button', input: 'LB', label: '', x: 20, y: 13, size: 13, shape: 'pill', color: '#8a93a6' },
    { type: 'button', input: 'RB', label: '', x: 80, y: 13, size: 13, shape: 'pill', color: '#8a93a6' },
    { type: 'button', input: 'RT', label: '', x: 93, y: 13, size: 15, shape: 'pill', color: '#8a93a6' },
    { type: 'stick', side: 'L', x: 16, y: 52, size: 32, floating: false },
    { type: 'dpad', x: 33, y: 78, size: 30 },
    { type: 'stick', side: 'R', x: 67, y: 78, size: 30, floating: false },
    { type: 'button', input: 'A', label: '', x: 85, y: 70, size: 16 },
    { type: 'button', input: 'B', label: '', x: 93, y: 50, size: 16 },
    { type: 'button', input: 'X', label: '', x: 77, y: 50, size: 16 },
    { type: 'button', input: 'Y', label: '', x: 85, y: 30, size: 16 },
    { type: 'button', input: 'BACK', label: '', x: 42, y: 32, size: 10, shape: 'pill' },
    { type: 'button', input: 'START', label: '', x: 58, y: 32, size: 10, shape: 'pill' },
  ]},
  simple: { name: 'Simple (stick + 2 buttons)', controls: [
    { type: 'stick', side: 'L', x: 22, y: 60, size: 44, floating: true },
    { type: 'button', input: 'A', label: '', x: 84, y: 66, size: 36 },
    { type: 'button', input: 'B', label: '', x: 64, y: 70, size: 26 },
    { type: 'button', input: 'START', label: '', x: 60, y: 15, size: 11, shape: 'pill' },
  ]},
};

// ------------------------------------------------------------------ storage
const store = {
  get(k, d) { try { const v = localStorage.getItem('couchpad.' + k); return v == null ? d : JSON.parse(v); } catch { return d; } },
  set(k, v) { try { localStorage.setItem('couchpad.' + k, JSON.stringify(v)); } catch { /* private mode */ } },
};
const settings = Object.assign(
  { dz: 0.12, ft: 0.85, op: 0.9, hap: true, rum: true, follow: true, name: '' },
  store.get('settings', {}));
const saveSettings = () => store.set('settings', settings);

let clientId = store.get('id', null);
if (!clientId) {
  const a = new Uint8Array(12); crypto.getRandomValues(a);
  clientId = Array.from(a, b => b.toString(16).padStart(2, '0')).join('');
  store.set('id', clientId);
}

// ------------------------------------------------------------------ helpers
const $ = id => document.getElementById(id);
const clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, v));
const r3 = v => Math.round(v * 1000) / 1000;
const clone = o => JSON.parse(JSON.stringify(o));
const newId = () => 'c' + Math.random().toString(36).slice(2, 9);
let toastTimer;
function toast(msg) {
  const t = $('toast'); t.textContent = msg; t.classList.add('show');
  clearTimeout(toastTimer); toastTimer = setTimeout(() => t.classList.remove('show'), 2200);
}
function banner(msg) { const b = $('banner'); if (msg) { b.textContent = msg; b.hidden = false; } else b.hidden = true; }
function flash(text) {
  const f = $('flash'); f.hidden = true; void f.offsetWidth;
  f.textContent = text; f.hidden = false;
  clearTimeout(flash.t); flash.t = setTimeout(() => { f.hidden = true; }, 1700);
}
// When running inside the CouchPad Android app, it provides window.CouchPadNative
// (real vibration strength, immersive fullscreen, screen kept on).
const NATIVE = window.CouchPadNative || null;
function buzz(ms) {
  if (NATIVE) { try { NATIVE.vibrate(JSON.stringify(ms)); } catch { /* ignore */ } return; }
  if (navigator.vibrate) try { navigator.vibrate(ms); } catch { /* ignore */ }
}

// ------------------------------------------------------------------ layouts
const layouts = {};                         // 'p:key' | 'c:name' -> layout
for (const [k, v] of Object.entries(PRESETS)) layouts['p:' + k] = v;
let currentId = store.get('layoutId', 'p:party');
let layout = null;                          // working copy being played/edited

function normalize(l) {
  l = clone(l);
  l.controls = (l.controls || []).filter(c => c && ['button', 'stick', 'dpad'].includes(c.type));
  for (const c of l.controls) {
    c.id = c.id || newId();
    c.x = clamp(+c.x || 50, 0, 100); c.y = clamp(+c.y || 50, 0, 100);
    c.size = clamp(+c.size || 20, 5, 80);
    if (c.type === 'button') {
      if (!(c.input in BIT)) c.input = 'A';
      c.shape = c.shape || 'circle';
      c.color = c.color || DEFAULT_COLOR[c.input] || '#8a93a6';
      c.label = c.label || '';
      if (c.shape === 'zone') { c.w = clamp(+c.w || 30, 5, 100); c.h = clamp(+c.h || 40, 5, 100); }
    }
    if (c.type === 'stick') { c.side = ['L', 'R', 'D'].includes(c.side) ? c.side : 'L'; c.floating = !!c.floating; }
  }
  l.theme = l.theme === 'party' ? 'party' : 'default';
  return l;
}

function useLayout(id) {
  if (!layouts[id]) id = 'p:party';
  currentId = id; store.set('layoutId', id);
  layout = normalize(layouts[id]);
  store.set('lastLayout', { id, layout: layouts[id] });
  if (!$('pad').hidden) render();
}

async function fetchLayouts() {
  try {
    const r = await fetch('/api/layouts');
    const data = await r.json();
    for (const k of Object.keys(layouts)) if (k.startsWith('c:')) delete layouts[k];
    for (const [name, l] of Object.entries(data)) layouts['c:' + name] = l;
  } catch {
    const last = store.get('lastLayout', null);     // offline: keep the one we had
    if (last && last.id.startsWith('c:')) layouts[last.id] = last.layout;
  }
}

function fillLayoutSelect(sel) {
  sel.textContent = '';
  const groups = [['Built-in', 'p:'], ['Saved on this PC', 'c:']];
  for (const [title, prefix] of groups) {
    const ids = Object.keys(layouts).filter(k => k.startsWith(prefix));
    if (!ids.length) continue;
    const g = document.createElement('optgroup'); g.label = title;
    for (const id of ids) {
      const o = document.createElement('option'); o.value = id; o.textContent = layouts[id].name || id.slice(2);
      g.appendChild(o);
    }
    sel.appendChild(g);
  }
  sel.value = layouts[currentId] ? currentId : 'p:party';
}

// ------------------------------------------------------------------ rendering
const padEl = $('pad');
const refs = new Map();          // control id -> { el, knob, arms }
let W = 0, H = 0, unit = 0;

function geom(c) {
  const s = c.size / 100 * unit;
  let w = s, h = s;
  if (c.type === 'button' && c.shape === 'pill') { w = s * 1.7; h = s * 0.72; }
  if (c.type === 'button' && c.shape === 'zone') { w = c.w / 100 * W; h = c.h / 100 * H; }
  return { cx: c.x / 100 * W, cy: c.y / 100 * H, w, h };
}

function buildEl(c) {
  const el = document.createElement('div');
  el.className = 'ctl ' + c.type;
  el.dataset.id = c.id;
  const ref = { el };
  if (c.type === 'button') {
    el.classList.add(c.shape);
    el.style.setProperty('--c', c.color);
    const inner = document.createElement('div');
    const k = document.createElement('span'); k.className = 'k'; k.textContent = KEY_TEXT[c.input] || c.input;
    inner.appendChild(k);
    if (c.label) { const l = document.createElement('span'); l.className = 'l'; l.textContent = c.label; inner.appendChild(l); }
    el.appendChild(inner);
  } else if (c.type === 'stick') {
    if (c.floating) el.classList.add('floating');
    ref.knob = document.createElement('div'); ref.knob.className = 'knob'; el.appendChild(ref.knob);
  } else if (c.type === 'dpad') {
    ref.arms = {};
    for (const [cls, txt] of [['u', '▲'], ['d', '▼'], ['lf', '◀'], ['rt', '▶']]) {
      const a = document.createElement('div'); a.className = 'arm ' + cls; a.textContent = txt;
      el.appendChild(a); ref.arms[cls] = a;
    }
  }
  const h = document.createElement('div'); h.className = 'handle'; el.appendChild(h);
  refs.set(c.id, ref);
  return el;
}

function place(c) {
  const ref = refs.get(c.id); if (!ref) return;
  const g = geom(c), s = ref.el.style;
  s.left = (g.cx - g.w / 2) + 'px'; s.top = (g.cy - g.h / 2) + 'px';
  s.width = g.w + 'px'; s.height = g.h + 'px';
  s.setProperty('--fs', (Math.min(g.w, g.h) * 0.4) + 'px');
}

function render() {
  padEl.textContent = ''; refs.clear();
  W = padEl.clientWidth; H = padEl.clientHeight; unit = Math.min(W, H);
  document.body.classList.toggle('theme-party', layout.theme === 'party');
  for (const c of layout.controls) { padEl.appendChild(buildEl(c)); place(c); }
  if (editing && selected) refs.get(selected.id)?.el.classList.add('sel');
  paintButtons(lastMask);
}

function paintButtons(mask) {
  for (const c of layout.controls) {
    const ref = refs.get(c.id); if (!ref) continue;
    if (c.type === 'button') ref.el.classList.toggle('on', !!(mask & BIT[c.input]));
    else if (c.type === 'dpad') {
      ref.arms.u.classList.toggle('on', !!(mask & BIT.UP));
      ref.arms.d.classList.toggle('on', !!(mask & BIT.DOWN));
      ref.arms.lf.classList.toggle('on', !!(mask & BIT.LEFT));
      ref.arms.rt.classList.toggle('on', !!(mask & BIT.RIGHT));
    }
  }
}

// ------------------------------------------------------------------ touch input
const ptrs = new Map();      // pointerId -> { kind:'btn', mask } | { kind:'stick', c }
const sticks = new Map();    // control id -> { ox, oy, vx, vy }
let lastMask = 0;

const DPAD_SECTORS = [BIT.RIGHT, BIT.RIGHT | BIT.DOWN, BIT.DOWN, BIT.DOWN | BIT.LEFT,
                      BIT.LEFT, BIT.LEFT | BIT.UP, BIT.UP, BIT.UP | BIT.RIGHT];

function hitPressable(x, y) {
  let best = null, bestD = 1.15;    // 15% slop around each button
  for (const c of layout.controls) {
    if (c.type !== 'button' && c.type !== 'dpad') continue;
    const g = geom(c);
    const dx = (x - g.cx) / (g.w / 2), dy = (y - g.cy) / (g.h / 2);
    const d = (c.type === 'button' && c.shape === 'circle') ? Math.hypot(dx, dy) : Math.max(Math.abs(dx), Math.abs(dy));
    if (d <= bestD) { best = c; bestD = d; }
  }
  return best;
}
function maskFor(c, x, y) {
  if (c.type === 'button') return BIT[c.input] || 0;
  const g = geom(c), dx = x - g.cx, dy = y - g.cy;
  if (Math.hypot(dx, dy) < g.w * 0.09) return 0;
  const sector = ((Math.round(Math.atan2(dy, dx) / (Math.PI / 4)) % 8) + 8) % 8;
  return DPAD_SECTORS[sector];
}
function hitStick(x, y) {
  for (const c of layout.controls) {          // fixed sticks: touch on/near the stick
    if (c.type !== 'stick' || c.floating || sticks.has(c.id)) continue;
    const g = geom(c);
    if (Math.hypot(x - g.cx, y - g.cy) <= g.w / 2 * 1.35) return c;
  }
  for (const c of layout.controls) {          // floating sticks: anywhere on their half
    if (c.type !== 'stick' || !c.floating || sticks.has(c.id)) continue;
    if (c.side === 'L' ? x < W / 2 : x >= W / 2) return c;
  }
  return null;
}

function stickMove(c, st, x, y) {
  const g = geom(c), r = g.w / 2;
  let dx = x - st.ox, dy = y - st.oy, dist = Math.hypot(dx, dy);
  if (c.floating && settings.follow && dist > r) {   // drag the base along with the thumb
    const k = (dist - r) / dist;
    st.ox += dx * k; st.oy += dy * k;
    dx = x - st.ox; dy = y - st.oy; dist = r;
  }
  const norm = Math.min(dist / r, 1);
  const ux = dist ? dx / dist : 0, uy = dist ? dy / dist : 0;
  const ft = Math.max(settings.ft, settings.dz + 0.05);
  const m = clamp((norm - settings.dz) / (ft - settings.dz), 0, 1);
  st.vx = ux * m; st.vy = uy * m;
  const ref = refs.get(c.id);
  if (ref) {
    ref.knob.style.transform = `translate(${ux * norm * r}px, ${uy * norm * r}px)`;
    if (c.floating) ref.el.style.transform = `translate(${st.ox - g.cx}px, ${st.oy - g.cy}px)`;
  }
}
function stickRelease(c) {
  sticks.delete(c.id);
  const ref = refs.get(c.id);
  if (ref) { ref.knob.style.transform = ''; ref.el.style.transform = ''; ref.el.classList.remove('active'); }
}

function onDown(e) {
  if (editing) return editDown(e);
  e.preventDefault();
  const x = e.clientX, y = e.clientY;
  const b = hitPressable(x, y);
  if (b) {
    ptrs.set(e.pointerId, { kind: 'btn', mask: maskFor(b, x, y) });
  } else {
    const c = hitStick(x, y);
    if (!c) return;
    const g = geom(c), r = g.w / 2;
    const st = c.floating
      ? { ox: clamp(x, r, W - r), oy: clamp(y, r, H - r), vx: 0, vy: 0 }
      : { ox: g.cx, oy: g.cy, vx: 0, vy: 0 };
    sticks.set(c.id, st);
    refs.get(c.id)?.el.classList.add('active');
    ptrs.set(e.pointerId, { kind: 'stick', c });
    stickMove(c, st, x, y);
  }
  try { padEl.setPointerCapture(e.pointerId); } catch { /* ignore */ }
  update(true);
}
function onMove(e) {
  if (editing) return editMove(e);
  const p = ptrs.get(e.pointerId); if (!p) return;
  const x = e.clientX, y = e.clientY;
  if (p.kind === 'btn') {               // slide between buttons without lifting
    const b = hitPressable(x, y);
    const m = b ? maskFor(b, x, y) : 0;
    if (m !== p.mask) { p.mask = m; update(true); }
  } else {
    const st = sticks.get(p.c.id); if (!st) return;
    stickMove(p.c, st, x, y);
    update(false);
  }
}
function onUp(e) {
  if (editing) return editUp(e);
  const p = ptrs.get(e.pointerId); if (!p) return;
  ptrs.delete(e.pointerId);
  if (p.kind === 'stick') stickRelease(p.c);
  update(true);
}
function releaseAll() {
  ptrs.clear();
  for (const id of [...sticks.keys()]) {
    const c = layout?.controls.find(k => k.id === id);
    if (c) stickRelease(c); else sticks.delete(id);
  }
  update(true);
}

padEl.addEventListener('pointerdown', onDown);
padEl.addEventListener('pointermove', onMove);
padEl.addEventListener('pointerup', onUp);
padEl.addEventListener('pointercancel', onUp);
padEl.addEventListener('contextmenu', e => e.preventDefault());
document.addEventListener('visibilitychange', () => { if (document.hidden) releaseAll(); });
window.addEventListener('blur', () => releaseAll());

// ------------------------------------------------------------------ state -> PC
function computeState() {
  let mask = 0;
  for (const p of ptrs.values()) if (p.kind === 'btn') mask |= p.mask;
  let lx = 0, ly = 0, rx = 0, ry = 0;
  if (layout) for (const c of layout.controls) {
    if (c.type !== 'stick') continue;
    const st = sticks.get(c.id); if (!st) continue;
    if (c.side === 'D') {                      // stick that presses the D-pad (8 directions)
      if (Math.hypot(st.vx, st.vy) > 0.45) {
        const a = Math.atan2(st.vy, st.vx);
        mask |= DPAD_SECTORS[((Math.round(a / (Math.PI / 4)) % 8) + 8) % 8];
      }
    } else if (c.side === 'R') { rx += st.vx; ry -= st.vy; } else { lx += st.vx; ly -= st.vy; }  // screen y is down; Xbox y is up
  }
  return { mask, lx: clamp(lx, -1, 1), ly: clamp(ly, -1, 1), rx: clamp(rx, -1, 1), ry: clamp(ry, -1, 1) };
}

let lastSentJson = '', lastSendAt = 0, sendTimer = null;
function update(urgent) {
  const s = computeState();
  if (s.mask !== lastMask) {
    if (settings.hap && (s.mask & ~lastMask)) buzz(12);
    lastMask = s.mask;
    paintButtons(s.mask);
  }
  const now = performance.now();
  if (urgent || now - lastSendAt >= SEND_INTERVAL) flush();
  else if (!sendTimer) sendTimer = setTimeout(flush, SEND_INTERVAL - (now - lastSendAt));
}
function flush() {
  clearTimeout(sendTimer); sendTimer = null;
  if (!ws || ws.readyState !== 1 || !joined) return;
  const s = computeState();
  const json = JSON.stringify({
    t: 's', b: s.mask & 0xffff, lt: s.mask & BIT.LT ? 1 : 0, rt: s.mask & BIT.RT ? 1 : 0,
    lx: r3(s.lx), ly: r3(s.ly), rx: r3(s.rx), ry: r3(s.ry),
  });
  if (json === lastSentJson) return;
  ws.send(json); lastSentJson = json; lastSendAt = performance.now();
}

// ------------------------------------------------------------------ connection
let ws = null, joined = false, playing = false, allowReconnect = true;
let backoff = 400, reconnectTimer = null, rtt = null;

function setDot(state) { $('dot').className = state; }
function setPlayer(n) {
  $('plabel').textContent = n ? 'P' + n : '…';
  if (n) document.body.style.setProperty('--pc', PLAYER_COLORS[(n - 1) % PLAYER_COLORS.length]);
}

function connect() {
  clearTimeout(reconnectTimer);
  if (ws) { try { ws.close(); } catch { /* ignore */ } }
  setDot('wait');
  const sock = new WebSocket((location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/ws');
  ws = sock;
  sock.onopen = () => { sock.send(JSON.stringify({ t: 'hello', id: clientId, name: settings.name })); };
  sock.onmessage = ev => { if (ws === sock) { try { onMessage(JSON.parse(ev.data)); } catch { /* bad msg */ } } };
  sock.onclose = () => {
    if (ws !== sock) return;
    ws = null; joined = false; setDot('');
    if (allowReconnect && playing) {
      banner('Connection lost - reconnecting…');
      reconnectTimer = setTimeout(connect, backoff);
      backoff = Math.min(backoff * 1.6, 4000);
    }
  };
}

function onMessage(m) {
  switch (m.t) {
    case 'welcome':
      joined = true; backoff = 400; lastSentJson = '';
      setDot('ok'); banner(''); setPlayer(m.player); flash('P' + m.player);
      if (m.mock) toast('Test mode: the PC is not creating real controllers');
      flush();
      break;
    case 'player': setPlayer(m.n); break;
    case 'p': if (typeof m.ts === 'number') { rtt = Math.round(performance.now() - m.ts); $('ms').textContent = rtt + ' ms'; } break;
    case 'rumble': rumble(m.l, m.s); break;
    case 'buzz': buzz([200, 100, 200]); flash('P' + m.n); break;
    case 'error': banner(m.msg); backoff = 4000; break;
    case 'replaced': allowReconnect = false; banner('This controller was opened in another tab.'); break;
    case 'kicked': allowReconnect = false; toast('The PC unplugged this controller'); leave(false); break;
  }
}

setInterval(() => {
  if (ws && ws.readyState === 1 && joined) ws.send(JSON.stringify({ t: 'p', ts: performance.now(), rtt }));
}, 1000);

// Game rumble -> phone vibration (phones can't vary strength, so we pulse)
let rumbleTimer = null, rumbleStop = null;
function rumble(l, s) {
  clearInterval(rumbleTimer); clearTimeout(rumbleStop); rumbleTimer = null;
  const v = Math.max(l, s) / 255;
  if (NATIVE && NATIVE.rumble) { try { NATIVE.rumble(settings.rum ? Math.round(v * 255) : 0); } catch { /* ignore */ } return; }
  if (!navigator.vibrate) return;
  if (!settings.rum || v < 0.03) { buzz(0); return; }
  const on = Math.round(25 + 45 * v), off = Math.round(70 * (1 - v));
  const pattern = off < 10 ? [1100] : Array.from({ length: Math.ceil(1100 / (on + off)) * 2 }, (_, i) => i % 2 ? off : on);
  buzz(pattern);
  rumbleTimer = setInterval(() => buzz(pattern), 1000);
  rumbleStop = setTimeout(() => { clearInterval(rumbleTimer); buzz(0); }, 8000);  // safety
}

// ------------------------------------------------------------------ screens
async function goFullscreen() {
  if (NATIVE) return;                       // the Android app is already fullscreen + landscape
  try {
    if (!document.fullscreenElement && document.documentElement.requestFullscreen)
      await document.documentElement.requestFullscreen({ navigationUI: 'hide' });
  } catch { /* not allowed */ }
  try { await screen.orientation.lock('landscape'); } catch { /* not supported */ }
  try { if ('wakeLock' in navigator) await navigator.wakeLock.request('screen'); } catch { /* needs https */ }
}

function startPlaying() {
  settings.name = $('nameInput').value.trim().slice(0, 20); saveSettings();
  useLayout($('layoutSelect').value);
  $('join').hidden = true; $('pad').hidden = false; $('hud').hidden = false;
  document.body.classList.add('playing');
  playing = true; allowReconnect = true;
  goFullscreen();
  requestAnimationFrame(render);
  connect();
}

function leave(sendBye) {
  playing = false; allowReconnect = false;
  releaseAll();
  if (ws) { try { if (sendBye) ws.send(JSON.stringify({ t: 'bye' })); ws.close(); } catch { /* ignore */ } }
  ws = null; joined = false;
  closeMenu(); if (editing) exitEdit(false);
  $('pad').hidden = true; $('hud').hidden = true; banner('');
  document.body.classList.remove('playing');
  $('join').hidden = false; fillLayoutSelect($('layoutSelect'));
  if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
}

let resizeRaf = 0;
window.addEventListener('resize', () => {
  cancelAnimationFrame(resizeRaf);
  resizeRaf = requestAnimationFrame(() => { if (!$('pad').hidden) { releaseAll(); render(); } });
});

// ------------------------------------------------------------------ menu
function openMenu() {
  releaseAll();
  fillLayoutSelect($('menuLayout'));
  $('delLayoutBtn').hidden = !currentId.startsWith('c:');
  $('dzIn').value = settings.dz; $('ftIn').value = settings.ft; $('opIn').value = settings.op;
  $('hapIn').checked = settings.hap; $('rumIn').checked = settings.rum; $('followIn').checked = settings.follow;
  $('menuName').value = settings.name;
  showSliderValues();
  $('menu').hidden = false;
}
function closeMenu() { $('menu').hidden = true; }
function showSliderValues() {
  $('dzOut').textContent = Math.round(settings.dz * 100) + '%';
  $('ftOut').textContent = Math.round(settings.ft * 100) + '% tilt';
  $('opOut').textContent = Math.round(settings.op * 100) + '%';
  document.documentElement.style.setProperty('--btn-opacity', settings.op);
}

$('gear').onclick = () => ($('menu').hidden ? openMenu() : closeMenu());
document.querySelectorAll('[data-close]').forEach(b => b.onclick = closeMenu);
$('menuLayout').onchange = e => { useLayout(e.target.value); $('delLayoutBtn').hidden = !currentId.startsWith('c:'); };
$('delLayoutBtn').onclick = async () => {
  if (!currentId.startsWith('c:')) return;
  const name = currentId.slice(2);
  if (!confirm(`Delete the layout "${name}" for everyone?`)) return;
  try { await fetch('/api/layouts/' + encodeURIComponent(name), { method: 'DELETE' }); } catch { /* ignore */ }
  delete layouts[currentId];
  useLayout('p:party'); openMenu(); toast('Layout deleted');
};
for (const [id, key] of [['dzIn', 'dz'], ['ftIn', 'ft'], ['opIn', 'op']]) {
  $(id).oninput = e => { settings[key] = +e.target.value; showSliderValues(); saveSettings(); };
}
for (const [id, key] of [['hapIn', 'hap'], ['rumIn', 'rum'], ['followIn', 'follow']]) {
  $(id).onchange = e => { settings[key] = e.target.checked; saveSettings(); };
}
$('menuName').onchange = e => {
  settings.name = e.target.value.trim().slice(0, 20); saveSettings();
  if (ws && ws.readyState === 1) ws.send(JSON.stringify({ t: 'name', name: settings.name }));
};
$('fsBtn').onclick = () => { goFullscreen(); closeMenu(); };
$('editBtn').onclick = () => { closeMenu(); enterEdit(); };
$('leaveBtn').onclick = () => { if (confirm('Unplug this controller from the PC?')) leave(true); };

// ------------------------------------------------------------------ layout editor
let editing = false, selected = null, drag = null, editBackup = null;

function enterEdit() {
  releaseAll();
  editing = true; selected = null; editBackup = clone(layout);
  document.body.classList.add('editing');
  $('editBar').hidden = false; $('hud').hidden = true;
  const isPreset = currentId.startsWith('p:');
  $('layoutName').value = isPreset ? layout.name + ' (mine)' : layout.name;
  $('themeSel').value = layout.theme;
  render(); toast('Drag to move · blue dot to resize · tap to edit');
}
function exitEdit(keep) {
  editing = false; drag = null; selected = null;
  if (!keep && editBackup) layout = editBackup;
  editBackup = null;
  document.body.classList.remove('editing');
  $('editBar').hidden = true; $('inspector').hidden = true; $('hud').hidden = !playing;
  render();
}
function select(c) {
  selected = c;
  for (const r of refs.values()) r.el.classList.remove('sel');
  if (c) refs.get(c.id)?.el.classList.add('sel');
  showInspector();
}

function editDown(e) {
  e.preventDefault();
  const el = e.target.closest && e.target.closest('.ctl');
  if (!el) { select(null); return; }
  const c = layout.controls.find(k => k.id === el.dataset.id); if (!c) return;
  if (selected !== c) select(c);
  const g = geom(c);
  drag = {
    pid: e.pointerId, c, mode: e.target.classList.contains('handle') ? 'resize' : 'move',
    sx: e.clientX, sy: e.clientY, ox: c.x, oy: c.y, osize: c.size, ow: c.w, oh: c.h,
    d0: Math.max(10, Math.hypot(e.clientX - g.cx, e.clientY - g.cy)),
  };
  try { padEl.setPointerCapture(e.pointerId); } catch { /* ignore */ }
}
function editMove(e) {
  if (!drag || e.pointerId !== drag.pid) return;
  const c = drag.c;
  if (drag.mode === 'move') {
    c.x = Math.round(clamp(drag.ox + (e.clientX - drag.sx) / W * 100, 0, 100) * 2) / 2;
    c.y = Math.round(clamp(drag.oy + (e.clientY - drag.sy) / H * 100, 0, 100) * 2) / 2;
  } else if (c.shape === 'zone') {             // zones stretch width and height separately
    c.w = Math.round(clamp(drag.ow + 2 * (e.clientX - drag.sx) / W * 100, 5, 100));
    c.h = Math.round(clamp(drag.oh + 2 * (e.clientY - drag.sy) / H * 100, 5, 100));
  } else {
    const g = geom(c);
    c.size = Math.round(clamp(drag.osize * Math.hypot(e.clientX - g.cx, e.clientY - g.cy) / drag.d0, 6, 75));
  }
  place(c);
}
function editUp(e) {
  if (!drag || e.pointerId !== drag.pid) return;
  drag = null;
  showInspector();
}

function field(labelText, input) {
  const l = document.createElement('label'); l.textContent = labelText; l.appendChild(input); return l;
}
function selectEl(options, value, onchange) {
  const s = document.createElement('select');
  for (const [v, t] of options) { const o = document.createElement('option'); o.value = v; o.textContent = t; s.appendChild(o); }
  s.value = value; s.onchange = () => onchange(s.value); return s;
}
function showInspector() {
  const box = $('inspector');
  const c = selected;
  if (!c || drag) { box.hidden = !c; if (!c) return; }
  box.textContent = '';
  box.classList.toggle('left', c.x > 50);     // keep the panel away from the control
  box.style.width = 'min(300px, 46vw)';
  const changed = () => { render(); };

  const head = document.createElement('div'); head.className = 'sheet-head';
  const title = document.createElement('strong');
  title.textContent = c.type === 'button' ? 'Button' : c.type === 'stick' ? 'Thumbstick' : 'D-pad';
  const x = document.createElement('button'); x.className = 'x'; x.textContent = '✕'; x.onclick = () => select(null);
  head.append(title, x);
  const body = document.createElement('div'); body.className = 'sheet-body';

  if (c.type === 'button') {
    // one tap remaps the button to any Xbox input
    const grid = document.createElement('div'); grid.className = 'chips';
    for (const [v, title] of INPUTS) {
      const b = document.createElement('button');
      b.textContent = CHIP_TEXT[v] || v;
      b.title = title;
      if (v === c.input) b.className = 'sel';
      b.onclick = () => {
        if (c.color === (DEFAULT_COLOR[c.input] || '#8a93a6')) c.color = DEFAULT_COLOR[v] || '#8a93a6';
        c.input = v; changed(); showInspector();
      };
      grid.appendChild(b);
    }
    const gl = document.createElement('label'); gl.textContent = 'Sends (tap to remap)'; gl.appendChild(grid);
    body.appendChild(gl);
    const lab = document.createElement('input'); lab.maxLength = 12; lab.value = c.label; lab.placeholder = 'e.g. Chop';
    lab.oninput = () => { c.label = lab.value; changed(); };
    body.appendChild(field('Label (optional)', lab));
    body.appendChild(field('Shape', selectEl(
      [['circle', 'Circle'], ['pill', 'Wide pill'], ['square', 'Rounded square'], ['zone', 'Giant zone (rectangle)']], c.shape,
      v => {
        if (v === 'zone' && c.shape !== 'zone') { c.w = c.w || 30; c.h = c.h || 40; }
        c.shape = v; changed(); showInspector();
      })));
    const sw = document.createElement('div'); sw.className = 'swatches';
    for (const col of SWATCHES) {
      const b = document.createElement('button'); b.style.background = col;
      if (col === c.color) b.className = 'sel';
      b.onclick = () => { c.color = col; changed(); showInspector(); };
      sw.appendChild(b);
    }
    const colLabel = document.createElement('label'); colLabel.textContent = 'Colour'; colLabel.appendChild(sw);
    body.appendChild(colLabel);
  } else if (c.type === 'stick') {
    body.appendChild(field('Acts as', selectEl(
      [['L', 'Left stick (movement)'], ['R', 'Right stick (camera)'], ['D', 'D-pad (8 directions)']], c.side,
      v => { c.side = v; changed(); })));
    const fl = document.createElement('label'); fl.className = 'check';
    const cb = document.createElement('input'); cb.type = 'checkbox'; cb.checked = c.floating;
    cb.onchange = () => { c.floating = cb.checked; changed(); };
    fl.append(cb, ' Floating (appears where you touch on its half)');
    body.appendChild(fl);
  }
  const slider = (text, key, min, max) => {
    const inp = document.createElement('input'); inp.type = 'range'; inp.min = min; inp.max = max; inp.value = c[key];
    inp.oninput = () => { c[key] = +inp.value; place(c); };
    const l = field(text, inp); l.className = 'slider'; body.appendChild(l);
  };
  if (c.type === 'button' && c.shape === 'zone') { slider('Width', 'w', 5, 100); slider('Height', 'h', 5, 100); }
  else slider('Size', 'size', 6, 75);

  const row = document.createElement('div'); row.className = 'row';
  const dup = document.createElement('button'); dup.textContent = 'Duplicate';
  dup.onclick = () => { const n = clone(c); n.id = newId(); n.x = clamp(n.x + 6, 0, 100); n.y = clamp(n.y + 6, 0, 100); layout.controls.push(n); render(); select(n); };
  const del = document.createElement('button'); del.textContent = 'Delete'; del.className = 'ghost danger';
  del.onclick = () => { layout.controls = layout.controls.filter(k => k !== c); select(null); render(); };
  row.append(dup, del); body.appendChild(row);

  box.append(head, body);
  box.hidden = false;
}

function addControl(c) {
  c.id = newId(); c.x = 50; c.y = 50;
  layout.controls.push(normalize({ controls: [c] }).controls[0]);
  const added = layout.controls[layout.controls.length - 1];
  render(); select(added);
}
$('addBtnBtn').onclick = () => addControl({ type: 'button', input: 'A', label: '', size: 20 });
$('addStickBtn').onclick = () => addControl({ type: 'stick', side: 'R', floating: false, size: 30 });
$('addDpadBtn').onclick = () => addControl({ type: 'dpad', size: 28 });
$('themeSel').onchange = e => { layout.theme = e.target.value; render(); };
$('editCancel').onclick = () => exitEdit(false);
$('editSave').onclick = async () => {
  let name = $('layoutName').value.trim().slice(0, 40) || 'My layout';
  if (Object.values(PRESETS).some(p => p.name === name)) name += ' (mine)';
  const data = { name, theme: layout.theme, controls: layout.controls };
  try {
    const r = await fetch('/api/layouts/' + encodeURIComponent(name), {
      method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data),
    });
    if (!r.ok) throw new Error(await r.text());
  } catch (err) {
    toast('Could not save on the PC: ' + (err.message || 'offline')); return;
  }
  layouts['c:' + name] = clone(data);
  exitEdit(true);
  useLayout('c:' + name);
  toast(`Saved "${name}" - every phone can use it now`);
};

// ------------------------------------------------------------------ boot
$('nameInput').value = settings.name;
$('startBtn').onclick = startPlaying;

// Android browser: offer the native app. Chrome opens it if installed (it connects to this PC
// straight away), otherwise it goes to the download page.
if (/Android/i.test(navigator.userAgent) && !NATIVE) {
  const download = 'https://rifatadnan1322.github.io/couchpad/';
  $('appLink').href = 'intent://connect?o=' + encodeURIComponent(location.origin) +
    '#Intent;scheme=couchpad;package=com.couchpad.app;S.browser_fallback_url=' + encodeURIComponent(download) + ';end';
  $('appLink').hidden = false;
  $('appHint').hidden = false;
}
showSliderValues();
useLayout(currentId);
fillLayoutSelect($('layoutSelect'));
fetchLayouts().then(() => { if (!layouts[currentId]) currentId = 'p:party'; useLayout(currentId); fillLayoutSelect($('layoutSelect')); });

// for debugging from a desktop browser console
window.couchpad = { get layout() { return layout; }, computeState, settings };
})();
