package ai.yupp.app

import android.Manifest
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebChromeClient.FileChooserParams
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebSettingsCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import ai.yupp.app.databinding.ActivityMainBinding
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val YUPP_URL = "https://yupp.ai/"
private const val APP_USER_AGENT_SUFFIX = "YuppApp/1.0"
private const val WEBVIEW_STATE_KEY = "web_view_state"

private enum class AppPermissionRequest {
    CameraMic,
    Geolocation,
    Storage
}

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var cameraImageUri: Uri? = null
    private var pendingPermissionRequest: PermissionRequest? = null
    private var pendingPermissionResources: Array<String>? = null
    private var pendingGeolocationCallback: GeolocationPermissions.Callback? = null
    private var pendingGeolocationOrigin: String? = null
    private var pendingStorageContinuation: (() -> Unit)? = null
    private var activePermissionRequest: AppPermissionRequest? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val granted = result.values.all { it }
            when (activePermissionRequest) {
                AppPermissionRequest.CameraMic -> {
                    val permissionRequest = pendingPermissionRequest
                    val resources = pendingPermissionResources
                    if (granted && permissionRequest != null && resources != null) {
                        runOnUiThread { permissionRequest.grant(resources) }
                    } else {
                        permissionRequest?.deny()
                        showPermissionDeniedToast()
                    }
                    pendingPermissionRequest = null
                    pendingPermissionResources = null
                }

                AppPermissionRequest.Geolocation -> {
                    val callback = pendingGeolocationCallback
                    val origin = pendingGeolocationOrigin
                    callback?.invoke(origin ?: "", granted, false)
                    if (!granted) {
                        showPermissionDeniedToast()
                    }
                    pendingGeolocationCallback = null
                    pendingGeolocationOrigin = null
                }

                AppPermissionRequest.Storage -> {
                    if (granted) {
                        pendingStorageContinuation?.invoke()
                    } else {
                        showPermissionDeniedToast()
                    }
                    pendingStorageContinuation = null
                }

                else -> Unit
            }
            activePermissionRequest = null
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            handleFileChooserResult(result)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupBackNavigation()
        setupSwipeRefresh()
        configureWebView()
        binding.retryButton.setOnClickListener {
            hideErrorState()
            binding.webView.reload()
        }

        if (savedInstanceState != null) {
            savedInstanceState.getBundle(WEBVIEW_STATE_KEY)?.let { state ->
                binding.webView.restoreState(state)
            }
        } else {
            binding.webView.loadUrl(YUPP_URL)
        }
    }

    override fun onResume() {
        super.onResume()
        binding.webView.onResume()
    }

    override fun onPause() {
        binding.webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        filePathCallback?.onReceiveValue(null)
        binding.webView.apply {
            loadUrl("about:blank")
            stopLoading()
            destroy()
        }
        cameraImageUri?.let { contentResolver.delete(it, null, null) }
        cameraImageUri = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val webViewState = Bundle()
        binding.webView.saveState(webViewState)
        outState.putBundle(WEBVIEW_STATE_KEY, webViewState)
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    isEnabled = false
                    finish()
                }
            }
        })
    }

    private fun setupSwipeRefresh() {
        binding.swipeRefresh.apply {
            setColorSchemeResources(
                R.color.colorPrimary,
                R.color.colorSecondary
            )
            setOnChildScrollUpCallback { _: SwipeRefreshLayout, _ ->
                binding.webView.scrollY > 0 || binding.webView.scale > 1f
            }
            setOnRefreshListener {
                hideErrorState()
                binding.webView.reload()
            }
        }
    }

    private fun configureWebView() {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        binding.webView.apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                setGeolocationEnabled(true)
                loadsImagesAutomatically = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                mediaPlaybackRequiresUserGesture = false
                builtInZoomControls = true
                displayZoomControls = false
                setSupportZoom(true)
                userAgentString = buildUserAgent(userAgentString)
            }
            WebSettingsCompat.setForceDarkAllowed(settings, true)

            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(this, true)

            webViewClient = createWebViewClient()
            webChromeClient = createWebChromeClient()
            setDownloadListener(createDownloadListener())
            setOnScrollChangeListener { _, _, _, _, _ ->
                binding.swipeRefresh.isEnabled = scrollY == 0 && scale == 1f
            }
        }
    }

    private fun createWebViewClient(): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val uri = request?.url ?: return false
            val scheme = uri.scheme ?: return false
            if (scheme != "http" && scheme != "https") {
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (e: ActivityNotFoundException) {
                    false
                }
            }

            return if (isYuppHost(uri.host)) {
                false
            } else {
                openExternalLink(uri)
                true
            }
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            binding.swipeRefresh.isRefreshing = false
            binding.loadingIndicator.isVisible = false
            hideErrorState()
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?
        ) {
            if (request?.isForMainFrame != false) {
                showErrorState()
            }
            binding.swipeRefresh.isRefreshing = false
        }

        override fun onReceivedHttpError(
            view: WebView?,
            request: WebResourceRequest?,
            errorResponse: WebResourceResponse?
        ) {
            if (request?.isForMainFrame != false && errorResponse?.statusCode ?: 200 >= 400) {
                showErrorState()
            }
        }
    }

    private fun createWebChromeClient(): WebChromeClient = object : WebChromeClient() {
        override fun onShowFileChooser(
            webView: WebView?,
            filePathCallback: ValueCallback<Array<Uri>>?,
            fileChooserParams: FileChooserParams?
        ): Boolean {
            this@MainActivity.filePathCallback?.onReceiveValue(null)
            this@MainActivity.filePathCallback = filePathCallback

            val chooserIntent = buildFileChooserIntent(fileChooserParams)
                ?: run {
                    this@MainActivity.filePathCallback = null
                    return false
                }

            return try {
                fileChooserLauncher.launch(chooserIntent)
                true
            } catch (error: ActivityNotFoundException) {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = null
                Toast.makeText(this@MainActivity, R.string.permission_denied_toast, Toast.LENGTH_SHORT).show()
                false
            }
        }

        override fun onGeolocationPermissionsShowPrompt(
            origin: String?,
            callback: GeolocationPermissions.Callback?
        ) {
            if (origin == null || callback == null) {
                return
            }
            if (hasLocationPermission()) {
                callback.invoke(origin, true, false)
                return
            }
            pendingGeolocationCallback = callback
            pendingGeolocationOrigin = origin
            val permissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            showPermissionDialog(
                messageRes = R.string.permission_location_rationale,
                onContinue = {
                    activePermissionRequest = AppPermissionRequest.Geolocation
                    permissionLauncher.launch(permissions)
                },
                onCancel = {
                    callback.invoke(origin, false, false)
                    pendingGeolocationCallback = null
                    pendingGeolocationOrigin = null
                }
            )
        }

        override fun onPermissionRequest(request: PermissionRequest?) {
            val resources = request?.resources ?: return
            val runtimePermissions = resources
                .mapNotNull { resource ->
                    when (resource) {
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
                        PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
                        else -> null
                    }
                }
                .distinct()

            val missingPermissions = runtimePermissions.filter { permission ->
                ContextCompat.checkSelfPermission(this@MainActivity, permission) != PackageManager.PERMISSION_GRANTED
            }

            pendingPermissionRequest = request
            pendingPermissionResources = resources

            if (missingPermissions.isEmpty()) {
                runOnUiThread { request.grant(resources) }
                pendingPermissionRequest = null
                pendingPermissionResources = null
                return
            }

            showPermissionDialog(
                messageRes = R.string.permission_camera_mic_rationale,
                onContinue = {
                    activePermissionRequest = AppPermissionRequest.CameraMic
                    permissionLauncher.launch(missingPermissions.toTypedArray())
                },
                onCancel = {
                    request.deny()
                    pendingPermissionRequest = null
                    pendingPermissionResources = null
                }
            )
        }

        override fun onPermissionRequestCanceled(request: PermissionRequest?) {
            if (pendingPermissionRequest == request) {
                pendingPermissionRequest = null
                pendingPermissionResources = null
            }
        }

        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            super.onProgressChanged(view, newProgress)
            binding.loadingIndicator.isVisible = newProgress in 1..99
            if (newProgress == 100) {
                binding.swipeRefresh.isRefreshing = false
            }
        }
    }

    private fun createDownloadListener(): DownloadListener =
        DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            val startDownload = {
                enqueueDownload(url, userAgent, contentDisposition, mimeType)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startDownload()
            } else {
                if (ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    startDownload()
                } else {
                    pendingStorageContinuation = startDownload
                    showPermissionDialog(
                        messageRes = R.string.permission_storage_rationale,
                        onContinue = {
                            activePermissionRequest = AppPermissionRequest.Storage
                            permissionLauncher.launch(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE))
                        },
                        onCancel = {
                            pendingStorageContinuation = null
                        }
                    )
                }
            }
        }

    private fun enqueueDownload(
        url: String?,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        if (url == null) return
        val request = DownloadManager.Request(Uri.parse(url))
        val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
        request.apply {
            setMimeType(mimeType)
            addRequestHeader("User-Agent", userAgent ?: buildUserAgent(binding.webView.settings.userAgentString))
            CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
            setTitle(fileName)
            setDescription(getString(R.string.download_description))
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            } else {
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            }
            setAllowedOverMetered(true)
            setAllowedOverRoaming(true)
        }
        val downloadManager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        downloadManager.enqueue(request)
        Toast.makeText(this, R.string.download_started, Toast.LENGTH_SHORT).show()
    }

    private fun handleFileChooserResult(result: ActivityResult) {
        val callback = filePathCallback ?: return
        var uris: Array<Uri>? = null
        if (result.resultCode == RESULT_OK) {
            val data = result.data
            if (data == null) {
                cameraImageUri?.let { capturedUri ->
                    uris = arrayOf(capturedUri)
                }
            } else {
                val clipData = data.clipData
                when {
                    clipData != null -> {
                        val items = mutableListOf<Uri>()
                        for (i in 0 until clipData.itemCount) {
                            clipData.getItemAt(i)?.uri?.let(items::add)
                        }
                        uris = items.toTypedArray()
                    }
                    data.data != null -> {
                        uris = arrayOf(data.data!!)
                    }
                    cameraImageUri != null -> {
                        uris = arrayOf(cameraImageUri!!)
                    }
                }
            }
        }

        callback.onReceiveValue(uris)
        filePathCallback = null
        cameraImageUri = null
    }

    private fun buildFileChooserIntent(params: FileChooserParams?): Intent? {
        val baseIntent = params?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }

        val initialIntents = mutableListOf<Intent>()
        if (params?.isCaptureEnabled == true || allowsImageCapture(params)) {
            createCameraIntent()?.let(initialIntents::add)
        }

        return Intent(Intent.ACTION_CHOOSER).apply {
            putExtra(Intent.EXTRA_INTENT, baseIntent)
            if (initialIntents.isNotEmpty()) {
                putExtra(Intent.EXTRA_INITIAL_INTENTS, initialIntents.toTypedArray())
            }
        }
    }

    private fun allowsImageCapture(params: FileChooserParams?): Boolean {
        val acceptTypes = params?.acceptTypes ?: return false
        return acceptTypes.any { type ->
            type.equals("image/*", ignoreCase = true)
        }
    }

    private fun createCameraIntent(): Intent? {
        val cameraIntent = Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
        val resolveInfos = packageManager.queryIntentActivities(cameraIntent, PackageManager.MATCH_DEFAULT_ONLY)
        if (resolveInfos.isEmpty()) {
            return null
        }
        val photoUri = try {
            createImageUri()
        } catch (error: IOException) {
            null
        }
        return photoUri?.let { uri ->
            cameraImageUri = uri
            cameraIntent.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, uri)
            cameraIntent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            cameraIntent.clipData = ClipData.newUri(contentResolver, "CameraImage", uri)
            val grantFlags = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
            resolveInfos.forEach { info ->
                grantUriPermission(info.activityInfo.packageName, uri, grantFlags)
            }
            cameraIntent
        }
    }

    private fun createImageUri(): Uri {
        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val imageFile = File.createTempFile("YUPP_${timeStamp}_", ".jpg", cacheDir)
        return FileProvider.getUriForFile(
            this,
            "${BuildConfig.APPLICATION_ID}.fileprovider",
            imageFile
        )
    }

    private fun openExternalLink(uri: Uri) {
        val customTabsIntent = CustomTabsIntent.Builder().build()
        try {
            customTabsIntent.launchUrl(this, uri)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        }
    }

    private fun showPermissionDialog(
        messageRes: Int,
        onContinue: () -> Unit,
        onCancel: () -> Unit
    ) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.permission_required_title)
            .setMessage(messageRes)
            .setPositiveButton(R.string.dialog_continue) { _, _ -> onContinue() }
            .setNegativeButton(R.string.dialog_not_now) { dialog, _ ->
                dialog.dismiss()
                onCancel()
            }
            .setOnCancelListener { onCancel() }
            .show()
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    private fun showErrorState() {
        binding.errorContainer.isVisible = true
        binding.webView.isVisible = false
        binding.loadingIndicator.isVisible = false
    }

    private fun hideErrorState() {
        binding.errorContainer.isVisible = false
        binding.webView.isVisible = true
    }

    private fun showPermissionDeniedToast() {
        Toast.makeText(this, R.string.permission_denied_toast, Toast.LENGTH_SHORT).show()
    }

    private fun buildUserAgent(current: String?): String {
        val base = current.orEmpty().trim()
        return if (base.contains(APP_USER_AGENT_SUFFIX)) {
            base
        } else {
            "$base $APP_USER_AGENT_SUFFIX".trim()
        }
    }

    private fun isYuppHost(host: String?): Boolean {
        val normalizedHost = host?.lowercase(Locale.US) ?: return false
        return normalizedHost == "yupp.ai" || normalizedHost.endsWith(".yupp.ai")
    }
}
