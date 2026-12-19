// Thin web-platform bridge: lets the Kotlin app use pdf.js (render/read) and pdf-lib (write). All logic lives in Kotlin.
(function () {
  const docs = new Map(); let nextId = 1, pdfjs = null;
  const base = document.baseURI;
  const lib = async () => {
    if (!pdfjs) { pdfjs = await import(new URL('lib/pdf.min.mjs', base).href); pdfjs.GlobalWorkerOptions.workerSrc = new URL('lib/pdf.worker.min.mjs', base).href; }
    return pdfjs;
  };
  const b64ToBytes = s => { const bin = atob(s); const u = new Uint8Array(bin.length); for (let i = 0; i < bin.length; i++) u[i] = bin.charCodeAt(i); return u; };
  const bytesToB64 = u => { let s = ''; for (let i = 0; i < u.length; i += 0x8000) s += String.fromCharCode.apply(null, u.subarray(i, i + 0x8000)); return btoa(s); };
  const docOpts = () => ({ cMapUrl: new URL('lib/cmaps/', base).href, cMapPacked: true, standardFontDataUrl: new URL('lib/standard_fonts/', base).href, isEvalSupported: false });
  const get = id => { const d = docs.get(id); if (!d) throw new Error('Document closed'); return d; };

  async function flattenPages(bytes, idx) {
    const p = await lib(); const { PDFDocument } = PDFLib;
    const src = await p.getDocument({ data: bytes.slice(), ...docOpts() }).promise;
    const out = await PDFDocument.load(bytes, { ignoreEncryption: true });
    for (const i of idx) {
      const pg = await src.getPage(i + 1); const v1 = pg.getViewport({ scale: 1 });
      let sc = 2; if (v1.width * v1.height * sc * sc > 6e6) sc = Math.sqrt(6e6 / (v1.width * v1.height));
      const vp = pg.getViewport({ scale: sc }); const cv = document.createElement('canvas'); cv.width = Math.floor(vp.width); cv.height = Math.floor(vp.height);
      await pg.render({ canvasContext: cv.getContext('2d'), viewport: vp }).promise;
      const blob = await new Promise(r => cv.toBlob(r, 'image/jpeg', 0.9)); const img = await out.embedJpg(new Uint8Array(await blob.arrayBuffer()));
      cv.width = cv.height = 0; out.removePage(i); const np = out.insertPage(i, [v1.width, v1.height]); np.drawImage(img, { x: 0, y: 0, width: v1.width, height: v1.height });
    }
    try { await src.destroy(); } catch (e) {}
    return out.save();
  }

  // pdf-lib cannot decrypt, so an encrypted file is turned into an unprotected copy whose pages are pictures (cached per document).
  async function plainBytes(d) {
    if (!d.enc) return d.bytes;
    if (d.plain) return d.plain;
    const { PDFDocument } = PDFLib; const out = await PDFDocument.create();
    for (let i = 1; i <= d.pdf.numPages; i++) {
      const pg = await d.pdf.getPage(i); const v1 = pg.getViewport({ scale: 1 });
      let sc = 2; if (v1.width * v1.height * sc * sc > 5e6) sc = Math.sqrt(5e6 / (v1.width * v1.height));
      const vp = pg.getViewport({ scale: sc }); const cv = document.createElement('canvas'); cv.width = Math.floor(vp.width); cv.height = Math.floor(vp.height);
      const ctx = cv.getContext('2d'); ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, cv.width, cv.height);
      await pg.render({ canvasContext: ctx, viewport: vp }).promise;
      const blob = await new Promise(r => cv.toBlob(r, 'image/jpeg', 0.9)); const img = await out.embedJpg(new Uint8Array(await blob.arrayBuffer())); cv.width = cv.height = 0;
      out.addPage([v1.width, v1.height]).drawImage(img, { x: 0, y: 0, width: v1.width, height: v1.height });
    }
    d.plain = await out.save(); return d.plain;
  }

  window.PdfBridge = {
    async open(b64, pw) {
      const p = await lib(); const bytes = b64ToBytes(b64);
      let pdf;
      try { pdf = await p.getDocument({ data: bytes.slice(), password: pw || undefined, ...docOpts() }).promise; }
      catch (e) { if (e && e.name === 'PasswordException') return JSON.stringify({ password: true, wrong: e.code === 2 }); throw e; }
      const tail = new TextDecoder('latin1').decode(bytes.subarray(Math.max(0, bytes.length - 4096))); const enc = !!pw || /\/Encrypt\b/.test(tail);
      const id = nextId++; docs.set(id, { pdf, bytes, enc, plain: null }); return JSON.stringify({ id, count: pdf.numPages, enc });
    },
    async pageInfo(id, i) {
      const pg = await get(id).pdf.getPage(i + 1); const vp = pg.getViewport({ scale: 1 }); const v = pg.view;
      return JSON.stringify({ w: vp.width, h: vp.height, rot: pg.rotate || 0, bx: v[0], by: v[1], rw: v[2] - v[0], rh: v[3] - v[1] });
    },
    async render(id, i, px) {
      const pg = await get(id).pdf.getPage(i + 1); const v1 = pg.getViewport({ scale: 1 }); const vp = pg.getViewport({ scale: px / v1.width });
      const cv = document.createElement('canvas'); cv.width = Math.max(1, Math.floor(vp.width)); cv.height = Math.max(1, Math.floor(vp.height));
      const ctx = cv.getContext('2d'); ctx.fillStyle = '#fff'; ctx.fillRect(0, 0, cv.width, cv.height);
      await pg.render({ canvasContext: ctx, viewport: vp }).promise;
      const url = cv.toDataURL('image/jpeg', 0.94); cv.width = cv.height = 0; return url.substring(url.indexOf(',') + 1);
    },
    async textRuns(id, i) {
      const p = await lib(); const pg = await get(id).pdf.getPage(i + 1); const vp = pg.getViewport({ scale: 1 }); const tc = await pg.getTextContent(); const out = [];
      for (const it of tc.items) {
        if (!it.str || !it.str.trim()) continue;
        const m = p.Util.transform(vp.transform, it.transform); const size = Math.hypot(m[0], m[1]); if (!size) continue;
        if (Math.abs(Math.atan2(m[1], m[0])) > 0.05) continue;           // only horizontal text is editable
        const fam = String((tc.styles[it.fontName] || {}).fontFamily || ''); let bold = false, italic = false;
        try { if (pg.commonObjs.has(it.fontName)) { const nm = (pg.commonObjs.get(it.fontName) || {}).name || ''; bold = /bold|black|heavy|semibold/i.test(nm); italic = /italic|oblique/i.test(nm); } } catch (e) {}
        out.push({ t: it.str, x: m[4], y: m[5], w: it.width, s: size, f: /mono/i.test(fam) ? 2 : (/serif/i.test(fam) && !/sans/i.test(fam)) ? 1 : 0, b: bold ? 1 : 0, i: italic ? 1 : 0 });
      }
      return JSON.stringify(out);
    },
    async formFields(id, i) {
      const d = get(id); if (d.enc) return '[]';
      const pg = await d.pdf.getPage(i + 1); const out = [];
      for (const a of await pg.getAnnotations()) {
        if (a.subtype !== 'Widget' || a.readOnly || !a.fieldName || !a.rect) continue;
        let k = -1, v = '', o = [];
        if (a.fieldType === 'Tx') { k = 0; v = Array.isArray(a.fieldValue) ? a.fieldValue.join('\n') : (a.fieldValue || ''); }
        else if (a.fieldType === 'Btn' && a.checkBox) { k = 1; v = a.fieldValue && a.fieldValue !== 'Off' ? 'true' : 'false'; }
        else if (a.fieldType === 'Ch') { k = 2; o = (a.options || []).map(x => x.displayValue ?? x.exportValue ?? String(x)); const fv = Array.isArray(a.fieldValue) ? a.fieldValue[0] : a.fieldValue; const m = (a.options || []).find(x => x.exportValue === fv); v = m ? (m.displayValue ?? m.exportValue) : (fv || ''); }
        if (k < 0) continue;
        out.push({ n: a.fieldName, k, v: String(v), o, m: !!a.multiLine, r: a.rect });
      }
      return JSON.stringify(out);
    },
    async bytes(id) { return bytesToB64(get(id).bytes); },
    async applyOverlay(id, overlayB64, pagesJson, matricesJson, flattenJson, formJson) {
      const { PDFDocument, degrees } = PDFLib; const d = get(id);
      const out = await PDFDocument.load(await plainBytes(d), { ignoreEncryption: true });
      const idx = JSON.parse(pagesJson), mats = d.enc ? idx.map(() => [1, 0, 0, 1, 0, 0]) : JSON.parse(matricesJson);
      if (overlayB64 && idx.length) {
        const ov = await PDFDocument.load(b64ToBytes(overlayB64));
        const emb = await out.embedPdf(ov, idx.map((_, k) => k));
        idx.forEach((pi, k) => { const m = mats[k]; out.getPage(pi).drawPage(emb[k], { x: m[4], y: m[5], rotate: degrees(Math.atan2(m[1], m[0]) * 180 / Math.PI) }); });
      }
      const form = JSON.parse(formJson || '{}');
      if (!d.enc && Object.keys(form).length) {
        const f = out.getForm();
        for (const [name, val] of Object.entries(form)) {
          try {
            const fld = f.getField(name);
            if (fld instanceof PDFLib.PDFTextField) fld.setText(val);
            else if (fld instanceof PDFLib.PDFCheckBox) { if (val === 'true') fld.check(); else fld.uncheck(); }
            else if (fld instanceof PDFLib.PDFDropdown || fld instanceof PDFLib.PDFOptionList) fld.select(val);
          } catch (e) { console.warn('form field', name, e); }
        }
      }
      let bytes = await out.save(); const fl = JSON.parse(flattenJson); if (fl.length) bytes = await flattenPages(bytes, fl);
      return bytesToB64(bytes);
    },
    async pageOp(id, op, i) {
      const { PDFDocument, degrees } = PDFLib; const d = get(id); const out = await PDFDocument.load(await plainBytes(d), { ignoreEncryption: true });
      if (op === 'delete') { if (out.getPageCount() < 2) throw new Error('A PDF needs at least one page'); out.removePage(i); }
      else if (op === 'rotate') { const pg = out.getPage(i); pg.setRotation(degrees(((pg.getRotation().angle || 0) + 90) % 360)); }
      else { const s = out.getPage(i).getSize(); out.insertPage(i + 1, [s.width, s.height]); }
      return bytesToB64(await out.save());
    },
    close(id) { const d = docs.get(id); if (d) { try { d.pdf.destroy(); } catch (e) {} docs.delete(id); } },

    pickFile(kind) {
      return new Promise(resolve => {
        const inp = document.createElement('input'); inp.type = 'file'; inp.accept = kind === 'pdf' ? 'application/pdf,.pdf' : 'image/*'; inp.style.display = 'none'; document.body.appendChild(inp);
        const done = v => { resolve(v); inp.remove(); };
        inp.onchange = async () => { const f = inp.files && inp.files[0]; if (!f) return done(''); done(JSON.stringify({ name: f.name, b64: bytesToB64(new Uint8Array(await f.arrayBuffer())) })); };
        inp.addEventListener('cancel', () => done('')); inp.click();
      });
    },
    async share(name, b64) {
      const f = new File([b64ToBytes(b64)], name, { type: 'application/pdf' });
      if (navigator.canShare && navigator.canShare({ files: [f] })) { try { await navigator.share({ files: [f], title: name }); return; } catch (e) { if (e && e.name === 'AbortError') return; } }
      const a = document.createElement('a'); a.href = URL.createObjectURL(f); a.download = name; document.body.appendChild(a); a.click(); a.remove(); setTimeout(() => URL.revokeObjectURL(a.href), 10000);
    },
    prompt(msg, def) { const v = window.prompt(msg, def || ''); return JSON.stringify(v === null ? null : v); },
    textDialog(initJson) {
      const init = JSON.parse(initJson); const hex = c => '#' + c.map(v => Math.round(v * 255).toString(16).padStart(2, '0')).join('');
      return new Promise(resolve => {
        const wrap = document.createElement('div'); wrap.style.cssText = 'position:fixed;inset:0;background:#0009;display:flex;align-items:flex-end;justify-content:center;z-index:9999;font-family:system-ui,sans-serif';
        const card = document.createElement('div'); card.style.cssText = 'width:100%;max-width:520px;background:#fff;color:#0f172a;border-radius:16px 16px 0 0;padding:16px;box-sizing:border-box';
        card.innerHTML = '<h3 style="margin:0 0 8px"></h3><textarea rows="2" style="width:100%;box-sizing:border-box;font:inherit;font-size:16px;padding:10px;border:1px solid #94a3b8;border-radius:10px"></textarea>' +
          '<div style="display:flex;gap:12px;flex-wrap:wrap;align-items:center;margin-top:10px;font-size:16px"><label>Size <input type="number" min="4" max="200" step="0.5" style="width:70px;font-size:16px;padding:6px"></label><label>Color <input type="color" style="width:44px;height:32px;padding:0;border:0"></label>' +
          '<label>Font <select style="font-size:16px;padding:6px"><option value="SANS">Sans</option><option value="SERIF">Serif</option><option value="MONO">Mono</option></select></label><label><input type="checkbox"> Bold</label></div>' +
          '<div style="display:flex;gap:8px;margin-top:14px;flex-wrap:wrap"></div>';
        card.querySelector('h3').textContent = init.title; const ta = card.querySelector('textarea'); ta.value = init.text;
        const [num, col] = card.querySelectorAll('input:not([type=checkbox])'); const sel = card.querySelector('select'); const bold = card.querySelector('input[type=checkbox]');
        num.value = Math.round(init.size * 10) / 10; col.value = hex(init.color); sel.value = init.family; bold.checked = init.bold;
        const row = card.lastElementChild; const finish = a => { wrap.remove(); resolve(a ? JSON.stringify({ action: a, text: ta.value, size: parseFloat(num.value) || 12, color: [1, 3, 5].map(i => parseInt(col.value.substr(i, 2), 16) / 255), family: sel.value, bold: bold.checked }) : ''); };
        const btn = (label, bg, act) => { const b = document.createElement('button'); b.textContent = label; b.style.cssText = 'border:0;border-radius:10px;padding:11px 16px;font:inherit;font-weight:600;color:#fff;background:' + bg; b.onclick = () => finish(act); row.appendChild(b); return b; };
        if (init.canErase) btn(init.eraseLabel, '#b91c1c', 'ERASE'); if (init.canMove) btn('Move', '#334155', 'MOVE'); row.appendChild(document.createElement('span')).style.flex = '1';
        btn('Cancel', '#334155', null); btn('Apply', '#2563eb', 'APPLY');
        wrap.onclick = e => { if (e.target === wrap) finish(null); }; wrap.appendChild(card); document.body.appendChild(wrap); ta.focus(); ta.select();
      });
    },
  };
})();
