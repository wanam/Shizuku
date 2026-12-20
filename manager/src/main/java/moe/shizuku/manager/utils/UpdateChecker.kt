package moe.shizuku.manager.utils

import android.os.SystemClock
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import moe.shizuku.manager.BuildConfig
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.utils.Logger.LOGGER
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Looks for a newer release of this fork on its GitHub releases, at most once a day.
 *
 * Releases are tagged v<upstream version>-wanam.<release>, as the app's version is named: one is
 * newer when its upstream version is, or when that is the same and its release number is higher.
 * Nothing is downloaded or installed here: the release's page is opened for the user to do that.
 */
object UpdateChecker {

    /** A release newer than the installed app. */
    data class Release(val version: String) {
        /**
         * Its page, made from its version, which is checked: not an address from the answer, or
         * from the settings, which a backup brings back, that could lead anywhere.
         */
        val url: String get() = "https://github.com/${BuildConfig.UPDATE_REPO}/releases/tag/v$version"
    }

    private const val API = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest"
    private const val CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
    private const val TIMEOUT_MS = 10_000
    /** A release's description can be long; more than this is not a release's answer. */
    private const val MAX_RESPONSE = 1024 * 1024

    private const val KEY_CHECKED_AT = "update_checked_at"
    private const val KEY_VERSION = "update_version"
    /** Kept by builds before: no longer read, and removed. */
    private const val KEY_URL = "update_url"

    private val VERSION = Regex("""^v?(\d+)\.(\d+)\.(\d+)-wanam\.(\d+)$""")

    /** In memory only: elapsed time restarts with the device, which is when a check is due anyway. */
    @Volatile
    private var lastCheckElapsed = -1L

    /** One check at a time: callers at once, as the home screen makes on start, share one. */
    private val checking = Mutex()

    /**
     * The newer release, or null when there is none or it can't be told. Asks GitHub only when the
     * last answer is older than a day; otherwise gives that one.
     */
    suspend fun newerRelease(): Release? = withContext(Dispatchers.IO) { checking.withLock {
        val prefs = ShizukuSettings.getPreferences()
        val now = System.currentTimeMillis()
        val checkedAt = prefs.getLong(KEY_CHECKED_AT, 0)
        val due = now - checkedAt !in 0 until CHECK_INTERVAL_MS
        if (due && (lastCheckElapsed < 0 || SystemClock.elapsedRealtime() - lastCheckElapsed > 60_000)) {
            fetchAndKeepLocked(now)
        }
        keptNewerRelease()
    } }

    /** What a check asked for by the user found. */
    sealed class Outcome {
        data class Newer(val release: Release) : Outcome()
        object UpToDate : Outcome()
        object Failed : Outcome()
    }

    /**
     * Asks GitHub now, whenever the last answer came: the user asked. Without this, a release
     * published after the day's check was not seen until the next day.
     */
    suspend fun checkNow(): Outcome = withContext(Dispatchers.IO) { checking.withLock {
        if (!fetchAndKeepLocked(System.currentTimeMillis())) return@withLock Outcome.Failed
        keptNewerRelease()?.let { Outcome.Newer(it) } ?: Outcome.UpToDate
    } }

    /** Asks GitHub for the latest release and keeps its version. Returns whether it answered. */
    private fun fetchAndKeepLocked(now: Long): Boolean {
        lastCheckElapsed = SystemClock.elapsedRealtime()
        val answer = runCatching { fetchLatest() }
            .onFailure { LOGGER.w("update check: ${it.message}") }
            .getOrNull() ?: return false
        ShizukuSettings.getPreferences().edit {
            putLong(KEY_CHECKED_AT, now)
            // An answer with no release of this fork's naming is no newer one: what was kept from
            // an earlier check is not shown again on its word.
            if (answer.release != null) putString(KEY_VERSION, answer.release.version) else remove(KEY_VERSION)
            remove(KEY_URL)
        }
        return true
    }

    private fun keptNewerRelease(): Release? {
        // Checked again: the settings are not only what this wrote.
        val version = ShizukuSettings.getPreferences().getString(KEY_VERSION, null)
            ?.takeIf { VERSION.matches(it) } ?: return null
        return if (isNewer(version, BuildConfig.VERSION_NAME)) Release(version.removePrefix("v")) else null
    }

    /** What GitHub answered: its latest release, or null when it has none of this fork's naming. */
    private class Answer(val release: Release?)

    /** Null when GitHub did not answer. */
    private fun fetchLatest(): Answer? {
        val connection = URL(API).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            // GitHub's API refuses requests without one.
            connection.setRequestProperty("User-Agent", "Shizuku/${BuildConfig.VERSION_NAME}")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                LOGGER.w("update check: HTTP ${connection.responseCode}")
                return null
            }
            val body = connection.inputStream.use { input ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    buffer.write(chunk, 0, n)
                    if (buffer.size() > MAX_RESPONSE) return null
                }
                buffer.toString("UTF-8")
            }
            val json = JSONObject(body)
            if (json.optBoolean("draft") || json.optBoolean("prerelease")) return Answer(null)
            val tag = json.optString("tag_name").takeIf { VERSION.matches(it) } ?: return Answer(null)
            return Answer(Release(tag.removePrefix("v")))
        } finally {
            connection.disconnect()
        }
    }

    /** Whether [candidate] is a later version than [current], both as this fork names them. */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = parse(candidate) ?: return false
        // A build not named as a release (a local one) is not told about releases.
        val b = parse(current) ?: return false
        for (i in a.indices) {
            if (a[i] != b[i]) return a[i] > b[i]
        }
        return false
    }

    private fun parse(version: String): List<Long>? =
        VERSION.matchEntire(version)?.groupValues?.drop(1)?.map { it.toLongOrNull() ?: return null }
}
