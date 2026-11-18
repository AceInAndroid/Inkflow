import com.anxcye.anx_reader.device_desktop.AocWifiSleepControls
import java.io.File

/** Runs the production adapter with a host shell, never su or ADB. */
fun main(args: Array<String>) {
    val controls = AocWifiSleepControls(File(args[0]), args[1]) { script ->
        val process = ProcessBuilder("/bin/sh", "-c", script).start()
        val output = process.inputStream.bufferedReader().readText()
        val error = process.errorStream.bufferedReader().readText()
        check(process.waitFor() == 0) { error.ifBlank { "Host root operation failed" } }
        output
    }
    val result = when (args[2]) {
        "construct" -> emptyMap()
        "read" -> controls.read()
        "apply" -> controls.apply(args[3].toInt())
        "restore" -> controls.restore()
        else -> error("Unknown test action")
    }
    println(result)
}
