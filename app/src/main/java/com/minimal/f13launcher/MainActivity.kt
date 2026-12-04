package com.minimal.f13launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.MediaStore
import android.provider.Settings
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import android.widget.Toast
import android.content.ClipData
import android.content.ClipboardManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var webView: WebView
    private var webViewReady = false
    private var activityResumed = false
    private var cameraRequestPending = false
    private val appIconCache = object : android.util.LruCache<String, String>(80) {}
    private var pendingBackupJson: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK

        webView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                blockNetworkLoads = true
                allowFileAccess = true
                allowContentAccess = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) safeBrowsingEnabled = true
                databaseEnabled = false
                setGeolocationEnabled(false)
            }
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    if (request == null) return
                    runOnUiThread {
                        val trustedOrigin = request.origin?.scheme == "https" &&
                            request.origin?.host == "minimalui.app"
                        val onlyCamera = request.resources.all {
                            it == PermissionRequest.RESOURCE_VIDEO_CAPTURE
                        }
                        val hasCamera = checkSelfPermission(android.Manifest.permission.CAMERA) ==
                            PackageManager.PERMISSION_GRANTED
                        if (trustedOrigin && onlyCamera && hasCamera) {
                            request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
                        } else {
                            request.deny()
                        }
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    if (url.isNullOrBlank()) return true
                    if (url.startsWith("https://minimalui.app/")) return false
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        openExternalUrl(url)
                    }
                    // Keep all other schemes out of the WebView. Native actions use the bridge.
                    return true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    webViewReady = true
                    pushDeviceStats()
                    NotifBridgeService.instance?.pushNotifications()
                    notifyNotificationAccessState()
                }
            }
            addJavascriptInterface(LauncherBridge(), "AndroidBridge")
        }

        setContentView(webView)
        val html = assets.open("index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        // A fixed HTTPS virtual origin gives camera APIs a secure context while the page
        // itself is bundled locally. Network navigation is blocked above.
        webView.loadDataWithBaseURL("https://minimalui.app/", html, "text/html", "UTF-8", null)

        NotifBridgeService.onUpdate = { json ->
            runOnUiThread {
                if (!isFinishing && activityResumed && webViewReady) {
                    val escaped = JSONObject.quote(json)
                    webView.evaluateJavascript(
                        "if(window.onNativeNotificationsUpdated) window.onNativeNotificationsUpdated($escaped);",
                        null
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        if (::webView.isInitialized) {
            webView.onResume()
            webView.resumeTimers()
        }
        if (webViewReady) {
            webView.evaluateJavascript("if(window.onLauncherResumed) window.onLauncherResumed();", null)
            pushDeviceStats()
            NotifBridgeService.instance?.pushNotifications()
            notifyNotificationAccessState()
        }
    }

    override fun onPause() {
        activityResumed = false
        if (::webView.isInitialized) {
            webView.evaluateJavascript("if(typeof stopQrScanner === 'function') stopQrScanner();", null)
            webView.onPause()
            // Stop WebView JavaScript timers while another app is in the foreground.
            webView.pauseTimers()
        }
        super.onPause()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (::webView.isInitialized) {
            webView.evaluateJavascript("if(typeof switchScreen === 'function') switchScreen('homeScreen');", null)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized) {
            webView.evaluateJavascript(
                "if(typeof closeShade === 'function' && document.getElementById('shadeOverlay').classList.contains('open')) closeShade(); else if(typeof switchScreen === 'function') switchScreen('homeScreen');",
                null
            )
        } else {
            super.onBackPressed()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data ?: return
        try {
            when (requestCode) {
                BACKUP_CREATE_REQUEST -> {
                    val payload = pendingBackupJson ?: return
                    contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(payload) }
                    Toast.makeText(this, "MinimalUI backup saved", Toast.LENGTH_SHORT).show()
                    pendingBackupJson = null
                }
                BACKUP_RESTORE_REQUEST -> {
                    val payload = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: return
                    val escaped = JSONObject.quote(payload)
                    if (::webView.isInitialized) webView.evaluateJavascript("window.onBackupRestored && window.onBackupRestored($escaped)", null)
                    Toast.makeText(this, "Backup imported. Review your restored settings.", Toast.LENGTH_LONG).show()
                }
            }
        } catch (_: Exception) {
            Toast.makeText(this, "Backup file could not be processed", Toast.LENGTH_LONG).show()
            pendingBackupJson = null
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            if (webViewReady) {
                val message = if (granted) "Camera permission granted. Tap the control again." else "Camera permission denied."
                webView.evaluateJavascript("if(window.onCameraPermissionResult) window.onCameraPermissionResult(${JSONObject.quote(message)});", null)
            }
            cameraRequestPending = false
        }
    }

    override fun onDestroy() {
        NotifBridgeService.onUpdate = null
        if (::webView.isInitialized) {
            webView.evaluateJavascript("if(typeof stopQrScanner === 'function') stopQrScanner();", null)
            webView.removeJavascriptInterface("AndroidBridge")
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.clearHistory()
            webView.removeAllViews()
            webView.destroy()
        }
        super.onDestroy()
    }

    private fun pushDeviceStats() {
        if (!::webView.isInitialized || !webViewReady) return
        val batteryManager = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batteryPercent = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
        val memory = ActivityManagerMemory.read(this)
        webView.evaluateJavascript(
            "if(window.onNativeDeviceStats) window.onNativeDeviceStats($batteryPercent, ${memory.first}, ${memory.second});",
            null
        )
    }

    private fun notifyNotificationAccessState() {
        if (!::webView.isInitialized || !webViewReady) return
        val enabled = isNotificationAccessEnabled()
        webView.evaluateJavascript(
            "if(window.onNativeNotificationAccessChanged) window.onNativeNotificationAccessChanged($enabled);",
            null
        )
    }

    private fun isNotificationAccessEnabled(): Boolean {
        val enabledListeners = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        val component = ComponentName(this, NotifBridgeService::class.java).flattenToString()
        return enabledListeners.contains(component)
    }

    private fun updateSystemBars(theme: String) {
        val color = if (theme == "light") Color.rgb(244, 245, 247) else Color.BLACK
        window.statusBarColor = color
        window.navigationBarColor = color
    }

    private fun openExternalUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, "No browser available", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchSettings(page: String) {
        val intent = when (page) {
            "internet" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            } else Intent(Settings.ACTION_WIFI_SETTINGS)
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
            "battery" -> Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
            "storage" -> Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
            "apps" -> Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
            "notifications" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            "notification_settings" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply { putExtra(Settings.EXTRA_APP_PACKAGE, packageName) }
            "security" -> Intent(Settings.ACTION_SECURITY_SETTINGS)
            "data" -> Intent(Settings.ACTION_DATA_USAGE_SETTINGS)
            "dialer" -> Intent(Intent.ACTION_DIAL)
            else -> Intent(Settings.ACTION_SETTINGS)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {
                Toast.makeText(this, "Setting is not available on this Android version", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun launchSystemApp(kind: String) {
        if (kind == "clock") {
            try {
                val samsungClock = packageManager.getLaunchIntentForPackage("com.sec.android.app.clockpackage")
                startActivity(samsungClock ?: Intent(AlarmClock.ACTION_SHOW_ALARMS))
            } catch (_: Exception) {
                launchSettings("apps")
            }
            return
        }
        val category = when (kind) {
            "calendar" -> Intent.CATEGORY_APP_CALENDAR
            "contacts" -> Intent.CATEGORY_APP_CONTACTS
            "gallery" -> Intent.CATEGORY_APP_GALLERY
            else -> null
        }
        try {
            val intent = category?.let { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, it) }
                ?: Intent(Settings.ACTION_SETTINGS)
            startActivity(intent)
        } catch (_: Exception) {
            launchSettings("apps")
        }
    }

    private fun launchCamera() {
        val stillCamera = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
        try {
            if (stillCamera.resolveActivity(packageManager) != null) startActivity(stillCamera)
            else startActivity(Intent(MediaStore.ACTION_IMAGE_CAPTURE))
        } catch (_: Exception) {
            Toast.makeText(this, "No camera app found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openFiles() {
        // Prefer Samsung My Files when present; otherwise use Android's Storage Access Framework.
        val samsungFiles = packageManager.getLaunchIntentForPackage("com.sec.android.app.myfiles")
        try {
            if (samsungFiles != null) {
                startActivity(samsungFiles)
            } else {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivity(intent)
            }
        } catch (_: Exception) {
            launchSettings("storage")
        }
    }

    private fun setTorch(enabled: Boolean) {
        if (enabled && checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (!cameraRequestPending) {
                cameraRequestPending = true
                runOnUiThread {
                    requestPermissions(arrayOf(android.Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST)
                }
            }
            runOnUiThread {
                Toast.makeText(this, "Allow camera access, then tap Flashlight again", Toast.LENGTH_SHORT).show()
            }
            return
        }
        try {
            val cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return
            cameraManager.setTorchMode(cameraId, enabled)
        } catch (_: Exception) {
            runOnUiThread { Toast.makeText(this, "Flashlight unavailable", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun setSystemBrightness(percent: Int) {
        val value = ((percent.coerceIn(1, 100) / 100f) * 255f).toInt().coerceIn(1, 255)
        if (!Settings.System.canWrite(this)) {
            try {
                val permissionIntent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:$packageName"))
                startActivity(permissionIntent)
                Toast.makeText(this, "Allow Modify system settings, then move the slider again", Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                launchSettings("display")
            }
            return
        }
        try {
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
        } catch (_: Exception) {
            Toast.makeText(this, "System brightness could not be changed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setWindowBrightness(percent: Int) {
        val value = percent.coerceIn(10, 100) / 100f
        runOnUiThread {
            val attributes = window.attributes
            attributes.screenBrightness = value
            window.attributes = attributes
        }
    }

    private fun setMediaVolume(percent: Int) {
        try {
            val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val target = ((percent.coerceIn(0, 100) / 100f) * maximum).toInt()
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        } catch (_: Exception) {
            runOnUiThread { Toast.makeText(this, "Volume could not be changed", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun setRingerMode(mode: String) {
        try {
            val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (mode == "Mute") {
                val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (!notificationManager.isNotificationPolicyAccessGranted) {
                    runOnUiThread { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                    return
                }
            }
            audio.ringerMode = when (mode) {
                "Vibrate" -> AudioManager.RINGER_MODE_VIBRATE
                "Mute" -> AudioManager.RINGER_MODE_SILENT
                else -> AudioManager.RINGER_MODE_NORMAL
            }
        } catch (_: Exception) {
            runOnUiThread { Toast.makeText(this, "Allow Do Not Disturb access to use Silent mode", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun batteryInfoJson(): String {
        return try {
            val intent = registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
            val temp = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1) / 10.0
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            JSONObject().apply {
                put("percent", pct); put("temperatureC", if (temp >= 0) temp else JSONObject.NULL)
                put("charging", status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
                put("plugged", plugged != 0)
                put("health", when (intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1)) {
                    BatteryManager.BATTERY_HEALTH_GOOD -> "Good"
                    BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Overheating"
                    BatteryManager.BATTERY_HEALTH_DEAD -> "Poor"
                    BatteryManager.BATTERY_HEALTH_COLD -> "Cold"
                    else -> "Unknown"
                })
            }.toString()
        } catch (_: Exception) { JSONObject().put("percent", -1).toString() }
    }

    private fun activeMediaController(): android.media.session.MediaController? {
        return try {
            val manager = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val component = ComponentName(this, NotifBridgeService::class.java)
            manager.getActiveSessions(component).firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
                ?: manager.getActiveSessions(component).firstOrNull()
        } catch (_: Exception) { null }
    }

    private fun mediaInfoJson(): String {
        val controller = activeMediaController() ?: return JSONObject().put("available", false).toString()
        val metadata = controller.metadata
        val state = controller.playbackState?.state ?: PlaybackState.STATE_NONE
        return JSONObject().apply {
            put("available", true); put("title", metadata?.getString(android.media.MediaMetadata.METADATA_KEY_TITLE) ?: "Media playing")
            put("artist", metadata?.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST) ?: "")
            put("playing", state == PlaybackState.STATE_PLAYING)
            put("package", controller.packageName)
        }.toString()
    }

    private fun controlMedia(action: String) {
        val controller = activeMediaController() ?: run {
            Toast.makeText(this, "Start music in your player first", Toast.LENGTH_SHORT).show(); return
        }
        try {
            when (action) {
                "play" -> controller.transportControls.play()
                "pause" -> controller.transportControls.pause()
                "next" -> controller.transportControls.skipToNext()
                "previous" -> controller.transportControls.skipToPrevious()
            }
        } catch (_: Exception) { Toast.makeText(this, "Media control unavailable", Toast.LENGTH_SHORT).show() }
    }

    private fun drawableToBase64(drawable: Drawable): String {
        val bitmap = Bitmap.createBitmap(88, 88, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, 88, 88)
        drawable.draw(canvas)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 80, out)
        bitmap.recycle()
        return android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
    }

    private fun fetchWeather(city: String) {
        val safeCity = city.trim().take(70)
        if (safeCity.isBlank()) return
        thread(name = "minimalui-weather") {
            try {
                val prefs = getSharedPreferences("minimalui_weather", MODE_PRIVATE)
                val cached = prefs.getString("last", "") ?: ""
                if (cached.isNotEmpty() && System.currentTimeMillis() - prefs.getLong("time", 0L) < 30 * 60 * 1000L) {
                    val cachedJson = JSONObject(cached)
                    if (cachedJson.optString("city").equals(safeCity, true)) {
                        runOnUiThread { if (::webView.isInitialized && !isFinishing) webView.evaluateJavascript("window.onLiveWeather && window.onLiveWeather(${JSONObject.quote(cached)})", null) }
                        return@thread
                    }
                }
                fun get(url: String): String {
                    val connection = URL(url).openConnection() as HttpURLConnection
                    connection.connectTimeout = 7000
                    connection.readTimeout = 7000
                    connection.setRequestProperty("User-Agent", "MinimalUI/9 Android")
                    return try { connection.inputStream.bufferedReader().use { it.readText() } }
                    finally { connection.disconnect() }
                }
                val encoded = java.net.URLEncoder.encode(safeCity, "UTF-8")
                val geo = JSONObject(get("https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json"))
                val place = geo.optJSONArray("results")?.optJSONObject(0) ?: throw IllegalStateException("City not found")
                val lat = place.getDouble("latitude")
                val lon = place.getDouble("longitude")
                val forecast = JSONObject(get("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,relative_humidity_2m,apparent_temperature,is_day,precipitation,weather_code,wind_speed_10m&daily=temperature_2m_max,temperature_2m_min&timezone=auto"))
                val current = forecast.getJSONObject("current")
                val daily = forecast.optJSONObject("daily")
                val result = JSONObject().apply {
                    put("city", place.optString("name", safeCity)); put("country", place.optString("country", ""))
                    put("temp", current.optDouble("temperature_2m").toInt()); put("feels", current.optDouble("apparent_temperature").toInt())
                    put("humidity", current.optInt("relative_humidity_2m")); put("wind", current.optDouble("wind_speed_10m").toInt())
                    put("code", current.optInt("weather_code")); put("isDay", current.optInt("is_day") == 1)
                    put("high", daily?.optJSONArray("temperature_2m_max")?.optDouble(0)?.toInt() ?: 0)
                    put("low", daily?.optJSONArray("temperature_2m_min")?.optDouble(0)?.toInt() ?: 0)
                }
                getSharedPreferences("minimalui_weather", MODE_PRIVATE).edit().putString("last", result.toString()).putLong("time", System.currentTimeMillis()).apply()
                runOnUiThread { if (::webView.isInitialized && !isFinishing) webView.evaluateJavascript("window.onLiveWeather && window.onLiveWeather(${JSONObject.quote(result.toString())})", null) }
            } catch (_: Exception) {
                runOnUiThread { if (::webView.isInitialized && !isFinishing) webView.evaluateJavascript("window.onLiveWeatherError && window.onLiveWeatherError()", null) }
            }
        }
    }

    inner class LauncherBridge {
        @JavascriptInterface
        fun getAppIcon(packageName: String): String {
            if (packageName.isBlank() || packageName.length > 180) return ""
            val cachedIcon = appIconCache.get(packageName)
            if (cachedIcon != null) return cachedIcon
            return try {
                val encoded = drawableToBase64(packageManager.getApplicationIcon(packageName))
                if (encoded.isNotEmpty()) appIconCache.put(packageName, encoded)
                encoded
            } catch (_: Exception) { "" }
        }

        @JavascriptInterface fun refreshWeather(city: String) = fetchWeather(city)
        @JavascriptInterface fun getCachedWeather(): String = getSharedPreferences("minimalui_weather", MODE_PRIVATE).getString("last", "") ?: ""
        @JavascriptInterface fun getBatteryInfo(): String = batteryInfoJson()
        @JavascriptInterface fun readClipboard(): String {
            return try {
                val manager = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                if (!manager.hasPrimaryClip()) "" else manager.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString()?.take(4000) ?: ""
            } catch (_: Exception) { "" }
        }
        @JavascriptInterface fun writeClipboard(value: String) = runOnUiThread {
            try {
                val manager = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                manager.setPrimaryClip(ClipData.newPlainText("MinimalUI", value.take(4000)))
                Toast.makeText(this@MainActivity, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) { Toast.makeText(this@MainActivity, "Clipboard unavailable", Toast.LENGTH_SHORT).show() }
        }
        @JavascriptInterface fun exportBackup(json: String) = runOnUiThread {
            pendingBackupJson = json.take(500_000)
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"; putExtra(Intent.EXTRA_TITLE, "MinimalUI-backup.json")
            }
            try { startActivityForResult(intent, BACKUP_CREATE_REQUEST) } catch (_: Exception) { pendingBackupJson = null; Toast.makeText(this@MainActivity, "File picker unavailable", Toast.LENGTH_SHORT).show() }
        }
        @JavascriptInterface fun importBackup() = runOnUiThread {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "application/json" }
            try { startActivityForResult(intent, BACKUP_RESTORE_REQUEST) } catch (_: Exception) { Toast.makeText(this@MainActivity, "File picker unavailable", Toast.LENGTH_SHORT).show() }
        }
        @JavascriptInterface fun getMediaInfo(): String = mediaInfoJson()
        @JavascriptInterface fun mediaAction(action: String) = runOnUiThread { controlMedia(action) }
        @JavascriptInterface fun openAmbientScreen() = runOnUiThread {
            try { startActivity(Intent(this@MainActivity, AmbientActivity::class.java)) }
            catch (_: Exception) { Toast.makeText(this@MainActivity, "Ambient screen unavailable", Toast.LENGTH_SHORT).show() }
        }
        @JavascriptInterface fun openPrivateDnsSettings() = runOnUiThread {
            val hostname = "dns.adguard-dns.com"
            try {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Private DNS hostname", hostname))
            } catch (_: Exception) { }
            val settingsIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Intent("android.settings.PRIVATE_DNS_SETTINGS")
            } else {
                Intent(Settings.ACTION_WIRELESS_SETTINGS)
            }
            try {
                startActivity(settingsIntent)
                val message = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
                    "Copied $hostname. Select Private DNS provider hostname and paste it."
                else "Private DNS requires Android 9 or newer."
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                Toast.makeText(this@MainActivity, "Open Settings to configure Private DNS. Android 9 or newer is required.", Toast.LENGTH_LONG).show()
                try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) { }
            }
        }

        @JavascriptInterface
        fun getStorageStats(): String {
            return try {
                val stat = android.os.StatFs(android.os.Environment.getDataDirectory().path)
                val total = stat.totalBytes.coerceAtLeast(1L)
                val available = stat.availableBytes.coerceIn(0L, total)
                val used = total - available
                val gb = 1024.0 * 1024.0 * 1024.0
                JSONObject().apply {
                    put("totalGb", String.format(Locale.US, "%.1f", total / gb))
                    put("availableGb", String.format(Locale.US, "%.1f", available / gb))
                    put("usedGb", String.format(Locale.US, "%.1f", used / gb))
                    put("percentUsed", ((used * 100.0) / total).toInt().coerceIn(0, 100))
                }.toString()
            } catch (_: Exception) {
                JSONObject().put("error", "unavailable").toString()
            }
        }

        @JavascriptInterface
        fun getInstalledApps(): String {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
            val activities = packageManager.queryIntentActivities(mainIntent, 0)
            val result = JSONArray()
            for (info in activities) {
                val packageName = info.activityInfo.packageName
                if (packageName == this@MainActivity.packageName) continue
                val item = JSONObject()
                item.put("name", info.loadLabel(packageManager).toString())
                item.put("pkg", packageName)
                result.put(item)
            }
            return result.toString()
        }

        @JavascriptInterface
        fun launchApp(packageName: String) {
            runOnUiThread {
                try {
                    val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
                    if (launchIntent != null) startActivity(launchIntent)
                    else Toast.makeText(this@MainActivity, "App cannot be opened", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "App could not be opened", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun launchCamera() = runOnUiThread { this@MainActivity.launchCamera() }

        @JavascriptInterface
        fun launchSystemApp(kind: String) = runOnUiThread { this@MainActivity.launchSystemApp(kind) }

        @JavascriptInterface
        fun openFiles() = runOnUiThread { this@MainActivity.openFiles() }

        @JavascriptInterface
        fun openSystemSettings(page: String) = runOnUiThread { launchSettings(page) }

        @JavascriptInterface
        fun setTheme(theme: String) = runOnUiThread { updateSystemBars(theme) }

        @JavascriptInterface
        fun openQrScanner() = runOnUiThread { launchCamera() }

        @JavascriptInterface
        fun ensureCameraPermission(): Boolean {
            if (checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) return true
            if (!cameraRequestPending) {
                cameraRequestPending = true
                runOnUiThread {
                    requestPermissions(arrayOf(android.Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST)
                }
            }
            return false
        }

        @JavascriptInterface
        fun setTorch(enabled: Boolean) = this@MainActivity.setTorch(enabled)

        @JavascriptInterface
        fun setWindowBrightness(percent: Int) = this@MainActivity.setWindowBrightness(percent)

        @JavascriptInterface
        fun setSystemBrightness(percent: Int) = runOnUiThread { this@MainActivity.setSystemBrightness(percent) }

        @JavascriptInterface
        fun canWriteSystemSettings(): Boolean = Settings.System.canWrite(this@MainActivity)

        @JavascriptInterface
        fun setMediaVolume(percent: Int) = this@MainActivity.setMediaVolume(percent)

        @JavascriptInterface
        fun setRingerMode(mode: String) = this@MainActivity.setRingerMode(mode)

        @JavascriptInterface
        fun hasNotificationAccess(): Boolean = isNotificationAccessEnabled()

        @JavascriptInterface
        fun refreshNotifications() = runOnUiThread { NotifBridgeService.instance?.pushNotifications() }

        @JavascriptInterface
        fun clearAllNotifications() = runOnUiThread { NotifBridgeService.instance?.clearAll() }

        @JavascriptInterface
        fun dismissNotification(key: String) = runOnUiThread { NotifBridgeService.instance?.dismiss(key) }

        @JavascriptInterface
        fun openNotification(key: String) = runOnUiThread { NotifBridgeService.instance?.open(key) }

        @JavascriptInterface
        fun payUpi(upiId: String, name: String, amount: String) {
            runOnUiThread {
                val uri = Uri.Builder().scheme("upi").authority("pay")
                    .appendQueryParameter("pa", upiId)
                    .appendQueryParameter("pn", name)
                    .appendQueryParameter("cu", "INR")
                    .apply { if (amount.isNotBlank()) appendQueryParameter("am", amount) }
                    .build()
                try {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW, uri), "Pay with UPI"))
                } catch (_: Exception) {
                    Toast.makeText(this@MainActivity, "No UPI app installed", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun dialNumber(number: String) = runOnUiThread {
            startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(number)}")))
        }
    }

    companion object {
        private const val CAMERA_PERMISSION_REQUEST = 101
        private const val BACKUP_CREATE_REQUEST = 103
        private const val BACKUP_RESTORE_REQUEST = 104
    }
}

private object ActivityManagerMemory {
    fun read(context: Context): Pair<String, String> {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        val availableGb = info.availMem / (1024.0 * 1024.0 * 1024.0)
        val totalGb = info.totalMem / (1024.0 * 1024.0 * 1024.0)
        return Pair(String.format(Locale.US, "%.1f", availableGb), String.format(Locale.US, "%.1f", totalGb))
    }
}
