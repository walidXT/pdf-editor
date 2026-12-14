import './style.css';
import * as pdfjs from 'pdfjs-dist';
import workerUrl from 'pdfjs-dist/build/pdf.worker.min.mjs?url';
import { Capacitor } from '@capacitor/core';
import { Filesystem, Directory } from '@capacitor/filesystem';
import { Share } from '@capacitor/share';
import { PDFDocument } from 'pdf-lib';
import { exportPdf, type Edit, type Family } from './export';

pdfjs.GlobalWorkerOptions.workerSrc = workerUrl;

type RGB = [number, number, number]; // 0..1
interface Item { id: string; str: string; x: number; y: number; w: number; size: number; ang: number; family: Family; bold: boolean }
interface PageState { n: number; pdf: pdfjs.PDFPageProxy; vp: pdfjs.PageViewport; scale: number; el: HTMLDivElement; canvas: HTMLCanvasElement; layer: HTMLDivElement; items: Item[]; rendered: boolean; rotation: number }

const $ = <T extends HTMLElement>(id: string) => document.getElementById(id) as T;
const pagesEl = $('pages'), nameEl = $('name'), saveBtn = $<HTMLButtonElement>('save'), tools = $('tools');
const sheet = $('sheet'), txt = $<HTMLTextAreaElement>('txt'), sizeIn = $<HTMLInputElement>('size'), colorIn = $<HTMLInputElement>('color'),
  fontIn = $<HTMLSelectElement>('font'), boldIn = $<HTMLInputElement>('bold');

let doc: pdfjs.PDFDocumentProxy | null = null;
let srcBytes: Uint8Array | null = null;
let fileName = 'document.pdf';
let pages: PageState[] = [];
let edits = new Map<string, Edit>();
let undoStack: string[] = [];
let mode: 'edit' | 'add' = 'edit';
let io: IntersectionObserver | null = null;
let lastWidth = 0;
let extraId = 0;

const toHex = (c: RGB) => '#' + c.map(v => Math.round(v * 255).toString(16).padStart(2, '0')).join('');
const fromHex = (h: string): RGB => [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16) / 255) as RGB;
const css = (c: RGB) => `rgb(${c.map(v => Math.round(v * 255)).join(',')})`;
const FONT_CSS: Record<Family, string> = { sans: 'Helvetica, Arial, sans-serif', serif: '"Times New Roman", Times, serif', mono: '"Courier New", Courier, monospace' };

function toast(msg: string, ms = 3000) {
  const t = $('toast'); t.textContent = msg; t.hidden = false;
  clearTimeout((toast as any)._t); (toast as any)._t = setTimeout(() => (t.hidden = true), ms);
}

// ---------- undo ----------
const snapshot = () => JSON.stringify([...edits.entries()]);
function pushUndo() { undoStack.push(snapshot()); if (undoStack.length > 100) undoStack.shift(); }
function undo() {
  const s = undoStack.pop(); if (!s) return toast('Nothing to undo');
  edits = new Map(JSON.parse(s)); pages.forEach(drawOverlay); updateButtons();
}
function updateButtons() { saveBtn.disabled = !doc; }

// ---------- open ----------
const fileIn = $<HTMLInputElement>('file');
$('open').onclick = $('open2').onclick = () => fileIn.click();
fileIn.onchange = async () => {
  const f = fileIn.files?.[0]; fileIn.value = '';
  if (!f) return;
  try { await openPdf(new Uint8Array(await f.arrayBuffer()), f.name); }
  catch (e: any) { toast('Could not open PDF: ' + (e?.message ?? e), 5000); }
};

async function openPdf(bytes: Uint8Array, name: string) {
  const task = pdfjs.getDocument({ data: bytes.slice() });
  task.onPassword = (cb: (p: string) => void, reason: number) => {
    const p = prompt(reason === 2 ? 'Wrong password. Try again:' : 'This PDF is password protected. Enter password:');
    if (p == null) { task.destroy(); return; }
    cb(p);
  };
  const d = await task.promise;
  try { await (doc as any)?.destroy?.(); } catch { /* ignore */ }
  doc = d; srcBytes = bytes; fileName = name; edits = new Map(); undoStack = [];
  nameEl.textContent = name; tools.hidden = false; updateButtons();
  await buildPages();
}

// ---------- layout / render ----------
async function buildPages() {
  if (!doc) return;
  io?.disconnect();
  pagesEl.innerHTML = '';
  pages = [];
  lastWidth = pagesEl.clientWidth;
  const targetW = Math.min(lastWidth - 20, 900);
  io = new IntersectionObserver(es => es.forEach(e => {
    if (e.isIntersecting) { const p = pages[Number((e.target as HTMLElement).dataset.n)]; if (p && !p.rendered) renderPage(p); }
  }), { root: pagesEl, rootMargin: '800px 0px' });
  for (let i = 0; i < doc.numPages; i++) {
    const pdf = await doc.getPage(i + 1);
    const base = pdf.getViewport({ scale: 1 });
    const scale = targetW / base.width;
    const vp = pdf.getViewport({ scale });
    const el = document.createElement('div'); el.className = 'page'; el.dataset.n = String(i);
    el.style.width = vp.width + 'px'; el.style.height = vp.height + 'px';
    const canvas = document.createElement('canvas');
    const layer = document.createElement('div'); layer.style.cssText = 'position:absolute;inset:0';
    el.append(canvas, layer);
    pagesEl.append(el);
    const ps: PageState = { n: i, pdf, vp, scale, el, canvas, layer, items: [], rendered: false, rotation: pdf.rotate || 0 };
    pages.push(ps);
    el.addEventListener('click', ev => { if (mode === 'add') addTextAt(ps, ev as MouseEvent); });
    io.observe(el);
  }
}

async function renderPage(p: PageState) {
  p.rendered = true;
  const dpr = Math.min(window.devicePixelRatio || 1, 2.5);
  const vp = p.pdf.getViewport({ scale: p.scale * dpr });
  p.canvas.width = Math.floor(vp.width); p.canvas.height = Math.floor(vp.height);
  await p.pdf.render({ canvasContext: p.canvas.getContext('2d', { willReadFrequently: true })!, viewport: vp, canvas: p.canvas } as any).promise;
  const tc = await p.pdf.getTextContent();
  const items: Item[] = [];
  tc.items.forEach((it: any, idx: number) => {
    if (!it.str || !it.str.trim()) return;
    const [a, b, , d, e, f] = it.transform as number[];
    const size = Math.hypot(a, b) || Math.abs(d); if (!size) return;
    const st = (tc.styles as any)[it.fontName] ?? {};
    const fam = String(st.fontFamily || '');
    let bold = false;
    try { if (p.pdf.commonObjs.has(it.fontName)) bold = /bold|black|heavy|semibold/i.test(p.pdf.commonObjs.get(it.fontName)?.name ?? ''); } catch { /* ignore */ }
    items.push({ id: `${p.n}:${idx}`, str: it.str, x: e, y: f, w: it.width, size, ang: Math.atan2(b, a),
      family: /mono/i.test(fam) ? 'mono' : /(^|[^-])serif/i.test(fam) && !/sans/i.test(fam) ? 'serif' : 'sans', bold });
  });
  p.items = items;
  drawOverlay(p);
}

// geometry helpers: PDF user space -> css px on the page element
function cssPoint(p: PageState, x: number, y: number): [number, number] { const r = p.vp.convertToViewportPoint(x, y); return [r[0], r[1]]; }
function cssAngle(p: PageState, userAng: number) {
  const [x0, y0] = cssPoint(p, 0, 0), [x1, y1] = cssPoint(p, Math.cos(userAng), Math.sin(userAng));
  return Math.atan2(y1 - y0, x1 - x0);
}

function boxFor(p: PageState, x: number, y: number, w: number, size: number, ang: number, text?: string, e?: Edit, hit?: boolean) {
  const div = document.createElement('div');
  div.className = 'hit';
  const [cx, cy] = cssPoint(p, x, y);
  const s = p.scale;
  const top = 0.85 * size * s;
  div.style.left = cx + 'px'; div.style.top = cy + 'px';
  div.style.width = Math.max(w * s, 8) + 'px'; div.style.height = 1.07 * size * s + 'px';
  div.style.transformOrigin = '0 0';
  div.style.transform = `rotate(${cssAngle(p, ang)}rad) translateY(${-top}px)`;
  div.style.fontSize = size * s + 'px';
  div.style.lineHeight = 1.07 * size * s + 'px';
  if (e && hit) { /* nothing */ }
  void text;
  return div;
}

function drawOverlay(p: PageState) {
  p.layer.innerHTML = '';
  for (const it of p.items) {
    const e = edits.get(it.id);
    const div = boxFor(p, it.x, it.y, it.w, it.size, it.ang);
    if (e) applyEditStyle(div, e, p);
    div.onclick = ev => { ev.stopPropagation(); openSheet(p, it, e); };
    p.layer.append(div);
  }
  for (const e of edits.values()) {
    if (e.page !== p.n || !e.added) continue;
    const div = boxFor(p, e.x, e.y, e.w, e.size, e.ang);
    div.classList.add('added'); applyEditStyle(div, e, p);
    div.onclick = ev => { ev.stopPropagation(); openSheet(p, null, e); };
    p.layer.append(div);
  }
}

function applyEditStyle(div: HTMLElement, e: Edit, p: PageState) {
  void p;
  div.classList.toggle('edited', !e.added);
  div.style.background = e.cover ? css(e.bg) : 'transparent';
  div.style.color = css(e.color);
  div.style.fontFamily = FONT_CSS[e.family];
  div.style.fontWeight = e.bold ? '700' : '400';
  div.textContent = e.text;
}

// sample background / text colour from the rendered canvas inside a text box
function sampleColors(p: PageState, it: Item): { bg: RGB; fg: RGB } {
  const k = p.canvas.width / p.vp.width;
  const corners = [[0, -0.22 * it.size], [it.w, -0.22 * it.size], [0, 0.85 * it.size], [it.w, 0.85 * it.size]].map(([dx, dy]) => {
    const c = Math.cos(it.ang), s = Math.sin(it.ang);
    const [cx, cy] = cssPoint(p, it.x + dx * c - dy * s, it.y + dx * s + dy * c); return [cx * k, cy * k];
  });
  const x0 = Math.max(0, Math.floor(Math.min(...corners.map(c => c[0])))), x1 = Math.min(p.canvas.width, Math.ceil(Math.max(...corners.map(c => c[0]))));
  const y0 = Math.max(0, Math.floor(Math.min(...corners.map(c => c[1])))), y1 = Math.min(p.canvas.height, Math.ceil(Math.max(...corners.map(c => c[1]))));
  const w = x1 - x0, h = y1 - y0;
  if (w < 1 || h < 1) return { bg: [1, 1, 1], fg: [0, 0, 0] };
  const data = p.canvas.getContext('2d')!.getImageData(x0, y0, w, h).data;
  const hist = new Map<number, number>();
  for (let i = 0; i < data.length; i += 4) { const key = ((data[i] >> 4) << 8) | ((data[i + 1] >> 4) << 4) | (data[i + 2] >> 4); hist.set(key, (hist.get(key) ?? 0) + 1); }
  let bestK = 0, bestN = -1; hist.forEach((n, key) => { if (n > bestN) { bestN = n; bestK = key; } });
  const bg: [number, number, number] = [((bestK >> 8) & 15) * 17, ((bestK >> 4) & 15) * 17, (bestK & 15) * 17];
  // text colour: the most "different" pixel colour group
  const fgHist = new Map<number, number>();
  for (let i = 0; i < data.length; i += 4) {
    const dist = Math.abs(data[i] - bg[0]) + Math.abs(data[i + 1] - bg[1]) + Math.abs(data[i + 2] - bg[2]);
    if (dist > 240) { const key = ((data[i] >> 5) << 6) | ((data[i + 1] >> 5) << 3) | (data[i + 2] >> 5); fgHist.set(key, (fgHist.get(key) ?? 0) + 1); }
  }
  let fgK = -1, fgN = 0; fgHist.forEach((n, key) => { if (n > fgN) { fgN = n; fgK = key; } });
  const fg: RGB = fgK < 0 ? [0, 0, 0] : [((fgK >> 6) & 7) * 36 / 255, ((fgK >> 3) & 7) * 36 / 255, (fgK & 7) * 36 / 255];
  return { bg: bg.map(v => v / 255) as RGB, fg };
}

// ---------- edit sheet ----------
let current: { p: PageState; it: Item | null; e?: Edit; at?: { x: number; y: number } } | null = null;

function openSheet(p: PageState, it: Item | null, e: Edit | undefined, at?: { x: number; y: number }) {
  current = { p, it, e, at };
  const isNew = !it && !e;
  $('sheetTitle').textContent = isNew ? 'Add text' : it ? 'Edit text' : 'Edit added text';
  txt.value = e?.text ?? it?.str ?? '';
  sizeIn.value = String(+(e?.size ?? it?.size ?? medianSize(p)).toFixed(1));
  colorIn.value = toHex(e?.color ?? (it ? sampleColors(p, it).fg : [0, 0, 0]));
  fontIn.value = e?.family ?? it?.family ?? 'sans';
  boldIn.checked = e?.bold ?? it?.bold ?? false;
  ($('del') as HTMLButtonElement).textContent = it ? 'Erase' : 'Delete';
  ($('del') as HTMLButtonElement).hidden = isNew;
  sheet.hidden = false; txt.focus(); txt.select();
}
const medianSize = (p: PageState) => { const s = p.items.map(i => i.size).sort((a, b) => a - b); return s.length ? s[s.length >> 1] : 12; };
const closeSheet = () => { sheet.hidden = true; current = null; };
$('cancel').onclick = closeSheet;
sheet.onclick = ev => { if (ev.target === sheet) closeSheet(); };

function commit(text: string) {
  if (!current) return;
  const { p, it, e: old, at } = current;
  const size = Math.max(1, parseFloat(sizeIn.value) || 12);
  const base = { text, size, color: fromHex(colorIn.value), family: fontIn.value as Family, bold: boldIn.checked };
  pushUndo();
  if (it) {
    const { bg } = sampleColors(p, it);
    const same = text === it.str && base.size === +it.size.toFixed(1) && !old;
    if (same) { undoStack.pop(); closeSheet(); return; }
    edits.set(it.id, { id: it.id, page: p.n, ...base, x: it.x, y: it.y, w: it.w, ang: it.ang, origText: it.str,
      cover: { x: it.x, y: it.y, w: it.w, size: it.size }, bg: old?.bg ?? bg });
  } else if (old) {
    if (!text) edits.delete(old.id); else edits.set(old.id, { ...old, ...base, w: Math.max(old.w, 1) });
  } else if (at && text) {
    const id = `add:${++extraId}`;
    edits.set(id, { id, page: p.n, ...base, x: at.x, y: at.y, w: text.length * size * 0.55, ang: p.rotation * Math.PI / 180, bg: [1, 1, 1], added: true });
  }
  closeSheet(); drawOverlay(p); updateButtons();
}
$('ok').onclick = () => commit(txt.value);
$('del').onclick = () => { if (current?.it) commit(''); else if (current?.e) commit(''); };

function addTextAt(p: PageState, ev: MouseEvent) {
  const r = p.el.getBoundingClientRect();
  const [x, y] = p.vp.convertToPdfPoint(ev.clientX - r.left, ev.clientY - r.top + medianSize(p) * p.scale * 0.35);
  openSheet(p, null, undefined, { x, y });
}

// ---------- tools ----------
function setMode(m: 'edit' | 'add') {
  mode = m; pagesEl.className = 'mode-' + m;
  $('tEdit').classList.toggle('on', m === 'edit'); $('tAdd').classList.toggle('on', m === 'add');
  if (m === 'add') toast('Tap anywhere on the page to type new text');
}
$('tEdit').onclick = () => setMode('edit'); $('tAdd').onclick = () => setMode('add'); $('tUndo').onclick = undo;
pagesEl.className = 'mode-edit';

// ---------- flatten (truly removes the old text) ----------
let flatten = false;
$('tFlat').onclick = () => {
  flatten = !flatten; $('tFlat').classList.toggle('on', flatten); $('tFlat').textContent = '🔒 Flatten: ' + (flatten ? 'on' : 'off');
  toast(flatten ? 'Edited pages are saved as images so the original text is permanently gone (no longer searchable).' : 'Flatten off: original text stays hidden underneath your edits and can still be found by search/copy.', 5000);
};
async function flattenPages(bytes: Uint8Array, pageIdx: number[]): Promise<Uint8Array> {
  const d = await pdfjs.getDocument({ data: bytes.slice() }).promise;
  const out = await PDFDocument.load(bytes, { ignoreEncryption: true });
  for (const i of pageIdx) {
    const pg = await d.getPage(i + 1);
    const vp = pg.getViewport({ scale: 2.5 });
    const cv = document.createElement('canvas'); cv.width = Math.floor(vp.width); cv.height = Math.floor(vp.height);
    await pg.render({ canvasContext: cv.getContext('2d')!, viewport: vp, canvas: cv } as any).promise;
    const jpg = await new Promise<Blob>(r => cv.toBlob(b => r(b!), 'image/jpeg', 0.92));
    const img = await out.embedJpg(new Uint8Array(await jpg.arrayBuffer()));
    const old = out.getPage(i), { width, height } = old.getSize();
    const rot = old.getRotation().angle;
    out.removePage(i);
    const np = out.insertPage(i, rot % 180 ? [height, width] : [width, height]);
    np.drawImage(img, { x: 0, y: 0, width: np.getWidth(), height: np.getHeight() });
  }
  try { await (d as any).destroy?.(); } catch { /* ignore */ }
  return out.save();
}

// ---------- save / share ----------
const b64 = (u: Uint8Array) => { let s = ''; for (let i = 0; i < u.length; i += 0x8000) s += String.fromCharCode(...u.subarray(i, i + 0x8000)); return btoa(s); };

saveBtn.onclick = async () => {
  if (!srcBytes) return;
  saveBtn.disabled = true;
  try {
    let { bytes, warnings } = await exportPdf(srcBytes, [...edits.values()]);
    if (flatten) {
      const idx = [...new Set([...edits.values()].filter(e => e.cover || !e.added).map(e => e.page))].sort((a, b) => a - b);
      if (idx.length) bytes = await flattenPages(bytes, idx);
    }
    const out = fileName.replace(/\.pdf$/i, '') + '-edited.pdf';
    if (warnings) toast(`${warnings} character(s) not supported by the PDF font were replaced with "?"`, 5000);
    if (Capacitor.isNativePlatform()) {
      await Filesystem.writeFile({ path: out, data: b64(bytes), directory: Directory.Cache });
      const { uri } = await Filesystem.getUri({ path: out, directory: Directory.Cache });
      await Share.share({ title: out, url: uri, dialogTitle: 'Share edited PDF' });
    } else {
      const file = new File([bytes as BlobPart], out, { type: 'application/pdf' });
      if ((navigator as any).canShare?.({ files: [file] })) { await navigator.share({ files: [file], title: out }); }
      else { const a = document.createElement('a'); a.href = URL.createObjectURL(file); a.download = out; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 10000); }
    }
  } catch (e: any) {
    if (e?.name !== 'AbortError' && !/cancel/i.test(String(e?.message))) toast('Save failed: ' + (e?.message ?? e), 6000);
  } finally { updateButtons(); }
};

let rt: number;
window.addEventListener('resize', () => { clearTimeout(rt); rt = window.setTimeout(() => { if (doc && Math.abs(pagesEl.clientWidth - lastWidth) > 40) buildPages(); }, 300); });

// test hook (used by automated checks)
(window as any).__openPdf = openPdf;
if ('serviceWorker' in navigator && location.protocol.startsWith('http')) navigator.serviceWorker.register('sw.js').catch(() => {});
