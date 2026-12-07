package com.anxcye.anx_reader.device_desktop

import android.app.Activity
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.AtomicFile
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** AOC-8R1 firmware adapter. Hardware effects still require physical validation.
 * No root invocation occurs during startup, status, package listing or HOME handling.
 * Boot/logo partition writes deliberately have no platform-channel entry point.
 */
class DeviceDesktopBridge(private val activity: Activity, private val messenger: BinaryMessenger) {
    private val channel = MethodChannel(messenger, "com.anxcye.anx_reader/device_desktop")
    private val einkControls = AocEinkControls(activity, ::root)
    private val wifiSleepControls = AocWifiSleepControls(
        File(activity.noBackupFilesDir, "aoc_wifi_sleep_original.properties"), Build.FINGERPRINT, ::root)
    private val main = Handler(Looper.getMainLooper())
    // AudioService retains the Dart engine when Android replaces the Activity.
    // Its listener remains initialized even though this bridge is a new object.
    private var flutterReady = readyEngines[messenger] == true
    private var homePending = false
    private val isAoc get() = Build.MODEL.equals("AOC-8R1", ignoreCase = true)
    private val rotationSupported get() = isAoc && Build.VERSION.SDK_INT == 30 && Build.DISPLAY == "WT82T0CN20260528"
    private val alias get() = ComponentName(activity, "${activity.packageName}.DeviceHomeAlias")
    private val pm get() = activity.packageManager
    private val stageDir: File get() {
        val files = activity.filesDir.canonicalFile
        val directory = File(files, "device_desktop")
        check(directory.canonicalFile == directory) { "Invalid device staging directory" }
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create private device staging directory" }
        return directory
    }

    private val rotationFile = AtomicFile(File(activity.noBackupFilesDir, "standby_rotation.json"))
    private val rotation = StandbyRotation(::readRotation, ::saveRotation, ::usableImage, ::stageRotationImage,
        ::applyStandby, { token -> restoreStandby(token) })
    @Volatile private var closed = false
    @Volatile private var manualRevision = 0L
    private val power by lazy { activity.getSystemService(PowerManager::class.java) }
    private var screenReceiver: BroadcastReceiver? = null
    private var folderResult: MethodChannel.Result? = null
    private var folderFiles = emptyMap<String, Uri>() // Desktop worker only.

    init {
        activeBridge?.updateScreenReceiver(false)
        activeBridge = this
        channel.setMethodCallHandler(::handle)
        if (rotationSupported) worker.execute { publishRotation() }
    }

    fun onIntent(intent: Intent?) {
        if (!isAoc || intent?.action != Intent.ACTION_MAIN ||
            !intent.hasCategory(Intent.CATEGORY_HOME) || !homeEnabled()) return
        if (flutterReady) channel.invokeMethod("homeRequested", null)
        else homePending = true
    }

    fun close() {
        closed = true
        updateScreenReceiver(false)
        folderResult?.success(null)
        folderResult = null
        if (activeBridge === this) {
            activeBridge = null
            channel.setMethodCallHandler(null)
        } else if (activeBridge?.messenger !== messenger) {
            channel.setMethodCallHandler(null)
        }
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        try {
            if (call.method in STANDBY_MANUAL_WRITES) manualRevision++
            when (call.method) {
                "initialize" -> {
                    flutterReady = true
                    readyEngines[messenger] = true
                    val pending = homePending
                    homePending = false
                    result.success(pending)
                }
                "getCapabilities" -> result.success(capabilities())
                "getDeviceStatus" -> result.success(status())
                "setHomeEnabled" -> {
                    requireAoc()
                    val enabled = call.argument<Boolean>("enabled") ?: false
                    pm.setComponentEnabledSetting(alias,
                        if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP)
                    result.success(null)
                }
                "requestDefaultHome" -> {
                    requireAoc()
                    check(homeEnabled()) { "Enable the device desktop first" }
                    val roles = activity.getSystemService(RoleManager::class.java)
                    if (Build.VERSION.SDK_INT >= 29 && roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
                        activity.startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), 8401)
                    } else activity.startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
                    result.success(null)
                }
                "listApps" -> background(result) { listApps() }
                "launchApp" -> {
                    val name = requiredString(call, "packageName")
                    val cls = requiredString(call, "className")
                    // Launch only a currently published launcher activity, not arbitrary components.
                    val component = launcherActivities().firstOrNull {
                        it.activityInfo.packageName == name && it.activityInfo.name == cls
                    }?.activityInfo ?: throw IllegalArgumentException("Application is no longer available")
                    activity.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(ComponentName(component.packageName, component.name))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
                    result.success(null)
                }
                "openAppDetails" -> {
                    activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", requiredString(call, "packageName"), null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    result.success(null)
                }
                "openSystemSettings" -> {
                    val action = when (requiredString(call, "destination")) {
                        "wifi" -> Settings.ACTION_WIFI_SETTINGS
                        "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                        "applications" -> Settings.ACTION_APPLICATION_SETTINGS
                        "home" -> Settings.ACTION_HOME_SETTINGS
                        else -> throw IllegalArgumentException("Unknown settings destination")
                    }
                    activity.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    result.success(null)
                }
                "getSleepTimeout" -> result.success(Settings.System.getInt(
                    activity.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, 600000))
                "setSleepTimeout" -> {
                    requireAoc()
                    val value = call.argument<Int>("millis") ?: 0
                    require(value in setOf(60000, 120000, 300000, 600000, 1800000, Int.MAX_VALUE)) {
                        "Unsupported sleep timeout"
                    }
                    if (!Settings.System.canWrite(activity)) {
                        activity.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:${activity.packageName}")))
                        result.error("PERMISSION_REQUIRED", "Allow system settings changes, then retry", null)
                    } else {
                        check(Settings.System.putInt(activity.contentResolver,
                            Settings.System.SCREEN_OFF_TIMEOUT, value)) { "Unable to save sleep timeout" }
                        result.success(null)
                    }
                }
                "fullRefresh" -> {
                    requireAoc()
                    // Confirmed in the stock ReinkSetting z0/d.java implementation.
                    activity.sendBroadcast(Intent("android.intent.action.WIWOOD_FULLREFRESH"))
                    result.success(null)
                }
                "getEinkSettings" -> background(result) { requireAoc(); einkControls.getEink() }
                "readWifiSleepSettings" -> background(result) { requireWifiSleep(); wifiSleepControls.read() }
                "setWifiSleepSettings" -> background(result) {
                    requireWifiSleep()
                    wifiSleepControls.apply(call.argument<Int>("delayMillis") ?: -1)
                }
                "restoreWifiSleepSettings" -> background(result) { requireWifiSleep(); wifiSleepControls.restore() }
                "setEinkSettings" -> background(result) {
                    requireAoc()
                    val patch = call.argument<Map<String, Int>>("patch") ?: emptyMap()
                    einkControls.setEink(patch)
                }
                "getLightSettings" -> background(result) { requireAoc(); einkControls.getLight() }
                "setLightSettings" -> background(result) {
                    requireAoc()
                    einkControls.setLight(call.argument<Int>("mode") ?: -1,
                        call.argument<Int>("cold"), call.argument<Int>("warm"))
                }
                "defaultLightSettings" -> background(result) { requireAoc(); einkControls.defaultLight() }
                "getFrontlights" -> background(result) { requireAoc(); getFrontlights() }
                "setFrontlight" -> background(result) {
                    requireAoc()
                    val name = requiredString(call, "name")
                    require(name in LIGHT_NAMES) { "Unknown frontlight channel" }
                    val value = call.argument<Int>("value") ?: -1
                    val maximum = readLight(name, "max_brightness")
                    require(value in 0..maximum) { "Frontlight value is out of range" }
                    root("printf '%s' $value > /sys/class/backlight/$name/brightness")
                    check(readLight(name, "brightness") == value) { "Frontlight value was not retained by the driver" }
                    null
                }
                "applyStandbyWallpaper" -> background(result) {
                    requireAoc()
                    val path = requiredString(call, "pngPath")
                    val hash = stageWallpaper(path)
                    if (rotationSupported) rotationOperation {
                        rotation.setFixed(StandbyImage(path, title(call.argument<String>("title"), path), hash))
                    } else applyStandby()
                    null
                }
                "restoreStandbyWallpaper" -> background(result) {
                    requireAoc()
                    if (rotationSupported) rotationOperation { rotation.restore(false) } else restoreStandby()
                    null
                }
                "getStandbyRotation" -> background(result) {
                    requireRotation()
                    rotation.status().toMap()
                }
                "addStandbyRotationImages" -> background(result) {
                    requireRotation()
                    val entries = call.argument<List<Map<String, String>>>("images").orEmpty()
                    val images = entries.mapNotNull { entry ->
                        val path = entry["path"] ?: return@mapNotNull null
                        runCatching { StandbyImage(path, title(entry["title"], path), verifyWallpaper(path)) }.getOrNull()
                    }
                    val old = rotation.status().images.associateBy { it.hash }
                    rotationOperation {
                        val state = rotation.add(images)
                        state.toMap() + mapOf("added" to state.images.count { old[it.hash] != it },
                            "invalid" to (entries.size - images.size))
                    }
                }
                "removeStandbyRotationImage", "startStandbyRotation", "stopStandbyRotation",
                "nextStandbyRotation", "restoreBeforeStandbyRotation" -> background(result) {
                    requireRotation()
                    rotationOperation {
                        when (call.method) {
                            "removeStandbyRotationImage" -> rotation.remove(requiredString(call, "hash"))
                            "startStandbyRotation" -> rotation.start()
                            "stopStandbyRotation" -> rotation.stop()
                            "nextStandbyRotation" -> rotation.next(false)
                            else -> rotation.restore(true)
                        }.toMap()
                    }
                }
                "pickStandbyFolder" -> {
                    requireRotation()
                    check(folderResult == null) { "A wallpaper folder picker is already open" }
                    activity.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), WALLPAPER_FOLDER_REQUEST)
                    folderResult = result
                }
                "readStandbyFolderImage" -> background(result) {
                    requireRotation()
                    folderFiles[requiredString(call, "id")]?.let { uri ->
                        runCatching {
                            activity.contentResolver.openInputStream(uri)?.use { readBounded(it, MAX_FOLDER_BYTES) }
                        }.getOrNull()
                    }
                }
                "closeStandbyFolder" -> background(result) { folderFiles = emptyMap(); null }
                else -> result.notImplemented()
            }
        } catch (error: Exception) { result.error(errorCode(error), error.message, null) }
    }

    fun onActivityResult(request: Int, code: Int, intent: Intent?) {
        if (request != WALLPAPER_FOLDER_REQUEST) return
        val result = folderResult ?: return
        folderResult = null
        val tree = intent?.data
        background(result) {
            folderFiles = emptyMap()
            if (code != Activity.RESULT_OK || tree == null) return@background null
            val id = DocumentsContract.getTreeDocumentId(tree)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
            val files = linkedMapOf<String, Uri>()
            val names = mutableListOf<Map<String, String>>()
            val cursor = activity.contentResolver.query(children, columns, null, null, null)
                ?: throw IOException("无法读取所选文件夹")
            cursor.use {
                while (it.moveToNext()) {
                    if (it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    val key = names.size.toString()
                    files[key] = DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0))
                    names.add(mapOf("id" to key, "name" to (it.getString(1) ?: "壁纸")))
                }
            }
            folderFiles = files
            names
        }
    }

    private fun requireRotation() = require(rotationSupported) { "此固件不支持待机壁纸轮换" }

    private fun <T> rotationOperation(operation: () -> T): T = try { operation() } finally { publishRotation() }

    private fun publishRotation() {
        val state = runCatching { rotation.status() }.getOrNull()
        main.post {
            if (closed || activeBridge !== this) return@post
            updateScreenReceiver(state?.enabled == true && state.error == null)
            if (flutterReady) channel.invokeMethod("standbyRotationChanged", null)
        }
    }

    private fun updateScreenReceiver(enabled: Boolean) {
        if (!enabled) {
            screenReceiver?.let(activity::unregisterReceiver)
            screenReceiver = null
        } else if (screenReceiver == null) {
            val gate = StandbyWakeGate(power.isInteractive)
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_SCREEN_OFF) gate.screenOff()
                    if (intent.action != Intent.ACTION_SCREEN_ON || !power.isInteractive) return
                    val ticket = gate.screenOn() ?: return
                    val revision = manualRevision
                    val allowed = { !closed && activeBridge === this@DeviceDesktopBridge && gate.isCurrent(ticket) &&
                        revision == manualRevision && power.isInteractive }
                    worker.execute {
                        if (allowed()) runCatching { rotationOperation { rotation.next(true, allowed) } }
                    }
                }
            }
            activity.registerReceiver(receiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            })
            screenReceiver = receiver
        }
    }

    private fun title(title: String?, path: String) = title?.trim()?.takeIf { it.isNotEmpty() }?.take(120)
        ?: File(path).nameWithoutExtension.take(120)

    private fun StandbyImage.toMap() = mapOf("path" to path, "title" to title, "hash" to hash)

    private fun RotationState.toMap(): Map<String, Any?> = mapOf(
        "images" to images.map { it.toMap() }, "current" to current?.toMap(),
        "enabled" to enabled, "error" to error, "hasBaseline" to (baseline != null), "uncertain" to pending)

    private fun readRotation(): RotationState {
        if (!rotationFile.baseFile.exists() && !File(rotationFile.baseFile.path + ".bak").exists()) return RotationState()
        val json = JSONObject(String(rotationFile.readFully(), Charsets.UTF_8))
        check(json.getInt("version") == 1 && json.getString("firmware") == Build.FINGERPRINT) { "无法读取本机轮换记录" }
        fun JSONObject.image() = StandbyImage(getString("path"), getString("title"), getString("hash"))
        fun JSONObject.string(key: String) = if (isNull(key)) null else getString(key)
        val entries = json.getJSONArray("images")
        val remaining = json.getJSONArray("remaining")
        return RotationState(List(entries.length()) { entries.getJSONObject(it).image() },
            List(remaining.length()) { remaining.getString(it) }, json.optJSONObject("current")?.image(),
            json.optJSONObject("before")?.image(), json.string("baseline"), json.getBoolean("enabled"),
            json.string("error"), json.getBoolean("pending"))
    }

    private fun saveRotation(state: RotationState) {
        val data = JSONObject().apply {
            put("version", 1); put("firmware", Build.FINGERPRINT)
            put("images", JSONArray(state.images.map { JSONObject(it.toMap()) }))
            put("remaining", JSONArray(state.remaining))
            put("current", state.current?.let { JSONObject(it.toMap()) })
            put("before", state.before?.let { JSONObject(it.toMap()) })
            put("baseline", state.baseline); put("enabled", state.enabled)
            put("error", state.error); put("pending", state.pending)
        }
        val output = rotationFile.startWrite()
        try {
            output.write(data.toString().toByteArray(Charsets.UTF_8))
            output.fd.sync()
            rotationFile.finishWrite(output)
        } catch (error: Exception) {
            rotationFile.failWrite(output)
            throw error
        }
    }

    private fun requireAoc() { require(isAoc && Build.VERSION.SDK_INT >= 30) { "This control is only supported on AOC-8R1 Android 11 or later" } }
    private fun requireWifiSleep() {
        require(isAoc && Build.VERSION.SDK_INT == 30 && Build.DISPLAY == "WT82T0CN20260528") {
            "Wi-Fi sleep control requires the inspected AOC-8R1 WT82T0CN20260528 firmware"
        }
    }
    private fun requiredString(call: MethodCall, key: String) =
        call.argument<String>(key)?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing $key")
    private fun homeEnabled() = pm.getComponentEnabledSetting(alias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    private fun capabilities(): Map<String, Any?> {
        val metrics = activity.resources.displayMetrics
        val resolved = pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        return mapOf("isAoc8r1" to isAoc, "homeEnabled" to homeEnabled(),
            "isDefaultHome" to (resolved?.activityInfo?.packageName == activity.packageName),
            "manufacturer" to Build.MANUFACTURER, "model" to Build.MODEL,
            "width" to metrics.widthPixels, "height" to metrics.heightPixels,
            "bootWallpaperSupported" to false, "standbyWallpaperVerified" to false,
            "standbyRotationSupported" to rotationSupported,
            "hardwareValidated" to false)
    }
    private fun status(): Map<String, Any?> {
        val battery = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val manager = activity.getSystemService(ConnectivityManager::class.java)
        val network = manager.getNetworkCapabilities(manager.activeNetwork)
        return mapOf("batteryPercent" to if (level >= 0 && scale > 0) level * 100 / scale else null,
            "wifiConnected" to (network?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true))
    }
    @Suppress("DEPRECATION")
    private fun launcherActivities() = pm.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .filter { it.activityInfo.exported && it.activityInfo.packageName != activity.packageName }

    private fun listApps(): List<Map<String, Any?>> = launcherActivities()
        .distinctBy { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
        .sortedBy { it.loadLabel(pm).toString().lowercase(Locale.getDefault()) }
        .map { info ->
            val drawable = info.loadIcon(pm)
            val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            drawable.setBounds(0, 0, 96, 96)
            drawable.draw(Canvas(bitmap))
            val bytes = ByteArrayOutputStream().use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                stream.toByteArray()
            }
            bitmap.recycle()
            mapOf("packageName" to info.activityInfo.packageName,
                "className" to info.activityInfo.name, "label" to info.loadLabel(pm).toString(), "icon" to bytes)
        }

    private fun getFrontlights() = LIGHT_NAMES.mapNotNull { name ->
        val directory = File("/sys/class/backlight/$name")
        if (!directory.exists()) null else mapOf("name" to name,
            "value" to readLight(name, "brightness"), "maxValue" to readLight(name, "max_brightness"))
    }
    private fun readLight(name: String, leaf: String): Int {
        require(name in LIGHT_NAMES && leaf in setOf("brightness", "max_brightness"))
        val path = "/sys/class/backlight/$name/$leaf"
        return try { File(path).readText().trim().toInt() }
        catch (_: IOException) { root("cat $path").trim().toInt() }
    }

    private fun wallpaperFile(path: String): File {
        val file = File(path).canonicalFile
        val files = activity.filesDir.canonicalFile
        val workshop = File(files, "wallpaper_workshop")
        require(workshop.canonicalFile == workshop) { "Invalid workshop directory" }
        require(file.path.startsWith(workshop.path + File.separator)) {
            "Apply a saved wallpaper from the local workshop"
        }
        require(file.isFile && file.length() in 8..MAX_WALLPAPER_BYTES.toLong()) { "壁纸文件已损坏或丢失" }
        return file
    }

    private fun usableImage(image: StandbyImage) = runCatching { wallpaperFile(image.path) }.isSuccess

    private fun readBounded(stream: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            require(out.size() + count <= max) { "壁纸超出大小限制" }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun decodeWallpaper(path: String, expected: String? = null): Pair<String, Bitmap> {
        val bytes = wallpaperFile(path).inputStream().use { readBounded(it, MAX_WALLPAPER_BYTES) }
        require(bytes.size >= 8) { "Invalid wallpaper file" }
        val signature = bytes.copyOfRange(0, 8)
        require(signature.contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))) { "Wallpaper must be PNG" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth == 1440 && bounds.outHeight == 1920) { "Standby wallpaper must be 1440 × 1920" }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        require(expected == null || expected == hash) { "轮换文件内容已变化" }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalArgumentException("Cannot decode PNG")
        return hash to bitmap
    }

    private fun verifyWallpaper(path: String): String {
        val (hash, bitmap) = decodeWallpaper(path)
        bitmap.recycle()
        return hash
    }

    private fun stageWallpaper(path: String): String {
        val (hash, bitmap) = decodeWallpaper(path)
        renderStagedWallpaper(bitmap)
        return hash
    }

    private fun stageRotationImage(image: StandbyImage): Boolean {
        val bitmap = try { decodeWallpaper(image.path, image.hash).second }
        catch (_: IllegalArgumentException) { return false }
        catch (_: IOException) { return false }
        renderStagedWallpaper(bitmap)
        return true
    }

    private fun renderStagedWallpaper(bitmap: Bitmap) {
        try {
            for ((name, caption) in WALLPAPERS) {
                val output = if (caption.isEmpty()) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, true).also {
                    val canvas = Canvas(it)
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
                    canvas.drawRect(0f, 1800f, 1440f, 1920f, paint)
                    paint.color = Color.BLACK
                    paint.textSize = 46f
                    paint.textAlign = Paint.Align.CENTER
                    canvas.drawText(caption, 720f, 1870f, paint)
                }
                // This firmware's /vendor/media standby PNGs use panel coordinates:
                // 1920 × 1440, with portrait content rotated 90° counterclockwise.
                val panel = Bitmap.createBitmap(output, 0, 0, output.width, output.height,
                    Matrix().apply { setRotate(-90f) }, false)
                try {
                    File(stageDir, name).outputStream().use { stream ->
                        check(panel.compress(Bitmap.CompressFormat.PNG, 100, stream)) { "Cannot stage wallpaper" }
                    }
                } finally {
                    if (panel !== output) panel.recycle()
                    if (output !== bitmap) output.recycle()
                }
            }
        } finally { bitmap.recycle() }
    }

    // Fixed target allowlist, private staging, original backups and transaction rollback.
    // The firmware's actual PNG load/SELinux behavior remains pending physical verification.
    private fun applyStandby(token: String? = null, automatic: Boolean = false) {
        val dir = shellQuote(stageDir.canonicalPath)
        val capture = shellQuote(token.orEmpty())
        if (token != null || automatic) {
            // Magisk 31.1's daemon rejects missing grants without an approval prompt.
            // Do not call su for automatic writes if the installed binary differs.
            check(runCommand(listOf("su", "-v"), false).trim() == "31.1:MAGISKSU") {
                "自动轮换要求 Magisk 31.1，并提前授予 Anx Reader Root 权限"
            }
        }
        wallpaperRoot("""
            set -eu
            d=$dir
            token=$capture
            mkdir -p "${'$'}d/previous"
            for n in $WALLPAPER_NAMES; do
              test ! -L /data/misc/${'$'}n || { echo 'Unexpected wallpaper symlink; no files changed' >&2; exit 1; }
            done
            if [ ! -f "${'$'}d/original/ready" ]; then
              rm -rf "${'$'}d/original.pending"
              mkdir "${'$'}d/original.pending"
              for n in $WALLPAPER_NAMES; do
                if [ -f /data/misc/${'$'}n ]; then
                  cp -p /data/misc/${'$'}n "${'$'}d/original.pending/${'$'}n"
                  cmp /data/misc/${'$'}n "${'$'}d/original.pending/${'$'}n"
                else
                  touch "${'$'}d/original.pending/${'$'}n.absent"
                fi
              done
              ( cd "${'$'}d/original.pending"
                for n in $WALLPAPER_NAMES; do
                  if [ -f "${'$'}n" ]; then sha256sum "${'$'}n"; else sha256sum "${'$'}n.absent"; fi
                done > SHA256SUMS
              )
              touch "${'$'}d/original.pending/ready"
              rm -rf "${'$'}d/original"
              mv "${'$'}d/original.pending" "${'$'}d/original"
            fi
            ( cd "${'$'}d/original"; sha256sum -c SHA256SUMS )
            for n in $WALLPAPER_NAMES; do
              rm -f "${'$'}d/previous/${'$'}n" "${'$'}d/previous/${'$'}n.absent"
              if [ -f /data/misc/${'$'}n ]; then cp -p /data/misc/${'$'}n "${'$'}d/previous/${'$'}n"; else touch "${'$'}d/previous/${'$'}n.absent"; fi
            done
            if [ -n "${'$'}token" ]; then
              pending="${'$'}d/rotation.pending"
              rm -rf "${'$'}pending"
              cp -Rp "${'$'}d/previous" "${'$'}pending"
              printf '%s' "${'$'}token" > "${'$'}pending/ready"
              ( cd "${'$'}pending"
                for n in $WALLPAPER_NAMES; do
                  if [ -f "${'$'}n" ]; then sha256sum "${'$'}n"; else sha256sum "${'$'}n.absent"; fi
                done > SHA256SUMS
                sha256sum -c SHA256SUMS
              )
              rm -rf "${'$'}d/rotation-original"
              mv "${'$'}pending" "${'$'}d/rotation-original"
            fi
            rollback() {
              failure=${'$'}?
              trap - EXIT
              set +e
              restored=1
              for n in $WALLPAPER_NAMES; do
                if [ -f "${'$'}d/previous/${'$'}n.absent" ]; then
                  rm -f /data/misc/${'$'}n || restored=0
                  test ! -e /data/misc/${'$'}n || restored=0
                else
                  cp -p "${'$'}d/previous/${'$'}n" /data/misc/${'$'}n || restored=0
                  restorecon /data/misc/${'$'}n || restored=0
                  cmp "${'$'}d/previous/${'$'}n" /data/misc/${'$'}n || restored=0
                fi
                rm -f /data/misc/.anx-${'$'}n
              done
              if [ "${'$'}restored" = 1 ]; then echo 'Wallpaper update failed; previous files restored' >&2; else echo 'Wallpaper update failed and rollback was incomplete; original backup retained' >&2; fi
              exit "${'$'}failure"
            }
            trap rollback EXIT
            for n in $WALLPAPER_NAMES; do
              rm -f /data/misc/.anx-${'$'}n
              cp "${'$'}d/${'$'}n" /data/misc/.anx-${'$'}n
              chown 1000:1000 /data/misc/.anx-${'$'}n
              chmod 0644 /data/misc/.anx-${'$'}n
              restorecon /data/misc/.anx-${'$'}n
              mv -f /data/misc/.anx-${'$'}n /data/misc/${'$'}n
              restorecon /data/misc/${'$'}n
              cmp "${'$'}d/${'$'}n" /data/misc/${'$'}n
            done
            trap - EXIT
        """.trimIndent())
    }

    private fun restoreStandby(token: String? = null) {
        val dir = shellQuote(stageDir.canonicalPath)
        val capture = shellQuote(token.orEmpty())
        wallpaperRoot("""
            set -eu
            d=$dir
            token=$capture
            base="${'$'}d/original"
            if [ -n "${'$'}token" ]; then
              base="${'$'}d/rotation-original"
              test -f "${'$'}base/ready" && test "${'$'}(cat "${'$'}base/ready")" = "${'$'}token" || {
                echo '没有本次轮换的有效备份，未修改壁纸' >&2; exit 1;
              }
            fi
            test -f "${'$'}base/ready" || { echo 'No original standby backup is available' >&2; exit 1; }
            ( cd "${'$'}base"; sha256sum -c SHA256SUMS )
            mkdir -p "${'$'}d/previous"
            for n in $WALLPAPER_NAMES; do
              test ! -L /data/misc/${'$'}n || { echo 'Unexpected wallpaper symlink; no files changed' >&2; exit 1; }
              test -f "${'$'}base/${'$'}n" || test -f "${'$'}base/${'$'}n.absent" || { echo 'Original backup is incomplete; no files changed' >&2; exit 1; }
              rm -f "${'$'}d/previous/${'$'}n" "${'$'}d/previous/${'$'}n.absent"
              if [ -f /data/misc/${'$'}n ]; then cp -p /data/misc/${'$'}n "${'$'}d/previous/${'$'}n"; else touch "${'$'}d/previous/${'$'}n.absent"; fi
            done
            rollback() {
              failure=${'$'}?
              trap - EXIT
              set +e
              restored=1
              for n in $WALLPAPER_NAMES; do
                if [ -f "${'$'}d/previous/${'$'}n.absent" ]; then
                  rm -f /data/misc/${'$'}n || restored=0
                  test ! -e /data/misc/${'$'}n || restored=0
                else
                  cp -p "${'$'}d/previous/${'$'}n" /data/misc/${'$'}n || restored=0
                  restorecon /data/misc/${'$'}n || restored=0
                  cmp "${'$'}d/previous/${'$'}n" /data/misc/${'$'}n || restored=0
                fi
                rm -f /data/misc/.anx-${'$'}n
              done
              if [ "${'$'}restored" = 1 ]; then echo 'Wallpaper restore failed; previous files restored' >&2; else echo 'Wallpaper restore failed and rollback was incomplete; original backup retained' >&2; fi
              exit "${'$'}failure"
            }
            trap rollback EXIT
            for n in $WALLPAPER_NAMES; do
              if [ -f "${'$'}base/${'$'}n.absent" ]; then
                rm -f /data/misc/${'$'}n
                test ! -e /data/misc/${'$'}n
              else
                rm -f /data/misc/.anx-${'$'}n
                cp -p "${'$'}base/${'$'}n" /data/misc/.anx-${'$'}n
                restorecon /data/misc/.anx-${'$'}n
                mv -f /data/misc/.anx-${'$'}n /data/misc/${'$'}n
                restorecon /data/misc/${'$'}n
                cmp "${'$'}base/${'$'}n" /data/misc/${'$'}n
              fi
            done
            trap - EXIT
        """.trimIndent())
    }

    private fun background(result: MethodChannel.Result, action: () -> Any?) {
        worker.execute {
            try {
                val value = action()
                main.post { result.success(value) }
            } catch (error: Exception) {
                main.post { result.error(errorCode(error), error.message, null) }
            }
        }
    }

    private fun root(command: String): String = runCommand(listOf("su", "-c", command), false)

    private fun wallpaperRoot(command: String): String = runCommand(listOf("su", "-c", command), true)

    private fun runCommand(args: List<String>, wallpaper: Boolean): String {
        val process = ProcessBuilder(args).start()
        process.outputStream.close()
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val stdout = drainOutput(process.inputStream, out)
        val stderr = drainOutput(process.errorStream, err)
        try {
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                if (wallpaper) throw StandbyStateUnknown("写入超时，待机壁纸状态未知。请检查后重试。")
                throw IOException("Root operation timed out; file state is unknown. Check the result before retrying")
            }
            stdout.join(1000)
            stderr.join(1000)
            val error = err.toString().trim()
            if (wallpaper && process.exitValue() != 0 && error.contains("rollback was incomplete")) {
                throw StandbyStateUnknown("待机壁纸回退未完成，原始备份仍保留。请手动恢复。")
            }
            check(process.exitValue() == 0) { error.ifEmpty { "Root permission denied or firmware operation failed" } }
            return out.toString()
        } finally {
            if (process.isAlive) process.destroyForcibly()
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }
            runCatching { process.outputStream.close() }
        }
    }

    /** Keep at most 16 KiB per pipe while continuing to drain, avoiding deadlock/OOM. */
    private fun drainOutput(stream: InputStream, output: ByteArrayOutputStream) = Thread {
        try {
            stream.use {
                val buffer = ByteArray(4096)
                while (true) {
                    val count = it.read(buffer)
                    if (count < 0) break
                    val retained = minOf(count, 16384 - output.size())
                    if (retained > 0) output.write(buffer, 0, retained)
                }
            }
        } catch (_: IOException) { /* Process termination closes the pipe. */ }
    }.apply { isDaemon = true; start() }

    private fun shellQuote(value: String) = "'" + value.replace("'", "'\\''") + "'"
    private fun errorCode(error: Exception) = when (error) {
        is IllegalArgumentException -> "UNSUPPORTED_OR_INVALID"
        is SecurityException -> "PERMISSION_REQUIRED"
        else -> "DEVICE_OPERATION_FAILED"
    }

    companion object {
        // A replacing Activity may attach before a previous transaction finishes.
        private val worker = Executors.newSingleThreadExecutor()
        @Volatile private var activeBridge: DeviceDesktopBridge? = null
        private const val WALLPAPER_FOLDER_REQUEST = 8402
        private const val MAX_FOLDER_BYTES = 4 * 1024 * 1024
        private const val MAX_WALLPAPER_BYTES = 32 * 1024 * 1024
        private val STANDBY_MANUAL_WRITES = setOf("startStandbyRotation", "stopStandbyRotation", "nextStandbyRotation",
            "restoreBeforeStandbyRotation", "applyStandbyWallpaper", "restoreStandbyWallpaper", "removeStandbyRotationImage")
        private val readyEngines = WeakHashMap<BinaryMessenger, Boolean>()
        private val LIGHT_NAMES = listOf("backlight", "backlight1")
        private val WALLPAPERS = linkedMapOf("standby.png" to "", "standby_charge.png" to "充电中 · Charging", "standby_lowpower.png" to "电量不足 · Low battery")
        private const val WALLPAPER_NAMES = "standby.png standby_charge.png standby_lowpower.png"
    }
}
