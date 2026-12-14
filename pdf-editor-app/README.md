# PDF Editor (iOS + Android)

Open any PDF on your phone, tap any word / number / date to change it, add new text anywhere, then save or share the edited PDF.
One codebase (TypeScript + pdf.js + pdf-lib) wrapped with Capacitor into real iOS and Android apps. Everything runs on-device; no file is uploaded anywhere.

## How editing works
- **Edit text**: tap any text. Its colour/background/size are auto-detected. The original is covered with the sampled background and the new text is drawn on top.
- **Add text**: tap anywhere (works on scanned PDFs too). Tap added text to change it again.
- **Erase**: open an item and press *Erase*.
- **🔒 Flatten**: turn on before saving to make edited pages images, so the old text is *permanently* gone. Off = old text is only hidden and can still be found by search/copy-paste.
- Limits: text is re-drawn with Helvetica/Times/Courier (Latin characters only); images and vector graphics are not editable; very small/rotated runs may need a size tweak.

## Try it on a phone
**Android (APK)**: GitHub → Actions → *PDF Editor - Android APK* → Run workflow → download artifact `pdf-editor-debug-apk` → unzip, send `app-debug.apk` to the phone and install (allow "unknown sources"). Share that file with anyone.

**iPhone / any phone (no Apple account needed)**: enable Settings → Pages → Source: GitHub Actions, run *PDF Editor - Web link* (or push to `main`). Open the URL in Safari → Share → **Add to Home Screen**. Share the URL with anyone.

**Native iOS build** (needs a Mac + Xcode): `npm i && npm run ios` → pick your device → Run. For sharing via TestFlight you need an Apple Developer account ($99/yr): Product → Archive → Distribute.
**Native Android build** (Android Studio): `npm i && npm run android` → Run. Play Store release: build a signed AAB.

## Dev
`npm i && npm run dev` (browser) · `npm run build` · `npm run sync` (copy web build into native projects)
Change `appId` in `capacitor.config.json` before publishing to the stores.
