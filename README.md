# PDF Editor

Edit anything in a PDF — change any text, number or date, draw, highlight, erase, add shapes and images, rotate / add / delete pages.
One Kotlin codebase (Compose Multiplatform) for **Android** and the **web** (works on iPhone/iPad Safari too).

* **Android**: download `PDF-Editor.apk` from the [latest release](../../releases/latest) and install it.
* **Web**: https://walidxt.github.io/pdf-editor/ (needs a recent browser: Chrome 119+, Safari 18.2+, Firefox 120+).

## How it works
All editing logic and UI is shared Kotlin (`composeApp/src/commonMain`). Edits are kept as objects and written as a small overlay PDF
that is stamped on top of the original page, so the original file is never re-encoded.
Per-platform code is only the PDF engine: Android uses the system `PdfRenderer` + PDFBox-Android;
the web uses pdf.js + pdf-lib through the tiny `bridge.js`.

Features: edit existing text (font family/bold/italic matched to the nearest standard PDF font), fill form fields (text, check boxes, drop-downs),
open and save password-protected PDFs (Android keeps the password; the web version saves an unprotected image copy because browsers cannot re-encrypt),
draw / highlight / erase / shapes / images, page rotate / add / delete.

Limits: the original embedded font cannot be reused (PDFs only contain the letters they use), so edited text uses the closest standard font;
the old text stays hidden under an edit unless *Flatten edited pages* is on; radio buttons and signature fields are not supported.

## Build
```
./gradlew :composeApp:assembleDebug                      # Android APK
./gradlew :composeApp:wasmJsBrowserDevelopmentRun        # web, local
./gradlew :composeApp:desktopTest                        # unit tests of the shared code
```
Design ideas (paragraph-level editing, background sampling) were inspired by
[bearcraft-studios/pdfcraft-android](https://github.com/bearcraft-studios/pdfcraft-android) (MIT / Apache-2.0); no code was copied.
Third-party: pdf.js (Apache-2.0), pdf-lib (MIT), PDFBox-Android (Apache-2.0).
