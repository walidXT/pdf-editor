// copies pdf.js data files (fonts, cmaps, wasm decoders) so rendering is identical on every Android WebView
import { cpSync, mkdirSync, rmSync } from 'node:fs';
const src = 'node_modules/pdfjs-dist', dst = 'public/pdfjs';
rmSync(dst, { recursive: true, force: true }); mkdirSync(dst, { recursive: true });
for (const d of ['cmaps', 'standard_fonts', 'wasm', 'iccs']) cpSync(`${src}/${d}`, `${dst}/${d}`, { recursive: true });
