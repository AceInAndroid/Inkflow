package com.anxcye.anx_reader.device_desktop

import android.app.Activity
import android.content.ContentValues
import android.net.Uri
import android.provider.Settings

/** Interfaces inspected in this AOC firmware's WeSystemUI. Never targets other apps. */
internal class AocEinkControls(private val activity: Activity, private val root: (String) -> String) {
    private val resolver get() = activity.contentResolver
    private val selection = "package_name = ?"
    private val args get() = arrayOf(activity.packageName)
    private val uri = Uri.parse("content://com.android.systemui.eink/einksettings")
    private val updateUri = Uri.parse("content://com.android.systemui.eink/einksettingsupdate")
    private val ranges = linkedMapOf(
        "app_darker" to 0..100, "app_lighter" to 0..100,
        "refresh_mode" to 0..13, "refresh_mode_hd" to 0..1,
        "app_bleach_mode" to 0..1, "app_bleach_text_plus" to 0..1,
        "app_bleach_icon_color" to 0..255, "app_bleach_cover_color" to 0..150,
        "app_bleach_bg_color" to 0..255,
        "is_dpi_setting" to 0..1, "app_dpi" to 120..640)

    fun getEink(): Map<String, Int> {
        resolver.query(uri, ranges.keys.toTypedArray(), selection, args, null).use { cursor ->
            check(cursor != null && cursor.moveToFirst()) { "No firmware EINK profile for Anx Reader; open Anx once before retrying" }
            return ranges.keys.associateWith { cursor.getInt(cursor.getColumnIndexOrThrow(it)) }
        }
    }

    fun setEink(patch: Map<String, Int>): Map<String, Int> {
        require(patch.isNotEmpty() && patch.keys.all { it in ranges }) { "Unknown EINK control" }
        patch.forEach { (key, value) -> require(value in ranges.getValue(key)) { "Invalid $key" } }
        require(patch["refresh_mode"] == null || patch["refresh_mode"] in setOf(0, 7, 13)) { "Unknown refresh mode" }
        val before = getEink()
        val next = before + patch
        require(next.getValue("is_dpi_setting") == 0 || next.getValue("app_dpi") in 120..640) { "Choose a valid DPI before enabling custom DPI" }
        require(next.getValue("refresh_mode_hd") == 0 || next.getValue("refresh_mode") == 7) { "256 gray requires normal refresh" }
        // Vendor DPI changes can recreate the Activity, so handle this only on explicit Apply.
        val dpiChanged = patch.keys.any { it == "app_dpi" || it == "is_dpi_setting" }
        fun update(values: Map<String, Int>) {
            val content = ContentValues()
            values.forEach { (key, value) -> content.put(key, value) }
            check(resolver.update(uri, content, selection, args) == 1) { "EINK profile was not saved" }
        }
        fun apply(values: Map<String, Int>, previous: Map<String, Int>) {
            if (dpiChanged) {
                val dpi = if (values.getValue("is_dpi_setting") == 1) values.getValue("app_dpi") else -1
                val oldDpi = if (previous.getValue("is_dpi_setting") == 1) previous.getValue("app_dpi") else -1
                val apk = "'" + activity.applicationInfo.sourceDir.replace("'", "'\\''") + "'"
                root("CLASSPATH=$apk app_process /system/bin com.anxcye.anx_reader.device_desktop.AocDpiCommand $oldDpi $dpi")
            }
            // Same provider path used by the firmware when the foreground app changes.
            resolver.query(updateUri, null, selection, args, null).use { cursor ->
                check(cursor != null && cursor.moveToFirst()) { "Firmware did not activate the EINK profile" }
            }
        }
        try {
            update(patch)
            apply(next, before)
            val saved = getEink()
            check(patch.all { saved[it.key] == it.value }) { "EINK profile verification failed" }
            return saved
        } catch (error: Exception) {
            try { update(before); apply(before, next) }
            catch (rollback: Exception) { throw IllegalStateException("EINK change failed (${error.cause?.message ?: error.message}); restore failed (${rollback.cause?.message ?: rollback.message})", rollback) }
            throw error
        }
    }

    // Exact stock non-linear brightness table; index 0 is explicitly off in SystemUI.
    private val levels = intArrayOf(0, 12, 18, 20, 24, 30, 35, 40, 46, 56, 66, 76, 87, 90, 104, 118, 134, 142, 162, 184, 192, 202, 212, 222, 232, 255)
    private fun get(key: String, fallback: Int = 0) = Settings.System.getInt(resolver, key, fallback)
    private fun level(raw: Int) = levels.indexOfLast { raw >= it }.coerceAtLeast(0)
    private fun resource(name: String): Int {
        val resources = activity.packageManager.getResourcesForApplication("com.android.systemui")
        val id = resources.getIdentifier(name, "integer", "com.android.systemui")
        check(id != 0) { "Unsupported SystemUI brightness presets" }
        return resources.getInteger(id).also { require(it in levels.indices) }
    }
    private val lightKeys = listOf("screen_brightness", "screen_brightness1", "screen_brightness_mode_status",
        "screen_brightness_cold_custom", "screen_brightness_warm_custom")

    fun getLight(): Map<String, Any> = mapOf(
        "mode" to get("screen_brightness_mode_status"),
        "cold" to level(get("screen_brightness1")), "warm" to level(get("screen_brightness")),
        "maxLevel" to levels.lastIndex,
        "customCold" to get("screen_brightness_cold_custom").coerceIn(levels.indices),
        "customWarm" to get("screen_brightness_warm_custom").coerceIn(levels.indices))

    fun setLight(mode: Int, cold: Int?, warm: Int?): Map<String, Any> {
        require(mode in 0..3) { "Unknown light preset" }
        require((cold == null) == (warm == null)) { "Supply both light channels" }
        if (cold != null && warm != null) require(mode == 0 && cold in levels.indices && warm in levels.indices) { "Invalid custom light levels" }
        val before = lightKeys.associateWith { Settings.System.getString(resolver, it) }
        val hardware = root("cat /sys/class/backlight/backlight/brightness /sys/class/backlight/backlight1/brightness")
            .trim().split(Regex("\\s+")).map { it.toInt() }
        check(hardware.size == 2 && hardware.all { it in 0..255 }) { "Unsupported frontlight channels" }
        fun applyHardware(warmRaw: Int, coldRaw: Int) {
            require(warmRaw in 0..255 && coldRaw in 0..255)
            val actual = root("printf '%s' $warmRaw > /sys/class/backlight/backlight/brightness && " +
                "printf '%s' $coldRaw > /sys/class/backlight/backlight1/brightness && " +
                "cat /sys/class/backlight/backlight/brightness /sys/class/backlight/backlight1/brightness")
                .trim().split(Regex("\\s+")).map { it.toInt() }
            check(actual == listOf(warmRaw, coldRaw)) { "Frontlight driver did not retain the requested levels" }
        }
        fun put(key: String, value: Int) {
            require(key in lightKeys)
            // Modern apps cannot write the vendor's private settings via Settings.System.
            // Reuse the explicit-operation root boundary; only fixed keys and integers enter shell.
            root("settings put system $key $value")
            check(get(key, Int.MIN_VALUE) == value) { "Unable to save $key" }
        }
        val pair = when (mode) {
            0 -> (cold ?: get("screen_brightness_cold_custom")) to (warm ?: get("screen_brightness_warm_custom"))
            1 -> resource("quick_settings_brightness_cold_off") to resource("quick_settings_brightness_warm_off")
            2 -> resource("quick_settings_brightness_cold_day") to resource("quick_settings_brightness_warm_day")
            else -> resource("quick_settings_brightness_cold_night") to resource("quick_settings_brightness_warm_night")
        }
        require(pair.first in levels.indices && pair.second in levels.indices)
        try {
            // Match the stock preset transition: remember custom levels before leaving custom.
            if (get("screen_brightness_mode_status") == 0 && mode != 0) {
                put("screen_brightness_cold_custom", level(get("screen_brightness1")))
                put("screen_brightness_warm_custom", level(get("screen_brightness")))
            }
            if (mode == 0 && cold != null) {
                put("screen_brightness_cold_custom", pair.first)
                put("screen_brightness_warm_custom", pair.second)
            }
            put("screen_brightness_mode_status", mode)
            put("screen_brightness1", levels[pair.first])
            put("screen_brightness", levels[pair.second])
            check(get("screen_brightness1") == levels[pair.first] && get("screen_brightness") == levels[pair.second]) { "Light settings verification failed" }
            // Android's screen-brightness path clamps warm=0 to 10 on this firmware.
            // Match both effective channels as well as settings, so Off actually reaches zero.
            applyHardware(levels[pair.second], levels[pair.first])
            return getLight()
        } catch (error: Exception) {
            try {
                before.forEach { (key, value) ->
                    if (value == null) root("settings delete system $key")
                    else put(key, value.toInt())
                }
                applyHardware(hardware[0], hardware[1])
            }
            catch (rollback: Exception) { throw IllegalStateException("Light change failed (${error.message}); restore failed (${rollback.message})", rollback) }
            throw error
        }
    }

    fun defaultLight(): Map<String, Any> = setLight(0, resource("def_screen_cold_brightness"), resource("def_screen_brightness"))
}
