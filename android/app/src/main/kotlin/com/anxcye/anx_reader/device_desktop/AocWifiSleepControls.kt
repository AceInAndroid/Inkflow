package com.anxcye.anx_reader.device_desktop

import java.io.File
import java.io.FileOutputStream
import java.util.Properties

/** Configuration only: the firmware WifiSleepController owns alarms and reconnects.
 * Constructing this adapter never invokes root. Call read only on an explicit tap.
 * The baseline lives in noBackupFilesDir, outside Flutter/cloud preferences.
 */
class AocWifiSleepControls(
    private val backup: File,
    private val firmware: String,
    private val root: (String) -> String,
) {
    private data class State(val policy: String, val delay: String) {
        init {
            require(policy == "null" || policy.toIntOrNull() != null) { "Invalid Wi-Fi policy" }
            require(delay.isEmpty() || delay.toIntOrNull() != null) { "Invalid Wi-Fi sleep delay" }
        }
    }

    fun read(): Map<String, Any> = describe(readState())

    fun apply(delayMillis: Int): Map<String, Any> {
        require(delayMillis in DELAYS) { "Unsupported Wi-Fi sleep delay" }
        val before = readState()
        // Durable backup must succeed before either system setting is touched.
        if (backup.exists()) loadOriginal() else saveOriginal(before)
        val target = State(if (delayMillis == Int.MAX_VALUE) "2" else "1", "$delayMillis")
        writeState(before, target)
        return describe(target)
    }

    fun restore(): Map<String, Any> {
        val original = loadOriginal()
        writeState(readState(), original)
        // Keep baseline until restoration has been verified. A failed delete permits retry.
        check(backup.delete()) { "Settings restored, but original backup could not be cleared; read again" }
        return describe(original)
    }

    private fun describe(state: State): Map<String, Any> = mapOf(
        "policy" to state.policy,
        "delayMillis" to (state.delay.toIntOrNull() ?: 900000),
        "delayWasUnset" to state.delay.isEmpty(),
        "hasOriginal" to backup.exists(),
    )

    private fun readState(): State {
        // Empty ordinary-shell getprop is not evidence of an unset property.
        val lines = root("""
            set -eu
            [ "${'$'}(id -u)" = 0 ]
            settings get global wifi_sleep_policy
            getprop persist.wifi.sleep.delay.ms
            printf 'END\n'
        """.trimIndent()).trim().lines()
        check(lines.size == 3 && lines[2] == "END") { "Cannot read Wi-Fi sleep configuration" }
        return State(lines[0], lines[1])
    }

    private fun writeState(before: State, target: State) {
        // Only fixed keys and validated numeric values reach su. EXIT also handles
        // a write/readback failure after the first key changed, inside the same shell.
        root("""
            set -eu
            [ "${'$'}(id -u)" = 0 ]
            [ "${'$'}(settings get global wifi_sleep_policy)" = '${before.policy}' ]
            [ "${'$'}(getprop persist.wifi.sleep.delay.ms)" = '${before.delay}' ]
            rollback() {
                trap - EXIT
                set +e
                ${policyCommand(before)}
                setprop persist.wifi.sleep.delay.ms '${before.delay}'
                if [ "${'$'}(settings get global wifi_sleep_policy)" = '${before.policy}' ] &&
                   [ "${'$'}(getprop persist.wifi.sleep.delay.ms)" = '${before.delay}' ]; then
                    echo 'Wi-Fi write failed; previous configuration restored' >&2
                else
                    echo 'Wi-Fi rollback failed; use Restore original configuration' >&2
                fi
                exit 1
            }
            trap rollback EXIT
            ${policyCommand(target)}
            setprop persist.wifi.sleep.delay.ms '${target.delay}'
            [ "${'$'}(settings get global wifi_sleep_policy)" = '${target.policy}' ]
            [ "${'$'}(getprop persist.wifi.sleep.delay.ms)" = '${target.delay}' ]
            trap - EXIT
        """.trimIndent())
    }

    private fun policyCommand(state: State) = if (state.policy == "null")
        "settings delete global wifi_sleep_policy >/dev/null"
    else "settings put global wifi_sleep_policy '${state.policy}'"

    private fun loadOriginal(): State {
        check(backup.isFile) { "No original Wi-Fi configuration saved" }
        val values = Properties().apply { backup.inputStream().use { load(it) } }
        check(values.getProperty("version") == "1" && values.getProperty("firmware") == firmware) {
            "Original Wi-Fi backup is invalid or belongs to another firmware"
        }
        return State(checkNotNull(values.getProperty("policy")), checkNotNull(values.getProperty("delay")))
    }

    private fun saveOriginal(state: State) {
        check(backup.parentFile!!.isDirectory || backup.parentFile!!.mkdirs()) { "Cannot create Wi-Fi backup directory" }
        val pending = File(backup.parentFile, backup.name + ".pending")
        val values = Properties().apply {
            setProperty("version", "1")
            setProperty("firmware", firmware)
            setProperty("policy", state.policy)
            setProperty("delay", state.delay)
        }
        FileOutputStream(pending).use { values.store(it, null); it.fd.sync() }
        check(pending.renameTo(backup)) { "Cannot retain original Wi-Fi configuration" }
    }

    companion object {
        private val DELAYS = setOf(300000, 600000, 900000, 1800000, 3600000, Int.MAX_VALUE)
    }
}
