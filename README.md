# PDF Suite Android (GitHub Actions)

Android WebView application packaging all 12 HTML/JS PDF & document tools from `PDF_tool/` under `app/src/main/assets/PDF_tool/`, served over `WebViewAssetLoader` (`https://appassets.androidplatform.net/assets/PDF_tool/index.html`).

## What This Fixes
- **Downloads (`blob:` and `data:` URLs):** Intercepts `<a download>` clicks and programmatic anchor triggers in JavaScript and saves files directly into `Downloads/` via `MediaStore` (`Android 10+`) or `FileOutputStream` (`Android 9 and below`) using `@JavascriptInterface` (`AndroidDownload.saveBase64File`).
- **Uploads (`<input type="file">`):** Wired through `WebChromeClient.onShowFileChooser` with multi-file selection support.
- **Printing (`window.print()`):** Bridged to Android `PrintManager` via `createPrintDocumentAdapter`.
- **Asset Origin (`WebViewAssetLoader`):** Serves local assets under an `https://` origin rather than `file:///android_asset/`, avoiding CORS/worker restrictions.

## Building via GitHub Actions
1. Create a new repository on GitHub and push the contents of this folder to `main`.
2. Go to **Actions** → **Build Android APK** (triggers automatically on push or manually via **Run workflow**).
3. Download the `pdf-suite-debug-apk` artifact once the workflow completes.
