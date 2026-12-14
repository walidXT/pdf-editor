# PDF Editor (iOS + Android)

Open any PDF on your phone, tap any word / number / date to change it, add new text anywhere, then save or share the edited PDF.
One codebase (TypeScript + pdf.js + pdf-lib) wrapped with Capacitor into real iOS and Android apps. Everything runs on-device; no file is uploaded anywhere.

## What you can edit
- **Text / numbers / dates**: *Text* tool, tap any text, retype it. Colour, background, size and font are auto-detected. *Move* lets you drag it.
- **Add text** anywhere (works on scanned PDFs too).
- **Draw** (pen), **Highlight**, **Box**, **Circle**, **Line**, **Arrow**.
- **Erase**: drag over *anything* (text, logos, images, drawings); it is covered with the page's own colour.
- **Image**: add a photo/logo/signature from the gallery; drag to move, corners to resize.
- Tap any added object to select it: move, resize, recolour, change width, delete. **Undo** reverts the last step.
- **More ⋯**: rotate page, delete page, add blank page, **Flatten** (makes edited pages images so the old text is gone for good).
- Draw tools: one finger draws, two fingers scroll. `+` / `−` zoom.
- Limits: new text uses Helvetica/Times/Courier (Latin characters); fillable form fields are not editable yet; to change an existing image, Erase it and add a new one.

## Try it on a phone
**Android (APK)**: GitHub → Actions → *PDF Editor - Android APK* → Run workflow → download artifact `pdf-editor-debug-apk` → unzip, send `app-debug.apk` to the phone and install (allow "unknown sources"). Share that file with anyone.

**iPhone / any phone (no Apple account needed)**: enable Settings → Pages → Source: GitHub Actions, run *PDF Editor - Web link* (or push to `main`). Open the URL in Safari → Share → **Add to Home Screen**. Share the URL with anyone.

**Native iOS build** (needs a Mac + Xcode): `npm i && npm run ios` → pick your device → Run. For sharing via TestFlight you need an Apple Developer account ($99/yr): Product → Archive → Distribute.
**Native Android build** (Android Studio): `npm i && npm run android` → Run. Play Store release: build a signed AAB.

## Dev
`npm i && npm run dev` (browser) · `npm run build` · `npm run sync` (copy web build into native projects)
Change `appId` in `capacitor.config.json` before publishing to the stores.
