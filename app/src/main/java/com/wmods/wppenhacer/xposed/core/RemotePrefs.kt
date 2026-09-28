package com.wmods.wppenhacer.xposed.core

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.net.toUri
import com.highcapable.yukihookapi.hook.xposed.preference.YukiHookPreferences
import com.wmods.wppenhacer.BuildConfig
import com.wmods.wppenhacer.provider.PrefsProvider
import com.wmods.wppenhacer.xposed.utils.YukiLog
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

class RemotePrefs(
    context: Context,
    private val remote: YukiHookPreferences? = null
) : SharedPreferences {

    private val resolver = context.contentResolver
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()
    private val refreshExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "WAE-PreferenceRefresh").apply { isDaemon = true }
    }
    private val refreshLock = Any()
    private var lastRefreshStart = SystemClock.elapsedRealtime()
    private var refreshRunning = false
    private var refreshPending = false

    @Volatile
    private var snapshot: Map<String, Any?> = emptyMap()

    init {
        val initial = readSnapshot("initial")
        if (initial == null) refreshAsync(force = true) else snapshot = initial
    }

    // Keep serving the last good snapshot while reloading, so getters never run IPC on resume.
    fun invalidate() = refreshAsync(force = true)

    fun refreshAsync(force: Boolean = false) {
        synchronized(refreshLock) {
            if (!force && SystemClock.elapsedRealtime() - lastRefreshStart < REFRESH_INTERVAL_MS) return
            refreshPending = true
            if (refreshRunning) return
            refreshRunning = true
        }
        refreshExecutor.execute {
            while (true) {
                synchronized(refreshLock) {
                    if (!refreshPending) {
                        refreshRunning = false
                        return@execute
                    }
                    refreshPending = false
                    lastRefreshStart = SystemClock.elapsedRealtime()
                }
                val updated = readSnapshot("background") ?: continue
                val previous = snapshot
                snapshot = updated
                if (listeners.isNotEmpty()) {
                    val changedKeys = (previous.keys + updated.keys).filter { previous[it] != updated[it] }
                    if (changedKeys.isNotEmpty()) mainHandler.post {
                        for (key in changedKeys) {
                            for (listener in listeners) listener.onSharedPreferenceChanged(this, key)
                        }
                    }
                }
            }
        }
    }

    private fun readSnapshot(phase: String): Map<String, Any?>? {
        val start = SystemClock.elapsedRealtime()
        Log.i(TAG, "$phase snapshot start pid=${Process.myPid()}")
        val values = loadRemote() ?: loadProvider()
        val elapsed = SystemClock.elapsedRealtime() - start
        if (values == null) Log.w(TAG, "$phase snapshot failed after ${elapsed}ms")
        else Log.i(TAG, "$phase snapshot complete in ${elapsed}ms; entries=${values.size}")
        return values
    }

    private fun data(): Map<String, Any?> = snapshot

    // libxposed remote store, filled by RemotePreferencesSync; empty until the module app syncs.
    private fun loadRemote(): Map<String, Any?>? = runCatching { remote?.all() }
        .getOrNull()
        ?.takeIf { it.isNotEmpty() }
        ?.let { HashMap<String, Any?>(it) }

    private fun loadProvider(): Map<String, Any?>? = try {
        val result = runCatching {
            resolver.call(Settings.System.CONTENT_URI, "WaEnhancer", "getPrefs", null)
        }.getOrNull() ?: resolver.call(URI, PrefsProvider.METHOD_GET_ALL, null, null)
        val map = HashMap<String, Any?>()
        result?.getBundle(PrefsProvider.KEY_VALUES)?.let { values ->
            @Suppress("DEPRECATION")
            for (key in values.keySet()) map[key] = values.get(key)
        }
        result?.getBundle(PrefsProvider.KEY_SETS)?.let { sets ->
            for (key in sets.keySet()) {
                map[key] = sets.getStringArrayList(key)?.toHashSet()
            }
        }
        if (result == null) null else map
    } catch (e: Throwable) {
        YukiLog.log(e)
        null
    }

    override fun getAll(): Map<String, *> = HashMap(data())

    override fun getString(key: String, defValue: String?): String? =
        data()[key] as? String ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
        (data()[key] as? Set<String>)?.let { HashSet(it) } ?: defValues

    override fun getInt(key: String, defValue: Int): Int = data()[key] as? Int ?: defValue

    override fun getLong(key: String, defValue: Long): Long = data()[key] as? Long ?: defValue

    override fun getFloat(key: String, defValue: Float): Float = data()[key] as? Float ?: defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        data()[key] as? Boolean ?: defValue

    override fun contains(key: String): Boolean = data().containsKey(key)

    override fun edit(): SharedPreferences.Editor =
        throw UnsupportedOperationException("Module preferences are read-only")

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        listeners.add(listener)
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        listeners.remove(listener)
    }

    companion object {
        private const val TAG = "WAE-Prefs"
        private const val REFRESH_INTERVAL_MS = 60_000L
        private val URI: Uri = "content://${BuildConfig.APPLICATION_ID}.preferences".toUri()

        @Volatile
        var instance: RemotePrefs? = null
            internal set
    }
}
