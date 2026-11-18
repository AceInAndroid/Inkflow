package com.anxcye.anx_reader.device_desktop

import android.app.Activity
import android.app.role.RoleManager
import android.content.ComponentName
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
import android.provider.Settings
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** AOC-8R1 firmware adapter. Hardware effects still require physical validation.
 * No root invocation occurs during startup, status, package listing or HOME handling.
 * Boot/logo partition writes deliberately have no platform-channel entry point.
 */
class DeviceDesktopBridge(private val activity: Activity, private val messenger: BinaryMessenger) {
    private val channel = MethodChannel(messenger, "com.anxcye.anx_reader/device_desktop")
    private val worker = Executors.newSingleThreadExecutor()
    private val einkControls = AocEinkControls(activity, ::root)
    private val wifiSleepControls = AocWifiSleepControls(
        File(activity.noBackupFilesDir, "aoc_wifi_sleep_original.properties"), Build.FINGERPRINT, ::root)
    private val main = Handler(Looper.getMainLooper())
    // AudioService retains the Dart engine when Android replaces the Activity.
    // Its listener remains initialized even though this bridge is a new object.
    private var flutterReady = readyEngines[messenger] == true
    private var homePending = false
    private val isAoc get() = Build.MODEL.equals("AOC-8R1", ignoreCase = true)
    private val alias get() = ComponentName(activity, "${activity.packageName}.DeviceHomeAlias")
    private val pm get() = activity.packageManager
    private val stageDir: File get() {
        val files = activity.filesDir.canonicalFile
        val directory = File(files, "device_desktop")
        check(directory.canonicalFile.parentFile == files) { "Invalid device staging directory" }
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create private device staging directory" }
        return directory
    }

    init { channel.setMethodCallHandler(::handle) }

    fun onIntent(intent: Intent?) {
        if (!isAoc || intent?.action != Intent.ACTION_MAIN ||
            !intent.hasCategory(Intent.CATEGORY_HOME) || !homeEnabled()) return
        if (flutterReady) channel.invokeMethod("homeRequested", null)
        else homePending = true
    }

    fun close() {
        channel.setMethodCallHandler(null)
        worker.shutdown()
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        try {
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
                    stageWallpaper(requiredString(call, "pngPath"))
                    applyStandby()
                    null
                }
                "restoreStandbyWallpaper" -> background(result) {
                    requireAoc()
                    restoreStandby()
                    null
                }
                else -> result.notImplemented()
            }
        } catch (error: Exception) { result.error(errorCode(error), error.message, null) }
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

    private fun stageWallpaper(path: String) {
        val file = File(path).canonicalFile
        val files = activity.filesDir.canonicalFile
        val workshop = File(files, "wallpaper_workshop").canonicalFile
        require(workshop.parentFile == files) { "Invalid workshop directory" }
        require(file.path.startsWith(workshop.path + File.separator)) {
            "Apply a saved wallpaper from the local workshop"
        }
        require(file.isFile && file.length() in 8..(32L * 1024 * 1024)) { "Invalid wallpaper file" }
        // Snapshot app-owned input before decoding, so a replaced source cannot alter
        // dimensions between the header probe and the bitmap allocation.
        val bytes = file.inputStream().use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                require(out.size() + count <= 32 * 1024 * 1024) { "Wallpaper exceeds 32 MB" }
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        }
        require(bytes.size in 8..(32 * 1024 * 1024)) { "Invalid wallpaper file" }
        val signature = bytes.copyOfRange(0, 8)
        require(signature.contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))) { "Wallpaper must be PNG" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth == 1440 && bounds.outHeight == 1920) { "Standby wallpaper must be 1440 × 1920" }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalArgumentException("Cannot decode PNG")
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
    private fun applyStandby() {
        val dir = shellQuote(stageDir.canonicalPath)
        root("""
            set -eu
            d=$dir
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

    private fun restoreStandby() {
        val dir = shellQuote(stageDir.canonicalPath)
        root("""
            set -eu
            d=$dir
            test -f "${'$'}d/original/ready" || { echo 'No original standby backup is available' >&2; exit 1; }
            ( cd "${'$'}d/original"; sha256sum -c SHA256SUMS )
            mkdir -p "${'$'}d/previous"
            for n in $WALLPAPER_NAMES; do
              test ! -L /data/misc/${'$'}n || { echo 'Unexpected wallpaper symlink; no files changed' >&2; exit 1; }
              test -f "${'$'}d/original/${'$'}n" || test -f "${'$'}d/original/${'$'}n.absent" || { echo 'Original backup is incomplete; no files changed' >&2; exit 1; }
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
              if [ -f "${'$'}d/original/${'$'}n.absent" ]; then
                rm -f /data/misc/${'$'}n
                test ! -e /data/misc/${'$'}n
              else
                rm -f /data/misc/.anx-${'$'}n
                cp -p "${'$'}d/original/${'$'}n" /data/misc/.anx-${'$'}n
                restorecon /data/misc/.anx-${'$'}n
                mv -f /data/misc/.anx-${'$'}n /data/misc/${'$'}n
                restorecon /data/misc/${'$'}n
                cmp "${'$'}d/original/${'$'}n" /data/misc/${'$'}n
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

    private fun root(command: String): String {
        val process = ProcessBuilder("su", "-c", command).start()
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val stdout = drainOutput(process.inputStream, out)
        val stderr = drainOutput(process.errorStream, err)
        try {
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                throw IOException("Root operation timed out; file state is unknown. Check the result before retrying")
            }
            stdout.join(1000)
            stderr.join(1000)
            check(process.exitValue() == 0) { err.toString().trim().ifEmpty { "Root permission denied or firmware operation failed" } }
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
        private val readyEngines = WeakHashMap<BinaryMessenger, Boolean>()
        private val LIGHT_NAMES = listOf("backlight", "backlight1")
        private val WALLPAPERS = linkedMapOf("standby.png" to "", "standby_charge.png" to "充电中 · Charging", "standby_lowpower.png" to "电量不足 · Low battery")
        private const val WALLPAPER_NAMES = "standby.png standby_charge.png standby_lowpower.png"
    }
}
