import { PDFDocument, StandardFonts, rgb, degrees, BlendMode, LineCapStyle, type PDFFont, type PDFPage } from 'pdf-lib';
import type { Obj, Family, ImgData, RGB } from './types';

const FONTS: Record<Family, [StandardFonts, StandardFonts]> = {
  sans: [StandardFonts.Helvetica, StandardFonts.HelveticaBold],
  serif: [StandardFonts.TimesRoman, StandardFonts.TimesRomanBold],
  mono: [StandardFonts.Courier, StandardFonts.CourierBold],
};
const col = (c: RGB) => rgb(c[0], c[1], c[2]);

export async function exportPdf(src: Uint8Array, objs: Obj[], images: Map<string, ImgData>): Promise<{ bytes: Uint8Array; warnings: number }> {
  const doc = await PDFDocument.load(src, { ignoreEncryption: true });
  const fonts = new Map<string, PDFFont>();
  const font = async (f: Family, bold: boolean) => { const k = f + bold; let v = fonts.get(k); if (!v) { v = await doc.embedFont(FONTS[f][bold ? 1 : 0]); fonts.set(k, v); } return v; };
  const imgs = new Map<string, Awaited<ReturnType<PDFDocument['embedPng']>>>();
  let warnings = 0;

  for (const o of objs) {
    if (o.page < 0 || o.page >= doc.getPageCount()) continue;
    const page: PDFPage = doc.getPage(o.page);
    switch (o.kind) {
      case 'text': {
        const deg = degrees(o.ang * 180 / Math.PI), c = Math.cos(o.ang), s = Math.sin(o.ang);
        const at = (dx: number, dy: number) => ({ x: o.x + dx * c - dy * s, y: o.y + dx * s + dy * c });
        if (o.cover && o.bg) {
          const p = at(-0.6, -0.24 * o.cover.size);
          page.drawRectangle({ x: p.x, y: p.y, width: o.cover.w + 1.2, height: o.cover.size * 1.1, rotate: deg, color: col(o.bg), borderWidth: 0 });
        }
        if (!o.text) break;
        const f = await font(o.family, o.bold), ok = new Set(f.getCharacterSet());
        o.text.split('\n').forEach((line, i) => {
          const safe = [...line].map(ch => { if (ok.has(ch.codePointAt(0)!)) return ch; warnings++; return '?'; }).join('');
          const p = at(0, -i * o.size * 1.15);
          page.drawText(safe, { x: p.x, y: p.y, size: o.size, font: f, color: col(o.color), rotate: deg });
        });
        break;
      }
      case 'rect': case 'ell': {
        const x = Math.min(o.x1, o.x2), y = Math.min(o.y1, o.y2), w = Math.abs(o.x2 - o.x1), h = Math.abs(o.y2 - o.y1);
        const common = { color: o.fill ? col(o.fill) : undefined, borderColor: o.stroke ? col(o.stroke) : undefined, borderWidth: o.stroke ? o.sw : 0, blendMode: o.mul ? BlendMode.Multiply : undefined };
        if (o.kind === 'rect') page.drawRectangle({ x, y, width: w, height: h, ...common });
        else page.drawEllipse({ x: x + w / 2, y: y + h / 2, xScale: w / 2, yScale: h / 2, ...common });
        break;
      }
      case 'line': {
        const opt = { thickness: o.sw, color: col(o.color), lineCap: LineCapStyle.Round };
        page.drawLine({ start: { x: o.x1, y: o.y1 }, end: { x: o.x2, y: o.y2 }, ...opt });
        if (o.arrow) {
          const a = Math.atan2(o.y2 - o.y1, o.x2 - o.x1), L = Math.max(o.sw * 4, 10);
          for (const d of [0.45, -0.45]) page.drawLine({ start: { x: o.x2, y: o.y2 }, end: { x: o.x2 - L * Math.cos(a - d), y: o.y2 - L * Math.sin(a - d) }, ...opt });
        }
        break;
      }
      case 'ink': {
        const opt = { thickness: o.sw, color: col(o.color), lineCap: LineCapStyle.Round };
        const p = o.pts;
        if (p.length === 2) page.drawCircle({ x: p[0], y: p[1], size: o.sw / 2, color: col(o.color) });
        for (let i = 2; i < p.length; i += 2) page.drawLine({ start: { x: p[i - 2], y: p[i - 1] }, end: { x: p[i], y: p[i + 1] }, ...opt });
        break;
      }
      case 'img': {
        const d = images.get(o.img); if (!d) break;
        let e = imgs.get(o.img);
        if (!e) { e = d.mime === 'image/png' ? await doc.embedPng(d.bytes) : await doc.embedJpg(d.bytes); imgs.set(o.img, e); }
        page.drawImage(e, { x: o.x, y: o.y, width: o.w, height: o.h, rotate: degrees(o.rot) });
        break;
      }
    }
  }
  return { bytes: await doc.save(), warnings };
}

export async function pageOp(src: Uint8Array, op: 'delete' | 'rotate' | 'blank', i: number): Promise<Uint8Array> {
  const doc = await PDFDocument.load(src, { ignoreEncryption: true });
  if (op === 'delete') { if (doc.getPageCount() < 2) throw new Error('A PDF needs at least one page'); doc.removePage(i); }
  else if (op === 'rotate') { const p = doc.getPage(i); p.setRotation(degrees((p.getRotation().angle + 90) % 360)); }
  else { const { width, height } = doc.getPage(i).getSize(); doc.insertPage(i + 1, [width, height]); }
  return doc.save();
}
