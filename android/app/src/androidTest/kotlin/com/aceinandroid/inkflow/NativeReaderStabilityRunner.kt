package com.aceinandroid.inkflow

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Window
import androidx.test.runner.AndroidJUnitRunner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Dedicated runner: even MainActivity startup recovery and application services see disposable data. */
class NativeReaderStabilityRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application {
        val isolated = ReaderStabilityContext(context,
            File(context.cacheDir, "reader-stability-bootstrap-${UUID.randomUUID()}"))
        ReaderStabilityMount.bootstrap = isolated
        return super.newApplication(cl, className, isolated).also {
            // AndroidX startup casts applicationContext to Application. Keep the real
            // Application identity while its base context still owns isolated storage.
            isolated.bootstrapApplication = it
        }
    }

    override fun onCreate(arguments: Bundle?) {
        val id = arguments?.getString("stabilityRunId")
        if (arguments?.getString("exerciseReaderStability") == "true" && id != null &&
            runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)) {
            // A safe ownership ledger lets the host clean bootstrap data even after a test crashes.
            val file = File(ReaderStabilityMount.bootstrap.baseContext.cacheDir, "reader-stability-$id-bootstraps.json")
            val saved = if (file.isFile) JSONObject(file.readText()) else JSONObject().put("roots", JSONArray())
            saved.getJSONArray("roots").put(ReaderStabilityMount.bootstrap.root.name)
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(saved.toString())
            check(temp.renameTo(file))
        }
        super.onCreate(arguments)
    }

    override fun callActivityOnCreate(activity: Activity, state: Bundle?) {
        // MainActivity's default NativeApp must never compose its bookshelf or start its sync effects.
        check(activity is MainActivity && ReaderStabilityMount.mount != null)
        check(!activity.window.decorView.isAttachedToWindow)
        super.callActivityOnCreate(activity, state)
        check(!activity.window.decorView.isAttachedToWindow)
        requireNotNull(ReaderStabilityMount.mount).invoke(activity)
        ReaderStabilityMount.keyProbe = ReaderStabilityKeyProbe(activity).also { it.install() }
    }

    override fun callActivityOnDestroy(activity: Activity) {
        ReaderStabilityMount.keyProbe?.takeIf { it.activity === activity }?.uninstall()
        super.callActivityOnDestroy(activity)
    }
}

internal object ReaderStabilityMount {
    lateinit var bootstrap: ReaderStabilityContext
    var mount: ((MainActivity) -> Unit)? = null
    var keyProbe: ReaderStabilityKeyProbe? = null
}

/** Observes real framework dispatch without reinjecting events or replacing their return values. */
internal class ReaderStabilityKeyProbe(val activity: MainActivity) {
    private val original = requireNotNull(activity.window.callback)
    private var first: JSONObject? = null
    private var setup: JSONObject? = null
    private var latest: JSONObject? = null
    private val callback = object : Window.Callback by original {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            val trace = eventTrace(event) ?: return original.dispatchKeyEvent(event)
            // Install only for this synchronous dispatch. Delegate to the exact live handler and
            // restore only our wrapper; a handler installed/disposed by production keeps ownership.
            val handler = activity.readerKeyHandler
            val observed: ((Int) -> Boolean)? = handler?.let { live -> { code ->
                update(trace, "handlerInvoked", true)
                live(code).also {
                    update(trace, "handlerConsumed", it)
                    update(trace, "handlerReturned", true)
                }
            } }
            if (observed != null) activity.readerKeyHandler = observed
            try {
                return original.dispatchKeyEvent(event).also {
                    update(trace, "windowConsumed", it)
                    update(trace, "callbackReturned", true)
                }
            } finally {
                if (observed != null && activity.readerKeyHandler === observed) activity.readerKeyHandler = handler
            }
        }
    }

    fun install() { activity.window.callback = callback }
    fun uninstall() { if (activity.window.callback === callback) activity.window.callback = original }

    @Synchronized fun begin(sequence: Int, keyCode: Int) {
        latest = JSONObject().put("sequence", sequence).put("keyCode", keyCode)
            .put("injectionStartedElapsedMs", SystemClock.elapsedRealtime())
            .put("injectionReturned", false).put("injectionThrew", false)
            .put("callbackInstalled", activity.window.callback === callback)
            .put("eventsSeen", 0).put("droppedEvents", 0).put("events", JSONArray())
        if (sequence == 0) setup = latest else if (first == null) first = latest
    }

    @Synchronized fun injectionFinished(returned: Boolean) {
        latest?.put("injectionReturned", returned)?.put("injectionThrew", !returned)
            ?.put("injectionFinishedElapsedMs", SystemClock.elapsedRealtime())
    }

    @Synchronized private fun eventTrace(event: KeyEvent): JSONObject? {
        val key = latest?.takeIf { it.getInt("keyCode") == event.keyCode } ?: return null
        key.put("eventsSeen", key.getInt("eventsSeen") + 1)
        val events = key.getJSONArray("events")
        if (events.length() >= 4) {
            key.put("droppedEvents", key.getInt("droppedEvents") + 1)
            return null
        }
        return JSONObject().put("action", event.action).put("repeatCount", event.repeatCount)
            .put("eventTimeMs", event.eventTime).put("observedElapsedMs", SystemClock.elapsedRealtime())
            .put("windowFocus", activity.hasWindowFocus()).put("handlerInstalled", activity.readerKeyHandler != null)
            .put("callbackReturned", false).put("windowConsumed", JSONObject.NULL)
            .put("handlerInvoked", false).put("handlerReturned", false).put("handlerConsumed", JSONObject.NULL)
            .also { events.put(it) }
    }

    @Synchronized private fun update(trace: JSONObject, name: String, value: Boolean) { trace.put(name, value) }
    @Synchronized fun snapshot(): JSONObject = JSONObject().put("setupKey", setup ?: JSONObject.NULL).put("firstKey", first ?: JSONObject.NULL)
        .put("lastKey", latest ?: JSONObject.NULL).let { JSONObject(it.toString()) }
}

/** Durable scoped preferences and database/files paths survive successive instrumentation processes. */
internal class ReaderStabilityContext(base: Context, val root: File) : ContextWrapper(base) {
    init { check(root.isDirectory || root.mkdirs()) }
    var bootstrapApplication: Application? = null
    override fun getApplicationContext(): Context = bootstrapApplication ?: this
    override fun getFilesDir() = File(root, "files").apply { mkdirs() }
    override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
    override fun getNoBackupFilesDir() = File(root, "no_backup").apply { mkdirs() }
    override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
    override fun deleteDatabase(name: String) = SQLiteDatabase.deleteDatabase(getDatabasePath(name))
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
        SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
    override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?) =
        SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
    fun flushPreferences() {
        val names = File(root, "preference-names.txt")
        if (names.isFile) names.readLines().distinct().forEach {
            check(baseContext.getSharedPreferences(it, MODE_PRIVATE).edit().commit())
        }
    }
    @Synchronized override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
        require(name.matches(Regex("[A-Za-z0-9_.-]+")))
        val scoped = "${root.name}-$name"
        val names = File(root, "preference-names.txt")
        val previous = if (names.isFile) names.readLines().toSet() else emptySet()
        if (scoped !in previous) names.appendText("$scoped\n")
        return baseContext.getSharedPreferences(scoped, mode)
    }
}
