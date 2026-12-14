import './style.css';
import * as pdfjs from 'pdfjs-dist/legacy/build/pdf.mjs';
import workerUrl from 'pdfjs-dist/legacy/build/pdf.worker.min.mjs?url';
import { PDFDocument } from 'pdf-lib';
import { Capacitor } from '@capacitor/core';
import { Filesystem, Directory } from '@capacitor/filesystem';
import { Share } from '@capacitor/share';
import { exportPdf, pageOp } from './export';
import type { Obj, TextObj, RectObj, ImgObj, Family, ImgData, RGB } from './types';

pdfjs.GlobalWorkerOptions.workerSrc = workerUrl;
const DATA = new URL('pdfjs/', document.baseURI).href;
const DOC_OPTS = { cMapUrl: DATA + 'cmaps/', cMapPacked: true, standardFontDataUrl: DATA + 'standard_fonts/', wasmUrl: DATA + 'wasm/', iccUrl: DATA + 'iccs/', isEvalSupported: false };

interface Item { id: string; str: string; x: number; y: number; w: number; size: number; ang: number; family: Family; bold: boolean }
interface PageState {
  n: number; pdf: any; bw: number; bh: number; scale: number; vp: any; el: HTMLDivElement; canvas: HTMLCanvasElement; svg: SVGSVGElement;
  surface: HTMLDivElement; items: Item[] | null; state: 'idle' | 'busy' | 'ready'; gen: number; task: any; visible: boolean;
}
type Tool = 'select' | 'text' | 'pen' | 'hl' | 'cover' | 'rect' | 'ell' | 'line' | 'arrow' | 'image';
const DRAW = new Set<Tool>(['pen', 'hl', 'cover', 'rect', 'ell', 'line', 'arrow']);

const $ = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const pagesEl = $('pages'), nameEl = $('name'), saveBtn = $<HTMLButtonElement>('save'), toolsEl = $('tools'), propsEl = $('props');
const sheet = $('sheet'), txt = $<HTMLTextAreaElement>('txt'), sizeIn = $<HTMLInputElement>('size'), colorIn = $<HTMLInputElement>('color'),
  fontIn = $<HTMLSelectElement>('font'), boldIn = $<HTMLInputElement>('bold');
const pc = $<HTMLInputElement>('pc'), pf = $<HTMLInputElement>('pf'), pfOn = $<HTMLInputElement>('pfOn'), pw = $<HTMLSelectElement>('pw');

// ---------------- state ----------------
let doc: any = null, file: File | null = null, bytes: Uint8Array | null = null, encrypted = false, fileName = 'document.pdf';
let pages: PageState[] = [];
let objs = new Map<string, Obj>();
const imgs = new Map<string, ImgData>();
let undoStack: string[] = [];
let tool: Tool = 'select';
let sel: string | null = null;
let selbox: HTMLDivElement | null = null;
let zoom = 1, flatten = false, uid = 0, layoutTok = 0, lastGesture = 0;
const cfg = { stroke: [0.88, 0.11, 0.28] as RGB, fill: [0.99, 0.88, 0.28] as RGB, fillOn: false, hl: [0.99, 0.88, 0.28] as RGB, sw: 2 };

const FONT_CSS: Record<Family, string> = { sans: "Helvetica, Arial, sans-serif", serif: "'Times New Roman', Times, serif", mono: "'Courier New', Courier, monospace" };
const toHex = (c: RGB) => '#' + c.map(v => Math.round(v * 255).toString(16).padStart(2, '0')).join('');
const fromHex = (h: string): RGB => [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16) / 255) as RGB;
const css = (c: RGB) => `rgb(${c.map(v => Math.round(v * 255)).join(',')})`;
const esc = (s: string) => s.replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]!));
const f1 = (n: number) => n.toFixed(1);

function toast(msg: string, ms = 3500) {
  const t = $('toast'); t.textContent = msg; t.hidden = false;
  clearTimeout((toast as any)._t); (toast as any)._t = setTimeout(() => (t.hidden = true), ms);
}

// geometry: PDF user space <-> css px on a page
const C = (p: PageState, x: number, y: number) => p.vp.convertToViewportPoint(x, y) as [number, number];
const P = (p: PageState, x: number, y: number) => p.vp.convertToPdfPoint(x, y) as [number, number];
function cssAng(p: PageState, a: number) { const [x0, y0] = C(p, 0, 0), [x1, y1] = C(p, Math.cos(a), Math.sin(a)); return Math.atan2(y1 - y0, x1 - x0); }

const mctx = document.createElement('canvas').getContext('2d')!;
function textW(t: string, size: number, f: Family, bold: boolean) {
  mctx.font = `${bold ? 'bold ' : ''}100px ${FONT_CSS[f]}`;
  return Math.max(...t.split('\n').map(l => mctx.measureText(l).width)) * size / 100;
}

// ---------------- undo ----------------
const snapshot = () => JSON.stringify([...objs.entries()]);
let lastPush = 0;
function pushUndo() { undoStack.push(snapshot()); if (undoStack.length > 60) undoStack.shift(); lastPush = Date.now(); }
function pushUndoSoon() { if (Date.now() - lastPush > 800) pushUndo(); lastPush = Date.now(); }
function undo() {
  const s = undoStack.pop(); if (!s) return toast('Nothing to undo');
  objs = new Map(JSON.parse(s)); if (sel && !objs.has(sel)) sel = null;
  pages.forEach(p => p.state === 'ready' && drawAll(p)); updateSel(); refreshProps();
}

// ---------------- open / load ----------------
const fileIn = $<HTMLInputElement>('file');
$('open').onclick = $('open2').onclick = $('mOpen').onclick = () => { closeMenu(); fileIn.click(); };
fileIn.onchange = async () => {
  const f = fileIn.files?.[0]; fileIn.value = '';
  if (!f) return;
  try {
    const data = new Uint8Array(await f.arrayBuffer());
    imgs.forEach(i => URL.revokeObjectURL(i.url)); imgs.clear();
    objs = new Map(); undoStack = []; sel = null; encrypted = false; file = f; bytes = null; fileName = f.name; zoom = 1;
    await loadDoc(data);
    nameEl.textContent = f.name; toolsEl.hidden = false; saveBtn.disabled = false;
    $<HTMLButtonElement>('zin').disabled = $<HTMLButtonElement>('zout').disabled = false;
    setTool('select');
    await buildPages();
  } catch (e: any) { toast('Could not open PDF: ' + (e?.message ?? e), 6000); }
};

async function loadDoc(data: Uint8Array) {
  const task = pdfjs.getDocument({ data, ...DOC_OPTS });
  task.onPassword = (cb: (p: string) => void, reason: number) => {
    encrypted = true;
    const pass = prompt(reason === 2 ? 'Wrong password. Try again:' : 'This PDF is password protected. Enter password:');
    if (pass == null) { task.destroy(); return; }
    cb(pass);
  };
  const d = await task.promise;
  const old = doc; doc = d;
  try { await old?.destroy(); } catch { /* ignore */ }
}
const getBytes = async () => bytes ?? new Uint8Array(await file!.arrayBuffer());

// ---------------- layout + lazy rendering (only visible pages hold memory) ----------------
let io: IntersectionObserver | null = null;
let queue: Promise<void> = Promise.resolve();

function targetWidth() { return Math.max(120, Math.min(pagesEl.clientWidth - 20, 900)) * zoom; }
function sizePage(p: PageState) {
  p.scale = targetWidth() / p.bw;
  p.el.style.width = p.bw * p.scale + 'px'; p.el.style.height = p.bh * p.scale + 'px';
}

async function buildPages() {
  if (!doc) return;
  const tok = ++layoutTok;
  io?.disconnect(); pages.forEach(release); pagesEl.innerHTML = ''; pages = []; selbox = null;
  const first = await doc.getPage(1);
  const v0 = first.getViewport({ scale: 1 });
  io = new IntersectionObserver(es => es.forEach(e => {
    const p = pages[Number((e.target as HTMLElement).dataset.n)]; if (!p) return;
    p.visible = e.isIntersecting;
    if (p.visible) schedule(p); else release(p);
  }), { root: pagesEl, rootMargin: '120% 0px' });
  for (let i = 0; i < doc.numPages; i++) {
    const el = document.createElement('div'); el.className = 'page'; el.dataset.n = String(i);
    const canvas = document.createElement('canvas');
    const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg'); svg.setAttribute('class', 'ov');
    const surface = document.createElement('div'); surface.className = 'surface';
    el.append(canvas, svg, surface); pagesEl.append(el);
    const p: PageState = { n: i, pdf: i === 0 ? first : null, bw: v0.width, bh: v0.height, scale: 1, vp: null, el, canvas, svg, surface, items: null, state: 'idle', gen: 0, task: null, visible: false };
    pages.push(p); sizePage(p);
    surface.addEventListener('pointerdown', e => drawStart(e, p));
    io.observe(el);
  }
  // fetch real page sizes in the background so mixed-size PDFs lay out correctly
  (async () => {
    for (let i = 1; i < doc.numPages; i++) {
      if (tok !== layoutTok) return;
      try { const pg = await doc.getPage(i + 1); const v = pg.getViewport({ scale: 1 }); const p = pages[i]; if (!p) return; p.pdf = pg; if (Math.abs(v.width - p.bw) + Math.abs(v.height - p.bh) > 0.5) { p.bw = v.width; p.bh = v.height; sizePage(p); } } catch { /* ignore */ }
      if (i % 8 === 0) await new Promise(r => setTimeout(r, 0));
    }
  })();
}

function schedule(p: PageState) {
  if (p.state !== 'idle') return;
  p.state = 'busy'; const g = ++p.gen;
  queue = queue.then(() => renderPage(p, g)).catch(() => { if (g === p.gen) p.state = 'idle'; });
}
function release(p: PageState) {
  p.gen++; try { p.task?.cancel(); } catch { /* ignore */ } p.task = null;
  p.canvas.width = 0; p.canvas.height = 0; p.svg.innerHTML = ''; p.state = 'idle';
  if (selbox && selbox.parentElement === p.el) { selbox.remove(); selbox = null; }
}

async function renderPage(p: PageState, g: number) {
  if (g !== p.gen || !p.visible || !doc) { if (g === p.gen) p.state = 'idle'; return; }
  p.pdf ??= await doc.getPage(p.n + 1);
  if (g !== p.gen) return;
  p.vp = p.pdf.getViewport({ scale: p.scale });
  const cw = p.vp.width, ch = p.vp.height;
  let k = Math.min(window.devicePixelRatio || 1, 2);
  const maxPix = 3_200_000;                         // hard cap keeps phones from running out of memory
  if (cw * ch * k * k > maxPix) k = Math.sqrt(maxPix / (cw * ch));
  p.canvas.width = Math.floor(cw * k); p.canvas.height = Math.floor(ch * k);
  p.task = p.pdf.render({ canvasContext: p.canvas.getContext('2d')!, viewport: p.pdf.getViewport({ scale: p.scale * k }), canvas: p.canvas });
  try { await p.task.promise; } catch { return; }   // cancelled
  if (g !== p.gen) return;
  if (!p.items) p.items = await extractItems(p);
  if (g !== p.gen) return;
  p.state = 'ready';
  p.svg.setAttribute('viewBox', `0 0 ${f1(cw)} ${f1(ch)}`);
  p.svg.innerHTML = '<g class="gi"></g><g class="go"></g><g class="gd"></g>';
  drawAll(p); updateSel();
}

async function extractItems(p: PageState): Promise<Item[]> {
  const tc = await p.pdf.getTextContent();
  const out: Item[] = [];
  tc.items.forEach((it: any, idx: number) => {
    if (!it.str || !it.str.trim()) return;
    const [a, b, , d, e, f] = it.transform as number[];
    const size = Math.hypot(a, b) || Math.abs(d); if (!size) return;
    const fam = String((tc.styles as any)[it.fontName]?.fontFamily || '');
    let bold = false;
    try { if (p.pdf.commonObjs.has(it.fontName)) bold = /bold|black|heavy|semibold/i.test(p.pdf.commonObjs.get(it.fontName)?.name ?? ''); } catch { /* ignore */ }
    out.push({ id: `${p.n}:${idx}`, str: it.str, x: e, y: f, w: it.width, size, ang: Math.atan2(b, a), bold,
      family: /mono/i.test(fam) ? 'mono' : /serif/i.test(fam) && !/sans/i.test(fam) ? 'serif' : 'sans' });
  });
  return out;
}

function relayout() {
  const fx = (pagesEl.scrollLeft + pagesEl.clientWidth / 2) / Math.max(1, pagesEl.scrollWidth);
  const fy = (pagesEl.scrollTop + pagesEl.clientHeight / 2) / Math.max(1, pagesEl.scrollHeight);
  io?.disconnect(); pages.forEach(release); pages.forEach(sizePage);
  pagesEl.scrollLeft = fx * pagesEl.scrollWidth - pagesEl.clientWidth / 2;
  pagesEl.scrollTop = fy * pagesEl.scrollHeight - pagesEl.clientHeight / 2;
  pages.forEach(p => io!.observe(p.el));
}
function setZoom(z: number) { zoom = Math.max(0.6, Math.min(3.5, z)); relayout(); }
$('zin').onclick = () => setZoom(zoom * 1.25); $('zout').onclick = () => setZoom(zoom / 1.25);
let rt: number, lastW = 0;
window.addEventListener('resize', () => { clearTimeout(rt); rt = window.setTimeout(() => { if (doc && Math.abs(pagesEl.clientWidth - lastW) > 40) { lastW = pagesEl.clientWidth; relayout(); } }, 250); });
lastW = pagesEl.clientWidth;

function currentPage(): number {
  const r = pagesEl.getBoundingClientRect(), cy = r.top + r.height / 2;
  let best = 0, bd = 1e12;
  for (const p of pages) { const b = p.el.getBoundingClientRect(); const d = cy < b.top ? b.top - cy : cy > b.bottom ? cy - b.bottom : 0; if (d < bd) { bd = d; best = p.n; } }
  return best;
}

// ---------------- colour sampling ----------------
function sampleRegion(p: PageState, l: number, t: number, r: number, b: number, maxW = 160, maxH = 160): { bg: RGB; fg: RGB } {
  const k = p.canvas.width / p.vp.width;
  const x0 = Math.max(0, Math.floor(l * k)), y0 = Math.max(0, Math.floor(t * k));
  const w = Math.min(p.canvas.width, Math.ceil(r * k)) - x0, h = Math.min(p.canvas.height, Math.ceil(b * k)) - y0;
  if (w < 1 || h < 1) return { bg: [1, 1, 1], fg: [0, 0, 0] };
  const tw = Math.min(w, maxW), th = Math.min(h, maxH);
  const tmp = document.createElement('canvas'); tmp.width = tw; tmp.height = th;
  const tc = tmp.getContext('2d', { willReadFrequently: true })!; tc.imageSmoothingEnabled = false;
  tc.drawImage(p.canvas, x0, y0, w, h, 0, 0, tw, th);
  const d = tc.getImageData(0, 0, tw, th).data;
  // most common colour bucket = background; use the *mean* of that bucket for an exact match
  const hist = new Map<number, [number, number, number, number]>();
  for (let i = 0; i < d.length; i += 4) {
    const key = ((d[i] >> 4) << 8) | ((d[i + 1] >> 4) << 4) | (d[i + 2] >> 4);
    const e = hist.get(key); if (e) { e[0]++; e[1] += d[i]; e[2] += d[i + 1]; e[3] += d[i + 2]; } else hist.set(key, [1, d[i], d[i + 1], d[i + 2]]);
  }
  let best: [number, number, number, number] = [1, 255, 255, 255];
  hist.forEach(e => { if (e[0] > best[0] || best[0] === 1 && e[0] === 1) best = e; });
  const bg = [best[1] / best[0], best[2] / best[0], best[3] / best[0]];
  const fh = new Map<number, number>();
  for (let i = 0; i < d.length; i += 4) {
    if (Math.abs(d[i] - bg[0]) + Math.abs(d[i + 1] - bg[1]) + Math.abs(d[i + 2] - bg[2]) > 240) { const key = ((d[i] >> 5) << 6) | ((d[i + 1] >> 5) << 3) | (d[i + 2] >> 5); fh.set(key, (fh.get(key) ?? 0) + 1); }
  }
  let fk = -1, fn = 0; fh.forEach((n, key) => { if (n > fn) { fn = n; fk = key; } });
  return { bg: bg.map(v => v / 255) as RGB, fg: fk < 0 ? [0, 0, 0] : [((fk >> 6) & 7) * 36 / 255, ((fk >> 3) & 7) * 36 / 255, (fk & 7) * 36 / 255] };
}
function itemBox(p: PageState, it: { x: number; y: number; w: number; size: number; ang: number }) {
  const pts = textCorners(it, it.w, 1).map(([x, y]) => C(p, x, y));
  return { l: Math.min(...pts.map(q => q[0])), r: Math.max(...pts.map(q => q[0])), t: Math.min(...pts.map(q => q[1])), b: Math.max(...pts.map(q => q[1])) };
}

// ---------------- drawing the overlay (SVG) ----------------
function textCorners(o: { x: number; y: number; size: number; ang: number }, w: number, lines: number): [number, number][] {
  const c = Math.cos(o.ang), s = Math.sin(o.ang), top = 0.85 * o.size, bot = -0.22 * o.size - (lines - 1) * 1.15 * o.size;
  return ([[0, top], [w, top], [w, bot], [0, bot]] as [number, number][]).map(([dx, dy]) => [o.x + dx * c - dy * s, o.y + dx * s + dy * c]);
}
const poly = (p: PageState, pts: [number, number][]) => pts.map(([x, y]) => C(p, x, y)).map(q => f1(q[0]) + ',' + f1(q[1])).join(' ');

function objSvg(p: PageState, o: Obj): string {
  const s = p.scale, id = `class="h" data-k="o" data-id="${o.id}"`;
  switch (o.kind) {
    case 'text': {
      const [x, y] = C(p, o.x, o.y), a = cssAng(p, o.ang) * 180 / Math.PI, lines = o.text.split('\n');
      const cover = o.cover && o.bg ? `<polygon points="${poly(p, textCorners({ x: o.cover.x - 0.6, y: o.cover.y, size: o.cover.size, ang: o.ang }, o.cover.w + 1.2, 1))}" fill="${css(o.bg)}"/>` : '';
      const tsp = lines.map((l, i) => `<tspan x="0" dy="${i ? f1(1.15 * o.size * s) : 0}">${esc(l) || ' '}</tspan>`).join('');
      const w = Math.max(o.w, o.cover?.w ?? 0, 6);
      return `<g ${id}>${cover}<polygon points="${poly(p, textCorners(o, w, lines.length))}" fill="transparent"/><text transform="translate(${f1(x)} ${f1(y)}) rotate(${f1(a)})" font-size="${f1(o.size * s)}" fill="${css(o.color)}" font-family="${FONT_CSS[o.family]}" font-weight="${o.bold ? 700 : 400}" style="white-space:pre">${tsp}</text></g>`;
    }
    case 'rect': case 'ell': {
      const [ax, ay] = C(p, o.x1, o.y1), [bx, by] = C(p, o.x2, o.y2);
      const x = Math.min(ax, bx), y = Math.min(ay, by), w = Math.abs(bx - ax), h = Math.abs(by - ay);
      const st = `fill="${o.fill ? css(o.fill) : 'none'}" stroke="${o.stroke ? css(o.stroke) : 'none'}" stroke-width="${f1(o.sw * s)}"${o.mul ? ' style="mix-blend-mode:multiply"' : ''}`;
      return o.kind === 'rect' ? `<rect ${id} x="${f1(x)}" y="${f1(y)}" width="${f1(w)}" height="${f1(h)}" ${st}/>`
        : `<ellipse ${id} cx="${f1(x + w / 2)}" cy="${f1(y + h / 2)}" rx="${f1(w / 2)}" ry="${f1(h / 2)}" ${st}/>`;
    }
    case 'line': {
      const [ax, ay] = C(p, o.x1, o.y1), [bx, by] = C(p, o.x2, o.y2);
      let head = '';
      if (o.arrow) { const a = Math.atan2(by - ay, bx - ax), L = Math.max(o.sw * 4, 10) * s; head = [0.45, -0.45].map(d => `<line x1="${f1(bx)}" y1="${f1(by)}" x2="${f1(bx - L * Math.cos(a - d))}" y2="${f1(by - L * Math.sin(a - d))}"/>`).join(''); }
      return `<g ${id} stroke="${css(o.color)}" stroke-width="${f1(o.sw * s)}" stroke-linecap="round"><line x1="${f1(ax)}" y1="${f1(ay)}" x2="${f1(bx)}" y2="${f1(by)}"/>${head}<line x1="${f1(ax)}" y1="${f1(ay)}" x2="${f1(bx)}" y2="${f1(by)}" stroke="transparent" stroke-width="${Math.max(o.sw * s, 26)}"/></g>`;
    }
    case 'ink': {
      const pts: string[] = []; for (let i = 0; i < o.pts.length; i += 2) { const [x, y] = C(p, o.pts[i], o.pts[i + 1]); pts.push(f1(x) + ',' + f1(y)); }
      const pl = pts.length === 1 ? pts[0] + ' ' + pts[0] : pts.join(' ');
      return `<g ${id} fill="none" stroke-linecap="round" stroke-linejoin="round"><polyline points="${pl}" stroke="${css(o.color)}" stroke-width="${f1(o.sw * s)}"/><polyline points="${pl}" stroke="transparent" stroke-width="${Math.max(o.sw * s, 26)}"/></g>`;
    }
    case 'img': {
      const d = imgs.get(o.img); const [x, y] = C(p, o.x, o.y);
      return `<image ${id} href="${d?.url ?? ''}" x="${f1(x)}" y="${f1(y - o.h * s)}" width="${f1(o.w * s)}" height="${f1(o.h * s)}" preserveAspectRatio="none"/>`;
    }
  }
}
function drawItems(p: PageState) {
  const g = p.svg.querySelector('.gi'); if (!g || !p.items) return;
  g.innerHTML = p.items.filter(it => !objs.has(it.id)).map(it => `<polygon class="h" data-k="i" data-id="${it.id}" points="${poly(p, textCorners(it, it.w, 1))}" fill="transparent"/>`).join('');
}
function drawObjs(p: PageState) {
  const g = p.svg.querySelector('.go'); if (!g) return;
  let s = ''; for (const o of objs.values()) if (o.page === p.n) s += objSvg(p, o);
  g.innerHTML = s;
}
function drawAll(p: PageState) { drawItems(p); drawObjs(p); }

// ---------------- selection box / move / resize ----------------
type Box = { l: number; t: number; r: number; b: number };
function bboxCss(p: PageState, o: Obj): Box {
  const pts: [number, number][] = [];
  if (o.kind === 'text') textCorners(o, Math.max(o.w, 6), o.text.split('\n').length).forEach(([x, y]) => pts.push(C(p, x, y)));
  else if (o.kind === 'rect' || o.kind === 'ell' || o.kind === 'line') { pts.push(C(p, o.x1, o.y1), C(p, o.x2, o.y2)); }
  else if (o.kind === 'ink') { for (let i = 0; i < o.pts.length; i += 2) pts.push(C(p, o.pts[i], o.pts[i + 1])); }
  else if (o.kind === 'img') { const [x, y] = C(p, o.x, o.y); pts.push([x, y], [x + o.w * p.scale, y - o.h * p.scale]); }
  else pts.push([0, 0]);
  return { l: Math.min(...pts.map(q => q[0])), r: Math.max(...pts.map(q => q[0])), t: Math.min(...pts.map(q => q[1])), b: Math.max(...pts.map(q => q[1])) };
}
function setBox(p: PageState, o: RectObj | ImgObj, b: Box) {
  if (o.kind === 'img') { const [x, y] = P(p, b.l, b.b); o.x = x; o.y = y; o.w = (b.r - b.l) / p.scale; o.h = (b.b - b.t) / p.scale; }
  else { const [x1, y1] = P(p, b.l, b.t), [x2, y2] = P(p, b.r, b.b); o.x1 = x1; o.y1 = y1; o.x2 = x2; o.y2 = y2; }
}
function moveObj(p: PageState, o: Obj, dx: number, dy: number) {
  const [a0, b0] = P(p, 0, 0), [a1, b1] = P(p, dx, dy), vx = a1 - a0, vy = b1 - b0;
  if (o.kind === 'text' || o.kind === 'img') { o.x += vx; o.y += vy; }
  else if (o.kind === 'ink') { for (let i = 0; i < o.pts.length; i += 2) { o.pts[i] += vx; o.pts[i + 1] += vy; } }
  else { o.x1 += vx; o.x2 += vx; o.y1 += vy; o.y2 += vy; }
}
const PAD = 5;
function handlesFor(o: Obj): string[] { return o.kind === 'rect' || o.kind === 'ell' || o.kind === 'img' ? ['nw', 'ne', 'sw', 'se'] : o.kind === 'line' ? ['p1', 'p2'] : []; }

function select(id: string | null) { sel = id; updateSel(); refreshProps(); }
function updateSel() {
  selbox?.remove(); selbox = null;
  if (!sel) return;
  const o = objs.get(sel); if (!o) { sel = null; return; }
  const p = pages[o.page]; if (!p || p.state !== 'ready') return;
  selbox = document.createElement('div'); selbox.className = 'selbox';
  for (const h of handlesFor(o)) { const d = document.createElement('div'); d.className = 'hdl'; d.dataset.h = h; selbox.append(d); }
  p.el.append(selbox); positionSel(p, o);
  selbox.addEventListener('pointerdown', e => beginDrag(e, p, o, (e.target as HTMLElement).dataset.h || 'move'));
}
function positionSel(p: PageState, o: Obj) {
  if (!selbox) return;
  const b = bboxCss(p, o);
  selbox.style.left = b.l - PAD + 'px'; selbox.style.top = b.t - PAD + 'px';
  selbox.style.width = b.r - b.l + 2 * PAD + 'px'; selbox.style.height = b.b - b.t + 2 * PAD + 'px';
  selbox.querySelectorAll<HTMLElement>('.hdl').forEach(h => {
    const n = h.dataset.h!; let x = 0, y = 0;
    if (o.kind === 'line' && (n === 'p1' || n === 'p2')) { const [ax, ay] = C(p, n === 'p1' ? o.x1 : o.x2, n === 'p1' ? o.y1 : o.y2); x = ax - b.l + PAD; y = ay - b.t + PAD; }
    else { x = (n.includes('e') ? b.r - b.l : 0) + PAD; y = (n.includes('s') ? b.b - b.t : 0) + PAD; }
    h.style.left = x + 'px'; h.style.top = y + 'px';
  });
}
function beginDrag(e: PointerEvent, p: PageState, o: Obj, mode: string) {
  e.preventDefault(); e.stopPropagation();
  const el = e.currentTarget as HTMLElement; try { el.setPointerCapture(e.pointerId); } catch { /* ignore */ }
  pushUndo();
  const k = p.vp.width / p.el.getBoundingClientRect().width;
  let lx = e.clientX, ly = e.clientY, moved = false;
  const b0 = bboxCss(p, o), aspect = o.kind === 'img' ? o.w / o.h : 0;
  const move = (ev: PointerEvent) => {
    const dx = (ev.clientX - lx) * k, dy = (ev.clientY - ly) * k; lx = ev.clientX; ly = ev.clientY;
    if (dx || dy) moved = true;
    const r = p.el.getBoundingClientRect(), px = (ev.clientX - r.left) * k, py = (ev.clientY - r.top) * k;
    if (mode === 'move') moveObj(p, o, dx, dy);
    else if (o.kind === 'line') { const [x, y] = P(p, px, py); if (mode === 'p1') { o.x1 = x; o.y1 = y; } else { o.x2 = x; o.y2 = y; } }
    else if (o.kind === 'rect' || o.kind === 'ell' || o.kind === 'img') {
      const fx = mode.includes('w') ? b0.r : b0.l, fy = mode.includes('n') ? b0.b : b0.t;
      let qx = px, qy = py;
      if (aspect) { const w = Math.max(10, Math.abs(px - fx)); const h = w / aspect; qx = fx + (px < fx ? -w : w); qy = fy + (py < fy ? -h : h); }
      setBox(p, o, { l: Math.min(fx, qx), r: Math.max(fx, qx), t: Math.min(fy, qy), b: Math.max(fy, qy) });
    }
    drawObjs(p); positionSel(p, o);
  };
  const up = () => { el.removeEventListener('pointermove', move); el.removeEventListener('pointerup', up); el.removeEventListener('pointercancel', up); if (!moved) undoStack.pop(); lastGesture = performance.now(); };
  el.addEventListener('pointermove', move); el.addEventListener('pointerup', up); el.addEventListener('pointercancel', up);
}

// ---------------- properties bar ----------------
const SHOW: Record<string, string> = { text: 'c', img: '', hl: 'f', cover: 'f', rect: 'cfw', ell: 'cfw', line: 'cw', arrow: 'cw', pen: 'cw' };
function keyOf(o: Obj) { return o.kind === 'text' ? 'text' : o.kind === 'img' ? 'img' : o.kind === 'line' ? (o.arrow ? 'arrow' : 'line') : o.kind === 'ink' ? 'pen' : o.mul ? 'hl' : o.cover ? 'cover' : o.kind; }
function refreshProps() {
  const o = sel ? objs.get(sel) : null;
  const key = o ? keyOf(o) : DRAW.has(tool) ? tool : null;
  propsEl.hidden = !key; if (!key) return;
  const sh = SHOW[key] ?? '';
  (propsEl.querySelector('.pc') as HTMLElement).hidden = !sh.includes('c');
  (propsEl.querySelector('.pf') as HTMLElement).hidden = !sh.includes('f');
  (propsEl.querySelector('.pw') as HTMLElement).hidden = !sh.includes('w');
  $('pdel').hidden = !o;
  pfOn.hidden = key === 'hl' || key === 'cover';
  let stroke = cfg.stroke, fill = key === 'hl' ? cfg.hl : cfg.fill, on = cfg.fillOn, sw = cfg.sw;
  if (o) {
    if (o.kind === 'text' || o.kind === 'line' || o.kind === 'ink') stroke = o.color; else if ((o.kind === 'rect' || o.kind === 'ell') && o.stroke) stroke = o.stroke;
    if (o.kind === 'rect' || o.kind === 'ell') { on = !!o.fill; if (o.fill) fill = o.fill; sw = o.sw; } else if (o.kind === 'line' || o.kind === 'ink') sw = o.sw;
  } else if (key === 'hl' || key === 'cover') on = true;
  pc.value = toHex(stroke); pf.value = toHex(fill); pfOn.checked = on; pw.value = String([1, 2, 4, 8, 14].reduce((a, b) => Math.abs(b - sw) < Math.abs(a - sw) ? b : a));
}
function curObj() { return sel ? objs.get(sel) ?? null : null; }
function redrawSel() { const o = curObj(); if (!o) return; const p = pages[o.page]; if (p?.state === 'ready') { drawObjs(p); positionSel(p, o); } }
pc.oninput = () => { const c = fromHex(pc.value), o = curObj(); if (!o) { cfg.stroke = c; return; } pushUndoSoon(); if (o.kind === 'text' || o.kind === 'line' || o.kind === 'ink') o.color = c; else if (o.kind === 'rect' || o.kind === 'ell') o.stroke = c; redrawSel(); };
pf.oninput = () => { const c = fromHex(pf.value), o = curObj(); if (!o) { if (tool === 'hl') cfg.hl = c; else cfg.fill = c; return; } pushUndoSoon(); if (o.kind === 'rect' || o.kind === 'ell') { o.fill = c; pfOn.checked = true; } redrawSel(); };
pfOn.onchange = () => { const o = curObj(); if (!o) { cfg.fillOn = pfOn.checked; return; } pushUndo(); if (o.kind === 'rect' || o.kind === 'ell') o.fill = pfOn.checked ? fromHex(pf.value) : null; redrawSel(); };
pw.onchange = () => { const v = +pw.value, o = curObj(); if (!o) { cfg.sw = v; return; } pushUndo(); if (o.kind === 'rect' || o.kind === 'ell' || o.kind === 'line' || o.kind === 'ink') o.sw = v; redrawSel(); };
$('pdel').onclick = () => { const o = curObj(); if (!o) return; pushUndo(); objs.delete(o.id); const p = pages[o.page]; select(null); if (p?.state === 'ready') drawAll(p); };
$('pdone').onclick = () => { select(null); if (tool !== 'pen' && tool !== 'hl') setTool('select'); else refreshProps(); };

// ---------------- tools ----------------
function setTool(t: Tool) {
  tool = t; if (t !== 'select') select(null);
  pagesEl.className = `mode-${t}${DRAW.has(t) ? ' drawing' : ''}`;
  toolsEl.querySelectorAll<HTMLElement>('[data-tool]').forEach(b => b.classList.toggle('on', b.dataset.tool === t));
  refreshProps();
  if (DRAW.has(t)) toast(t === 'cover' ? 'Drag over anything to erase it (fills with the page colour).' : 'Drag on the page. Use two fingers to scroll.', 3500);
  if (t === 'text') toast('Tap any text to change it, or tap empty space to add new text.', 3500);
}
toolsEl.querySelectorAll<HTMLElement>('[data-tool]').forEach(b => b.onclick = () => {
  const t = b.dataset.tool as Tool;
  if (t === 'image') { imgIn.click(); return; }
  setTool(t);
});
$('tUndo').onclick = undo;

// -------- drawing with pointer events --------
const touches = new Map<number, { x: number; y: number }>();
interface Draw { p: PageState; x0: number; y0: number; pts: number[]; id: number; k: number; box: DOMRect }
let draw: Draw | null = null;
let gest: { cx: number; cy: number; sl: number; st: number } | null = null;

function drawStart(e: PointerEvent, p: PageState) {
  if (p.state !== 'ready' || (e.pointerType === 'touch' && touches.size > 1)) return;
  e.preventDefault();
  const box = p.el.getBoundingClientRect(), k = p.vp.width / box.width;
  const x = (e.clientX - box.left) * k, y = (e.clientY - box.top) * k;
  draw = { p, x0: x, y0: y, pts: [x, y], id: e.pointerId, k, box };
  try { p.surface.setPointerCapture(e.pointerId); } catch { /* ignore */ }
  p.surface.onpointermove = ev => drawMove(ev); p.surface.onpointerup = ev => drawEnd(ev, false); p.surface.onpointercancel = ev => drawEnd(ev, true);
}
function drawDraft() {
  if (!draw) return; const { p, x0, y0, pts } = draw, g = p.svg.querySelector('.gd'); if (!g) return;
  const x1 = pts[pts.length - 2], y1 = pts[pts.length - 1], s = p.scale, sw = cfg.sw * s;
  const stroke = css(cfg.stroke), bx = Math.min(x0, x1), by = Math.min(y0, y1), bw = Math.abs(x1 - x0), bh = Math.abs(y1 - y0);
  const rectAttrs = `x="${f1(bx)}" y="${f1(by)}" width="${f1(bw)}" height="${f1(bh)}"`;
  let h = '';
  if (tool === 'pen') { const pl: string[] = []; for (let i = 0; i < pts.length; i += 2) pl.push(f1(pts[i]) + ',' + f1(pts[i + 1])); h = `<polyline fill="none" stroke="${stroke}" stroke-width="${f1(sw)}" stroke-linecap="round" stroke-linejoin="round" points="${pl.join(' ')}"/>`; }
  else if (tool === 'hl') h = `<rect ${rectAttrs} fill="${css(cfg.hl)}" style="mix-blend-mode:multiply"/>`;
  else if (tool === 'cover') h = `<rect ${rectAttrs} fill="#fff" fill-opacity=".6" stroke="#2563eb" stroke-dasharray="6 4"/>`;
  else if (tool === 'rect') h = `<rect ${rectAttrs} fill="${cfg.fillOn ? css(cfg.fill) : 'none'}" stroke="${stroke}" stroke-width="${f1(sw)}"/>`;
  else if (tool === 'ell') h = `<ellipse cx="${f1(bx + bw / 2)}" cy="${f1(by + bh / 2)}" rx="${f1(bw / 2)}" ry="${f1(bh / 2)}" fill="${cfg.fillOn ? css(cfg.fill) : 'none'}" stroke="${stroke}" stroke-width="${f1(sw)}"/>`;
  else h = `<line x1="${f1(x0)}" y1="${f1(y0)}" x2="${f1(x1)}" y2="${f1(y1)}" stroke="${stroke}" stroke-width="${f1(sw)}" stroke-linecap="round"/>`;
  g.innerHTML = h;
}
function drawMove(e: PointerEvent) {
  if (!draw || e.pointerId !== draw.id) return;
  const x = (e.clientX - draw.box.left) * draw.k, y = (e.clientY - draw.box.top) * draw.k;
  if (tool === 'pen') { const n = draw.pts.length; if (Math.hypot(x - draw.pts[n - 2], y - draw.pts[n - 1]) < 1.5) return; draw.pts.push(x, y); }
  else { draw.pts[2] = x; draw.pts[3] = y; draw.pts.length = 4; }
  drawDraft();
}
function abortDraw() { if (!draw) return; const g = draw.p.svg.querySelector('.gd'); if (g) g.innerHTML = ''; draw.p.surface.onpointermove = draw.p.surface.onpointerup = draw.p.surface.onpointercancel = null; draw = null; }
function drawEnd(e: PointerEvent, cancelled: boolean) {
  if (!draw || e.pointerId !== draw.id) return;
  const { p, x0, y0, pts } = draw; const x1 = pts[pts.length - 2], y1 = pts[pts.length - 1];
  abortDraw(); lastGesture = performance.now();
  if (cancelled) return;
  const id = `o${++uid}`, w = Math.abs(x1 - x0), h = Math.abs(y1 - y0), base = { id, page: p.n };
  let o: Obj;
  const pp = (x: number, y: number) => P(p, x, y);
  if (tool === 'pen') { const flat: number[] = []; for (let i = 0; i < pts.length; i += 2) flat.push(...pp(pts[i], pts[i + 1])); o = { ...base, kind: 'ink', pts: flat, color: cfg.stroke, sw: cfg.sw }; }
  else if (tool === 'line' || tool === 'arrow') { if (Math.hypot(w, h) < 6) return; const [a, b] = pp(x0, y0), [c, d] = pp(x1, y1); o = { ...base, kind: 'line', x1: a, y1: b, x2: c, y2: d, color: cfg.stroke, sw: cfg.sw, arrow: tool === 'arrow' }; }
  else {
    if (w < 6 || h < 6) return;
    const [a, b] = pp(Math.min(x0, x1), Math.min(y0, y1)), [c, d] = pp(Math.max(x0, x1), Math.max(y0, y1));
    const r: RectObj = { ...base, kind: tool === 'ell' ? 'ell' : 'rect', x1: a, y1: b, x2: c, y2: d, fill: null, stroke: null, sw: cfg.sw };
    if (tool === 'hl') { r.fill = cfg.hl; r.mul = true; }
    else if (tool === 'cover') { r.fill = sampleRegion(p, Math.min(x0, x1), Math.min(y0, y1), Math.max(x0, x1), Math.max(y0, y1)).bg; r.cover = true; }
    else { r.stroke = cfg.stroke; r.fill = cfg.fillOn ? cfg.fill : null; }
    o = r;
  }
  pushUndo(); objs.set(id, o); drawObjs(p);
  if (tool === 'pen' || tool === 'hl') return;                     // stay in the tool for repeated strokes
  setTool('select'); select(id);
}

// two-finger pan (while a drawing tool is active, one finger draws)
pagesEl.addEventListener('pointerdown', e => {
  if (e.pointerType !== 'touch') return;
  touches.set(e.pointerId, { x: e.clientX, y: e.clientY });
  if (touches.size === 2 && DRAW.has(tool)) {
    abortDraw();
    const [a, b] = [...touches.values()];
    gest = { cx: (a.x + b.x) / 2, cy: (a.y + b.y) / 2, sl: pagesEl.scrollLeft, st: pagesEl.scrollTop };
  }
}, true);
pagesEl.addEventListener('pointermove', e => {
  if (!touches.has(e.pointerId)) return; touches.set(e.pointerId, { x: e.clientX, y: e.clientY });
  if (gest && touches.size >= 2) { const [a, b] = [...touches.values()]; pagesEl.scrollLeft = gest.sl - ((a.x + b.x) / 2 - gest.cx); pagesEl.scrollTop = gest.st - ((a.y + b.y) / 2 - gest.cy); }
}, true);
const endTouch = (e: PointerEvent) => {
  if (!touches.delete(e.pointerId)) return;
  if (gest && touches.size < 2) { lastGesture = performance.now(); gest = null; }
};
pagesEl.addEventListener('pointerup', endTouch, true); pagesEl.addEventListener('pointercancel', endTouch, true);

// -------- taps: edit text / select objects / add text --------
pagesEl.addEventListener('click', e => {
  if (performance.now() - lastGesture < 350) return;
  const t = e.target as Element; if (t.closest('.selbox')) return;
  const pageEl = t.closest('.page') as HTMLElement | null; if (!pageEl) return;
  const p = pages[Number(pageEl.dataset.n)]; if (!p || p.state !== 'ready') return;
  const h = t.closest('[data-id]') as HTMLElement | null;
  if (h) {
    const id = h.dataset.id!;
    if (h.dataset.k === 'i') { const it = p.items!.find(i => i.id === id); if (it) openText(p, it); }
    else { const o = objs.get(id)!; if (o.kind === 'text') openText(p, null, o); else select(id); }
    return;
  }
  if (tool === 'text') {
    const r = p.el.getBoundingClientRect(), k = p.vp.width / r.width, med = medianSize(p);
    const [x, y] = P(p, (e.clientX - r.left) * k, (e.clientY - r.top) * k + med * p.scale * 0.35);
    openText(p, null, null, { x, y });
  } else select(null);
});

// ---------------- text editor sheet ----------------
let cur: { p: PageState; it: Item | null; o: TextObj | null; at?: { x: number; y: number } } | null = null;
const medianSize = (p: PageState) => { const s = (p.items ?? []).map(i => i.size).sort((a, b) => a - b); return s.length ? s[s.length >> 1] : 12; };

function openText(p: PageState, it: Item | null, o?: TextObj | null, at?: { x: number; y: number }) {
  const e = o ?? (it ? (objs.get(it.id) as TextObj | undefined) ?? null : null);
  cur = { p, it, o: e, at };
  const isNew = !it && !e;
  $('sheetTitle').textContent = isNew ? 'Add text' : 'Edit text';
  txt.value = e?.text ?? it?.str ?? '';
  sizeIn.value = String(+(e?.size ?? it?.size ?? medianSize(p)).toFixed(1));
  let col: RGB = e?.color ?? [0, 0, 0];
  if (!e && it) { const b = itemBox(p, it); col = sampleRegion(p, b.l, b.t, b.r, b.b, 600, 200).fg; }
  colorIn.value = toHex(col);
  fontIn.value = e?.family ?? it?.family ?? 'sans'; boldIn.checked = e?.bold ?? it?.bold ?? false;
  $('del').hidden = isNew; $('del').textContent = it || e?.orig ? 'Erase' : 'Delete';
  sheet.hidden = false; txt.focus(); txt.select();
}
const closeSheet = () => { sheet.hidden = true; cur = null; };
$('cancel').onclick = closeSheet; sheet.onclick = ev => { if (ev.target === sheet) closeSheet(); };

function commit(text: string, force = false): string | null {
  if (!cur) return null;
  const { p, it, o: old, at } = cur;
  const size = Math.max(1, parseFloat(sizeIn.value) || 12), color = fromHex(colorIn.value), family = fontIn.value as Family, bold = boldIn.checked;
  let id: string | null = null;
  if (it) {
    const unchanged = !old && text === it.str && Math.abs(size - it.size) < 0.05 && !force;
    if (unchanged) { closeSheet(); return null; }
    pushUndo(); id = it.id;
    const b = itemBox(p, it);
    objs.set(id, { id, page: p.n, kind: 'text', text, x: it.x, y: it.y, size, color, family, bold, ang: it.ang, w: Math.max(it.w, text ? textW(text, size, family, bold) : 0),
      cover: { x: it.x, y: it.y, w: it.w, size: it.size }, bg: old?.bg ?? sampleRegion(p, b.l, b.t, b.r, b.b, 600, 200).bg, orig: true });
  } else if (old) {
    pushUndo(); id = old.id;
    if (!text && !old.orig) { objs.delete(id); id = null; } else objs.set(id, { ...old, text, size, color, family, bold, w: text ? textW(text, size, family, bold) : old.w });
  } else if (at && text) {
    pushUndo(); id = `o${++uid}`;
    objs.set(id, { id, page: p.n, kind: 'text', text, x: at.x, y: at.y, size, color, family, bold, ang: (p.pdf.rotate || 0) * Math.PI / 180, w: textW(text, size, family, bold) });
  }
  closeSheet(); drawAll(p);
  return id;
}
$('ok').onclick = () => { commit(txt.value); };
$('del').onclick = () => { commit(''); };
$('move').onclick = () => { const id = commit(txt.value, true); if (id) { setTool('select'); select(id); toast('Drag the box to move it', 2500); } };

// ---------------- images ----------------
const imgIn = $<HTMLInputElement>('imgfile');
imgIn.onchange = async () => {
  const f = imgIn.files?.[0]; imgIn.value = ''; if (!f || !doc) return;
  try {
    const bmp = await createImageBitmap(f);
    const sc = Math.min(1, 1600 / Math.max(bmp.width, bmp.height)), w = Math.round(bmp.width * sc), h = Math.round(bmp.height * sc);
    const cv = document.createElement('canvas'); cv.width = w; cv.height = h; const cx = cv.getContext('2d')!;
    const png = f.type === 'image/png'; if (!png) { cx.fillStyle = '#fff'; cx.fillRect(0, 0, w, h); }
    cx.drawImage(bmp, 0, 0, w, h); bmp.close?.();
    const mime = png ? 'image/png' : 'image/jpeg';
    const blob: Blob = await new Promise(r => cv.toBlob(b => r(b!), mime, 0.9));
    cv.width = cv.height = 0;
    const img = `img${++uid}`;
    imgs.set(img, { bytes: new Uint8Array(await blob.arrayBuffer()), mime, url: URL.createObjectURL(blob), ratio: w / h });
    const p = pages[currentPage()]; if (!p || p.state !== 'ready') { toast('Scroll to the page first'); return; }
    const pr = p.el.getBoundingClientRect(), vr = pagesEl.getBoundingClientRect();
    const k = p.vp.width / pr.width;
    const cxm = (Math.max(pr.left, vr.left) + Math.min(pr.right, vr.right)) / 2 - pr.left, cym = (Math.max(pr.top, vr.top) + Math.min(pr.bottom, vr.bottom)) / 2 - pr.top;
    const bw = p.vp.width * 0.4, bh = bw / (w / h);
    const o: Obj = { id: `o${++uid}`, page: p.n, kind: 'img', x: 0, y: 0, w: 1, h: 1, rot: p.pdf.rotate || 0, img };
    setBox(p, o, { l: cxm * k - bw / 2, r: cxm * k + bw / 2, t: cym * k - bh / 2, b: cym * k + bh / 2 });
    pushUndo(); objs.set(o.id, o); setTool('select'); drawObjs(p); select(o.id);
    toast('Drag to move, use the corners to resize', 3000);
  } catch (e: any) { toast('Could not add image: ' + (e?.message ?? e), 5000); }
};

// ---------------- menu: pages + flatten ----------------
const menu = $('menu');
function closeMenu() { menu.hidden = true; }
$('tMenu').onclick = () => { menu.hidden = false; }; $('mClose').onclick = closeMenu; menu.onclick = e => { if (e.target === menu) closeMenu(); };
$('mFlat').onclick = () => { flatten = !flatten; $('mFlat').textContent = '🔒 Flatten: ' + (flatten ? 'on' : 'off'); $('mFlat').classList.toggle('primary', flatten); };
$('mRot').onclick = () => doPageOp('rotate'); $('mBlank').onclick = () => doPageOp('blank'); $('mDel').onclick = () => { if (confirm('Delete this page?')) doPageOp('delete'); };

async function doPageOp(op: 'delete' | 'rotate' | 'blank') {
  closeMenu(); if (!doc) return;
  if (encrypted) return toast('Page changes are not supported on password-protected PDFs', 5000);
  const i = currentPage();
  try {
    const nb = await pageOp(await getBytes(), op, i);
    const next = new Map<string, Obj>();
    for (const o of objs.values()) {
      if (op === 'delete') { if (o.page === i) continue; if (o.page > i) o.page--; }
      if (op === 'blank' && o.page > i) o.page++;
      if (o.kind === 'text' && o.orig) o.id = `${o.page}:${o.id.split(':')[1]}`;
      next.set(o.id, o);
    }
    objs = next; undoStack = []; sel = null; bytes = nb; file = null;
    await loadDoc(nb.slice()); await buildPages();
    const t = pages[Math.min(op === 'blank' ? i + 1 : i, pages.length - 1)]; if (t) pagesEl.scrollTop = t.el.offsetTop - 10;
    toast(op === 'delete' ? 'Page deleted' : op === 'rotate' ? 'Page rotated' : 'Blank page added');
  } catch (e: any) { toast('Failed: ' + (e?.message ?? e), 5000); }
}

// ---------------- flatten + save / share ----------------
async function flattenPages(src: Uint8Array, idx: number[]): Promise<Uint8Array> {
  const d: any = await pdfjs.getDocument({ data: src.slice(), ...DOC_OPTS }).promise;
  const out = await PDFDocument.load(src, { ignoreEncryption: true });
  for (const i of idx) {
    const pg = await d.getPage(i + 1);
    let sc = 2; const v1 = pg.getViewport({ scale: 1 }); if (v1.width * v1.height * sc * sc > 6_000_000) sc = Math.sqrt(6_000_000 / (v1.width * v1.height));
    const vp = pg.getViewport({ scale: sc });
    const cv = document.createElement('canvas'); cv.width = Math.floor(vp.width); cv.height = Math.floor(vp.height);
    await pg.render({ canvasContext: cv.getContext('2d')!, viewport: vp, canvas: cv }).promise;
    const jpg: Blob = await new Promise(r => cv.toBlob(b => r(b!), 'image/jpeg', 0.9));
    const img = await out.embedJpg(new Uint8Array(await jpg.arrayBuffer()));
    cv.width = cv.height = 0;
    const old = out.getPage(i), { width, height } = old.getSize(), rot = old.getRotation().angle;
    out.removePage(i);
    const np = out.insertPage(i, rot % 180 ? [height, width] : [width, height]);
    np.drawImage(img, { x: 0, y: 0, width: np.getWidth(), height: np.getHeight() });
  }
  try { await d.destroy(); } catch { /* ignore */ }
  return out.save();
}
const b64 = (u: Uint8Array) => { let s = ''; for (let i = 0; i < u.length; i += 0x8000) s += String.fromCharCode(...u.subarray(i, i + 0x8000)); return btoa(s); };

saveBtn.onclick = async () => {
  if (!doc) return;
  if (encrypted) return toast('Saving password-protected PDFs is not supported yet', 5000);
  saveBtn.disabled = true; toast('Preparing PDF…', 60000);
  try {
    const list = [...objs.values()];
    const res = await exportPdf(await getBytes(), list, imgs);
    let out = res.bytes;
    if (flatten && list.length) { const idx = [...new Set(list.map(o => o.page))].sort((a, b) => a - b); out = await flattenPages(out, idx); }
    const name = fileName.replace(/\.pdf$/i, '') + '-edited.pdf';
    $('toast').hidden = true;
    if (res.warnings) toast(`${res.warnings} character(s) not supported by the PDF font were replaced with "?"`, 5000);
    if (Capacitor.isNativePlatform()) {
      await Filesystem.writeFile({ path: name, data: b64(out), directory: Directory.Cache });
      const { uri } = await Filesystem.getUri({ path: name, directory: Directory.Cache });
      await Share.share({ title: name, url: uri, dialogTitle: 'Share edited PDF' });
    } else {
      const f = new File([out as BlobPart], name, { type: 'application/pdf' });
      if ((navigator as any).canShare?.({ files: [f] })) await navigator.share({ files: [f], title: name });
      else { const a = document.createElement('a'); a.href = URL.createObjectURL(f); a.download = name; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 10000); }
    }
  } catch (e: any) {
    $('toast').hidden = true;
    if (e?.name !== 'AbortError' && !/cancel/i.test(String(e?.message))) toast('Save failed: ' + (e?.message ?? e), 6000);
  } finally { saveBtn.disabled = false; }
};

pagesEl.className = 'mode-select';
(window as any).__t = { get objs() { return objs; }, get pages() { return pages; }, setTool, select };
if ('serviceWorker' in navigator && location.protocol.startsWith('http')) navigator.serviceWorker.register('sw.js').catch(() => {});
