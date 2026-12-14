import { PDFDocument, StandardFonts, rgb, degrees, type PDFFont } from 'pdf-lib';

export type Family = 'sans' | 'serif' | 'mono';
export interface Edit {
  id: string; page: number; text: string; x: number; y: number; w: number; size: number; ang: number;
  color: [number, number, number]; bg: [number, number, number]; family: Family; bold: boolean;
  cover?: { x: number; y: number; w: number; size: number }; origText?: string; added?: boolean;
}

const FONTS: Record<Family, [StandardFonts, StandardFonts]> = {
  sans: [StandardFonts.Helvetica, StandardFonts.HelveticaBold],
  serif: [StandardFonts.TimesRoman, StandardFonts.TimesRomanBold],
  mono: [StandardFonts.Courier, StandardFonts.CourierBold],
};

export async function exportPdf(src: Uint8Array, edits: Edit[]): Promise<{ bytes: Uint8Array; warnings: number }> {
  const doc = await PDFDocument.load(src, { ignoreEncryption: true });
  const cache = new Map<string, PDFFont>();
  const font = async (f: Family, bold: boolean) => {
    const k = f + bold; let v = cache.get(k);
    if (!v) { v = await doc.embedFont(FONTS[f][bold ? 1 : 0]); cache.set(k, v); } return v;
  };
  let warnings = 0;
  for (const e of edits) {
    const page = doc.getPage(e.page);
    const c = Math.cos(e.ang), s = Math.sin(e.ang);
    const at = (dx: number, dy: number) => ({ x: e.x + dx * c - dy * s, y: e.y + dx * s + dy * c });
    if (e.cover) {
      // wipe the original text with the sampled background colour
      const o = at(-0.6, -0.24 * e.cover.size);
      page.drawRectangle({ x: o.x, y: o.y, width: e.cover.w + 1.2, height: e.cover.size * 1.1, rotate: degrees(e.ang * 180 / Math.PI),
        color: rgb(...e.bg), borderWidth: 0 });
    }
    if (!e.text) continue;
    const f = await font(e.family, e.bold);
    const ok = new Set(f.getCharacterSet());
    const lines = e.text.split('\n').map(l => [...l].map(ch => { if (ok.has(ch.codePointAt(0)!)) return ch; warnings++; return '?'; }).join(''));
    lines.forEach((line, i) => {
      const p = at(0, -i * e.size * 1.15);
      page.drawText(line, { x: p.x, y: p.y, size: e.size, font: f, color: rgb(...e.color), rotate: degrees(e.ang * 180 / Math.PI) });
    });
  }
  return { bytes: await doc.save(), warnings };
}
