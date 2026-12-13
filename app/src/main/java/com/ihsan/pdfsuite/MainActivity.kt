package com.ihsan.pdfsuite

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.webkit.WebViewAssetLoader
import com.ihsan.pdfsuite.databinding.ActivityMainBinding
import java.io.File
import java.io.FileOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var assetLoader: WebViewAssetLoader
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private lateinit var onBackPressedCallback: OnBackPressedCallback

    private val startUrl = "https://appassets.androidplatform.net/assets/PDF_tool/index.html"

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val uris: Array<Uri>? = when {
                data?.clipData != null -> {
                    val count = data.clipData!!.itemCount
                    Array(count) { i -> data.clipData!!.getItemAt(i).uri }
                }
                data?.data != null -> arrayOf(data.data!!)
                else -> null
            }
            callback.onReceiveValue(uris)
        } else {
            callback.onReceiveValue(null)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setSupportActionBar(binding.topAppBar)
        binding.topAppBar.setNavigationOnClickListener {
            if (binding.webView.canGoBack()) {
                binding.webView.goBack()
            } else {
                binding.webView.loadUrl(startUrl)
            }
        }

        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        setupWebView()
        setupSwipeRefresh()
        setupBackNavigation()

        binding.webView.loadUrl(startUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val webView = binding.webView
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            builtInZoomControls = true
            displayZoomControls = false
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportMultipleWindows(false)
        }

        webView.addJavascriptInterface(DownloadBridge(), "AndroidDownload")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    binding.progressBar.visibility = View.VISIBLE
                    binding.progressBar.progress = newProgress
                } else {
                    binding.progressBar.visibility = View.GONE
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    binding.topAppBar.title = title
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                return try {
                    val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    fileChooserLauncher.launch(intent)
                    true
                } catch (e: Exception) {
                    this@MainActivity.filePathCallback = null
                    Toast.makeText(this@MainActivity, "File picker unavailable: ${e.message}", Toast.LENGTH_SHORT).show()
                    false
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                return assetLoader.shouldInterceptRequest(url)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: ""
                if (scheme == "http" || scheme == "https") {
                    if (uri.host == "appassets.androidplatform.net") {
                        return false
                    }
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                        true
                    } catch (_: Exception) {
                        false
                    }
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                binding.swipeRefresh.isRefreshing = false
                injectDownloadAndPrintBridge(view)
            }
        }

        webView.setDownloadListener { url, _, contentDisposition, mimetype, _ ->
            if (url.startsWith("data:")) {
                val fileName = extractFileName(contentDisposition, mimetype)
                val cleanMime = mimetype.ifBlank {
                    url.substringAfter("data:", "").substringBefore(";", "application/octet-stream")
                }
                saveBase64ToDownloads(url, fileName, cleanMime)
            } else if (url.startsWith("blob:")) {
                val fileName = extractFileName(contentDisposition, mimetype)
                val js = """
                    (function() {
                        fetch(${escapeJsString(url)})
                            .then(r => r.blob())
                            .then(blob => {
                                const reader = new FileReader();
                                reader.onloadend = () => {
                                    AndroidDownload.saveBase64File(
                                        reader.result,
                                        ${escapeJsString(fileName)},
                                        blob.type || ${escapeJsString(mimetype.ifBlank { "application/octet-stream" })}
                                    );
                                };
                                reader.readAsDataURL(blob);
                            });
                    })();
                """.trimIndent()
                webView.evaluateJavascript(js, null)
            } else {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (e: Exception) {
                    Toast.makeText(this, "Cannot handle download: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun injectDownloadAndPrintBridge(view: WebView?) {
        val script = """
            (function() {
                if (window.__pdfSuiteBridgeInstalled) return;
                window.__pdfSuiteBridgeInstalled = true;

                function inferName(el, mime) {
                    const attrName = el && el.getAttribute && el.getAttribute('download');
                    if (attrName && attrName.trim()) return attrName.trim();
                    const extMap = {
                        'application/pdf': 'pdf',
                        'image/png': 'png',
                        'image/jpeg': 'jpg',
                        'image/webp': 'webp',
                        'text/plain': 'txt',
                        'application/json': 'json'
                    };
                    const cleanMime = (mime || '').split(';')[0].trim().toLowerCase();
                    const ext = extMap[cleanMime] || (cleanMime.split('/')[1] || 'bin');
                    return 'output_' + Date.now() + '.' + ext;
                }

                // Intercept <a download href="blob:...|data:..."> clicks
                const origClick = HTMLAnchorElement.prototype.click;
                HTMLAnchorElement.prototype.click = function() {
                    const href = this.getAttribute('href') || this.href || '';
                    if (href.startsWith('data:')) {
                        const mime = href.substring(5, href.indexOf(';')) || 'application/octet-stream';
                        const fileName = inferName(this, mime);
                        if (window.AndroidDownload && window.AndroidDownload.saveBase64File) {
                            window.AndroidDownload.saveBase64File(href, fileName, mime);
                            return;
                        }
                    }
                    if (href.startsWith('blob:')) {
                        const fileName = inferName(this, '');
                        fetch(href)
                            .then(r => r.blob())
                            .then(blob => {
                                const reader = new FileReader();
                                reader.onloadend = () => {
                                    if (window.AndroidDownload && window.AndroidDownload.saveBase64File) {
                                        window.AndroidDownload.saveBase64File(
                                            reader.result,
                                            fileName,
                                            blob.type || 'application/octet-stream'
                                        );
                                    }
                                };
                                reader.readAsDataURL(blob);
                            });
                        return;
                    }
                    return origClick.apply(this, arguments);
                };

                // Also intercept programmatic anchor clicks dispatched via dispatchEvent(new MouseEvent('click'))
                document.addEventListener('click', function(ev) {
                    const anchor = ev.target && ev.target.closest ? ev.target.closest('a[download]') : null;
                    if (!anchor) return;
                    const href = anchor.getAttribute('href') || anchor.href || '';
                    if (href.startsWith('blob:') || href.startsWith('data:')) {
                        ev.preventDefault();
                        ev.stopPropagation();
                        anchor.click();
                    }
                }, true);

                // Expose window.print fallback to native Android PrintManager
                const origPrint = window.print ? window.print.bind(window) : null;
                window.print = function() {
                    if (window.AndroidDownload && window.AndroidDownload.triggerNativePrint) {
                        window.AndroidDownload.triggerNativePrint();
                    } else if (origPrint) {
                        origPrint();
                    }
                };
            })();
        """.trimIndent()
        view?.evaluateJavascript(script, null)
    }

    private fun extractFileName(contentDisposition: String?, mimetype: String?): String {
        val match = contentDisposition?.let {
            Regex("""filename\*?=(?:UTF-8''|")?([^";\r\n]+)""", RegexOption.IGNORE_CASE).find(it)
        }
        val raw = match?.groupValues?.getOrNull(1)?.trim()
        if (!raw.isNullOrBlank()) return raw
        val ext = when {
            mimetype?.contains("pdf", true) == true -> "pdf"
            mimetype?.contains("png", true) == true -> "png"
            mimetype?.contains("jpeg", true) == true || mimetype?.contains("jpg", true) == true -> "jpg"
            mimetype?.contains("text", true) == true -> "txt"
            else -> "bin"
        }
        return "output_${System.currentTimeMillis()}.$ext"
    }

    private fun escapeJsString(s: String): String {
        val escaped = s.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
        return "\"$escaped\""
    }

    private fun saveBase64ToDownloads(base64Data: String, fileName: String, mimeType: String) {
        try {
            val cleanBase64 = base64Data.substringAfter(",", base64Data)
            val bytes = Base64.decode(cleanBase64, Base64.DEFAULT)
            val safeName = fileName.ifBlank { "output_${System.currentTimeMillis()}.pdf" }
            val resolvedMime = mimeType.ifBlank {
                if (safeName.endsWith(".pdf", true)) "application/pdf" else "application/octet-stream"
            }

            var savedUri: Uri? = null
            var savedFile: File? = null

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, resolvedMime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    contentResolver.openOutputStream(uri)?.use { out -> out.write(bytes) }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                    savedUri = uri
                }
            } else {
                @Suppress("DEPRECATION")
                val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!downloadsDir.exists()) downloadsDir.mkdirs()
                val outFile = File(downloadsDir, safeName)
                FileOutputStream(outFile).use { it.write(bytes) }
                savedFile = outFile
            }

            runOnUiThread {
                Toast.makeText(this, "Saved to Downloads/$safeName", Toast.LENGTH_LONG).show()
                try {
                    val viewUri = savedUri ?: savedFile?.let {
                        FileProvider.getUriForFile(this, "${packageName}.fileprovider", it)
                    }
                    if (viewUri != null) {
                        val openIntent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(viewUri, resolvedMime)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(openIntent, "Open file with"))
                    }
                } catch (_: Exception) {
                    // File is already saved in Downloads even if no viewer intent launches
                }
            }
        } catch (e: Exception) {
            runOnUiThread {
                Toast.makeText(this, "Save failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun triggerNativePrintJob() {
        runOnUiThread {
            try {
                val printManager = getSystemService(PRINT_SERVICE) as? PrintManager ?: return@runOnUiThread
                val jobName = "${getString(R.string.app_name)} Document"
                val adapter = binding.webView.createPrintDocumentAdapter(jobName)
                printManager.print(jobName, adapter, PrintAttributes.Builder().build())
            } catch (e: Exception) {
                Toast.makeText(this, "Print error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupSwipeRefresh() {
        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            binding.webView.canScrollVertically(-1)
        }
        binding.swipeRefresh.setOnRefreshListener {
            binding.webView.reload()
        }
    }

    private fun setupBackNavigation() {
        onBackPressedCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, onBackPressedCallback)
    }

    inner class DownloadBridge {
        @JavascriptInterface
        fun saveBase64File(base64Data: String, fileName: String, mimeType: String) {
            saveBase64ToDownloads(base64Data, fileName, mimeType)
        }

        @JavascriptInterface
        fun triggerNativePrint() {
            triggerNativePrintJob()
        }
    }
}
