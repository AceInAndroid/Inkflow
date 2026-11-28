package com.aceinandroid.inkflow

import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.min

/**
 * Diagnostic collector, NOT a reading/stability acceptance test. Synthetic buffers only.
 * Run alone with NativeReaderStabilityRunner. Reports survive in the REAL target cache;
 * bootstrap data is disposable. Never reads a book, provider config, user prefs or network.
 * Raw allocated/size/free bytes and resident KiB remain separate, including zeros.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 31)
class NativeHeapCollectorProbeTest {
    @Test
    fun collectRawCountersThroughSamplingControlsAndBitmapReuse() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("exerciseNativeHeapCollectorProbe") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        check(instrumentation is NativeReaderStabilityRunner) { "isolated_runner_required" }
        val runId = args.getString("heapProbeRunId") ?: UUID.randomUUID().toString()
        require(UUID.fromString(runId).toString() == runId) { "invalid_probe_id" }
        val durationSeconds = args.getString("heapProbeDurationSeconds")?.toLong() ?: 540L
        require(durationSeconds in 480..900) { "probe_duration_out_of_range" }
        val bootstrap = ReaderStabilityMount.bootstrap
        val root = File(bootstrap.baseContext.cacheDir, "native-heap-collector-$runId")
        check(!root.exists() && root.mkdirs()) { "probe_report_already_exists" }
        val started = SystemClock.elapsedRealtime()
        val samplesFile = File(root, "samples.jsonl")
        val controls = JSONArray()
        val summary = JSONObject()
            .put("schemaVersion", 1).put("runId", runId)
            .put("claim", "diagnostic_raw_counter_reproduction_not_reader_acceptance")
            .put("requestedDurationSeconds", durationSeconds)
            .put("allocatedUnit", "bytes").put("memoryInfoUnit", "KiB")
            .put("residentMetricsAreNotAllocatedBytes", true)
            .put("controls", controls)
        val provenance = JSONObject()
            .put("schemaVersion", 1).put("runId", runId)
            .put("sdkInt", Build.VERSION.SDK_INT).put("fingerprint", Build.FINGERPRINT)
            .put("abis", JSONArray(Build.SUPPORTED_ABIS.toList()))
            .put("pid", Process.myPid()).put("processName", android.app.Application.getProcessName())
            .put("runnerClass", instrumentation.javaClass.name)
            .put("targetPackage", bootstrap.baseContext.packageName)
            .put("startedEpochMs", System.currentTimeMillis())
            .put("startedElapsedRealtimeMs", started).put("startedUptimeMs", SystemClock.uptimeMillis())
            .put("reuseBitmapBytes", 1024 * 256 * 4).put("reuseMinimumIntervalMs", 40)
            .put("samplingOnlyDurationMs", 20_000)
            .put("allocatorOptionsChanged", false).put("usesReaderOrModel", false)
            .put("bootstrapRootName", bootstrap.root.name)
            .put("loadedLibc", loadedLibc())
            .put("scudoEnvironment", allocatorEnvironment("SCUDO_OPTIONS"))
            .put("gwpAsanEnvironment", allocatorEnvironment("GWP_ASAN_OPTIONS"))
            .put("effectiveAllocatorRuntimeConfig", "not_exposed_by_public_java_api")
            .put("allocatedSizeFreeIndependence", "same_mallinfo_accounting_not_independent")
            .put("apiReference", "https://developer.android.com/reference/android/os/Debug")
            .put("memoryInfoReference", "https://developer.android.com/reference/android/os/Debug.MemoryInfo")
        // Do not use getProcessMemoryInfo for another PID or read maps/path names.
        File(root, "provenance.json").writeText(provenance.toString(2))
        var sampleCount = 0
        var loops = 0L
        var firstZeroMs: Long? = null
        var zeroLiveSamples = 0
        var baselineFirst: JSONObject? = null
        var baselineLast: JSONObject? = null
        var failureClass: String? = null
        var cleanupFailureClass: String? = null
        var minimumAllocated = Long.MAX_VALUE
        var maximumAllocated = Long.MIN_VALUE
        val writer = samplesFile.bufferedWriter()
        fun sample(phase: String, bitmap: Bitmap? = null): JSONObject {
            val value = collect(phase, started, loops, bitmap)
                .put("sequence", sampleCount++)
            val allocated = value.getLong("nativeAllocatedBytes")
            minimumAllocated = minOf(minimumAllocated, allocated)
            maximumAllocated = maxOf(maximumAllocated, allocated)
            if (allocated == 0L) {
                if (firstZeroMs == null) firstZeroMs = value.getLong("elapsedMs")
                if (bitmap != null && value.getInt("nativePssKiB") > 0 &&
                    value.getBoolean("liveBitmapPixelVerified")) zeroLiveSamples++
            }
            writer.append(value.toString()).append('\n')
            writer.flush()
            return value
        }
        fun calibration(name: String, width: Int, height: Int): JSONObject {
            val before = sample("${name}_before")
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val live: JSONObject
            try {
                bitmap.eraseColor(COLOR)
                live = sample("${name}_live", bitmap)
            } finally {
                bitmap.recycle()
            }
            val after = sample("${name}_released")
            return JSONObject().put("name", name)
                .put("bufferBytes", width.toLong() * height * 4)
                .put("allocatedDeltaBytes", live.getLong("nativeAllocatedBytes") - before.getLong("nativeAllocatedBytes"))
                .put("nativePssDeltaKiB", live.getInt("nativePssKiB") - before.getInt("nativePssKiB"))
                .put("nativePrivateDirtyDeltaKiB", live.getInt("nativePrivateDirtyKiB") - before.getInt("nativePrivateDirtyKiB"))
                .put("pixelVerified", live.getBoolean("liveBitmapPixelVerified"))
                .put("beforeSequence", before.getInt("sequence"))
                .put("liveSequence", live.getInt("sequence"))
                .put("releasedSequence", after.getInt("sequence"))
                .also { controls.put(it) }
        }
        try {
            val initial = calibration("initial_8MiB", 2048, 1024)
            val initialPositive = initial.getBoolean("pixelVerified") &&
                initial.getLong("allocatedDeltaBytes") >= 6L * 1024 * 1024
            summary.put("initialAllocatedPositiveCalibration", initialPositive)
            // Idle sampling is an explicit negative control, never claimed as reading.
            val controlEnd = SystemClock.elapsedRealtime() + 20_000
            do {
                val value = sample("sampling_only_control")
                if (baselineFirst == null) baselineFirst = value
                baselineLast = value
                SystemClock.sleep(min(1000, maxOf(1, controlEnd - SystemClock.elapsedRealtime())))
            } while (SystemClock.elapsedRealtime() < controlEnd)
            summary.put("samplingOnlyFirstAllocatedBytes", baselineFirst!!.getLong("nativeAllocatedBytes"))
                .put("samplingOnlyLastAllocatedBytes", baselineLast!!.getLong("nativeAllocatedBytes"))
            val end = started + durationSeconds * 1000
            var nextSample = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() < end) {
                val loopStart = SystemClock.elapsedRealtime()
                val bitmap = Bitmap.createBitmap(1024, 256, Bitmap.Config.ARGB_8888)
                var sampled = false
                try {
                    bitmap.eraseColor(COLOR)
                    loops++
                    if (SystemClock.elapsedRealtime() >= nextSample) {
                        sample("reuse_live", bitmap)
                        sampled = true
                    }
                } finally { bitmap.recycle() }
                if (sampled) {
                    sample("reuse_released")
                    nextSample = SystemClock.elapsedRealtime() + 1000
                }
                val remaining = 40 - (SystemClock.elapsedRealtime() - loopStart)
                if (remaining > 0) SystemClock.sleep(remaining)
            }
            // A large touched live buffer after the zero episode provides a resident
            // signal calibration, without treating residency as allocator accounting.
            val final = calibration("final_64MiB", 4096, 4096)
            val finalResidentPositive = final.getBoolean("pixelVerified") &&
                final.getInt("nativePrivateDirtyDeltaKiB") >= 48 * 1024
            summary.put("finalResidentPositiveCalibration", finalResidentPositive)
            summary.put("zeroWhileVerifiedBufferLive", zeroLiveSamples > 0)
            assertTrue("initial_allocated_positive_calibration_failed", initialPositive)
            assertTrue("insufficient_actual_allocation_cycles", loops >= 4000)
            assertTrue("final_resident_positive_calibration_failed", finalResidentPositive)
            assertTrue("native_allocated_zero_not_reproduced", zeroLiveSamples > 0)
            summary.put("status", "reproduced")
        } catch (failure: Throwable) {
            failureClass = failure.javaClass.simpleName
            summary.put("status", "failed").put("failureClass", failureClass)
            throw failure
        } finally {
            writer.close()
            summary.put("durationMs", SystemClock.elapsedRealtime() - started)
                .put("finishedEpochMs", System.currentTimeMillis()).put("sampleCount", sampleCount)
                .put("reuseLoops", loops).put("zeroLiveSamples", zeroLiveSamples)
                .put("firstZeroElapsedMs", firstZeroMs ?: JSONObject.NULL)
                .put("minimumAllocatedBytes", minimumAllocated).put("maximumAllocatedBytes", maximumAllocated)
            try {
                val names = File(bootstrap.root, "preference-names.txt")
                if (names.isFile) names.readLines().distinct().forEach {
                    check(it.startsWith(bootstrap.root.name + "-"))
                    check(bootstrap.baseContext.deleteSharedPreferences(it))
                }
                check(bootstrap.root.deleteRecursively())
            } catch (failure: Throwable) { cleanupFailureClass = failure.javaClass.simpleName }
            summary.put("cleanupFailureClass", cleanupFailureClass ?: JSONObject.NULL)
            File(root, "summary.json").writeText(summary.toString(2))
            instrumentation.sendStatus(0, Bundle().apply {
                putString("heapProbeEvidence", JSONObject()
                    .put("runId", runId).put("status", summary.optString("status"))
                    .put("samples", sampleCount).put("loops", loops).put("zeroLiveSamples", zeroLiveSamples)
                    .put("firstZeroElapsedMs", firstZeroMs ?: JSONObject.NULL)
                    .put("failureClass", failureClass ?: JSONObject.NULL).toString())
            })
            if (failureClass == null) check(cleanupFailureClass == null) { "probe_cleanup_failed" }
        }
    }

    private fun collect(phase: String, started: Long, loops: Long, live: Bitmap?): JSONObject {
        val begin = SystemClock.elapsedRealtimeNanos()
        val allocated = Debug.getNativeHeapAllocatedSize()
        val heapSize = Debug.getNativeHeapSize()
        val free = Debug.getNativeHeapFreeSize()
        val allocatedAgain = Debug.getNativeHeapAllocatedSize()
        val memory = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        val runtime = Runtime.getRuntime()
        val result = JSONObject().put("phase", phase)
            .put("elapsedMs", SystemClock.elapsedRealtime() - started)
            .put("uptimeMs", SystemClock.uptimeMillis()).put("epochMs", System.currentTimeMillis())
            .put("pid", Process.myPid()).put("reuseLoops", loops)
            .put("nativeAllocatedBytes", allocated).put("nativeHeapSizeBytes", heapSize)
            .put("nativeHeapFreeBytes", free).put("nativeAllocatedSecondReadBytes", allocatedAgain)
            .put("heapSizeMinusFreeArithmeticBytes", heapSize - free)
            .put("nativePssKiB", memory.nativePss).put("nativePrivateDirtyKiB", memory.nativePrivateDirty)
            .put("nativeSharedDirtyKiB", memory.nativeSharedDirty)
            .put("totalPssKiB", memory.totalPss).put("totalPrivateDirtyKiB", memory.totalPrivateDirty)
            .put("managedUsedBytes", runtime.totalMemory() - runtime.freeMemory())
            .put("liveBitmapAllocationBytes", live?.allocationByteCount ?: 0)
            .put("liveBitmapPixelVerified", live?.let { !it.isRecycled && it.getPixel(it.width - 1, it.height - 1) == COLOR } ?: false)
        procFields("/proc/self/status", setOf("VmRSS", "VmSize", "RssAnon", "RssFile", "VmSwap"), result, "procStatus")
        procFields("/proc/self/smaps_rollup", setOf("Rss", "Pss", "Private_Clean", "Private_Dirty", "Anonymous", "Swap"), result, "procRollup")
        return result.put("collectorDurationNs", SystemClock.elapsedRealtimeNanos() - begin)
    }

    private fun procFields(path: String, allowed: Set<String>, result: JSONObject, key: String) {
        val values = JSONObject()
        try {
            File(path).useLines { lines -> lines.forEach { line ->
                val name = line.substringBefore(':')
                if (name in allowed) {
                    val fields = line.substringAfter(':').trim().split(Regex("\\s+"))
                    val amount = fields.firstOrNull()?.toLongOrNull()
                    if (amount != null && fields.getOrNull(1) == "kB") values.put(name + "KiB", amount)
                }
            } }
            result.put(key, values).put(key + "Read", "ok")
        } catch (failure: Exception) { result.put(key + "Read", failure.javaClass.simpleName) }
    }

    private fun loadedLibc(): String = try {
        File("/proc/self/maps").useLines { lines ->
            lines.map { it.substringAfterLast(' ') }.firstOrNull {
                it.startsWith("/apex/") && it.endsWith("/bionic/libc.so")
            } ?: "not_observed"
        }
    } catch (failure: Exception) { failure.javaClass.simpleName }

    private fun allocatorEnvironment(name: String): JSONObject {
        val raw = System.getenv(name) ?: return JSONObject().put("present", false)
        val numeric = JSONObject()
        raw.split(':').forEach { entry ->
            val pair = entry.split('=', limit = 2)
            if (pair.size == 2 && pair[0].matches(Regex("[A-Za-z0-9_]+")) &&
                pair[1].matches(Regex("-?[0-9]+|true|false"))) numeric.put(pair[0], pair[1])
        }
        return JSONObject().put("present", true).put("numericOrBooleanOptions", numeric)
            .put("rawSha256", MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 255) })
    }

    private companion object { const val COLOR = -0x00cc77bb }
}
