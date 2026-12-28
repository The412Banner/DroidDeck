package com.droiddeck.launcher.core

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

object DownloadSource {
    const val MODE_AUTO = "auto"
    const val MODE_DIRECT = "direct"
    const val MODE_MIRROR = "mirror"
    const val MODE_CUSTOM = "custom"

    private const val PREFS = "download-source"
    private const val KEY_MODE = "mode"
    private const val KEY_MIRROR = "mirror"
    private const val KEY_CUSTOM = "custom"
    private const val KEY_PROXY = "proxy"
    private const val KEY_FASTEST = "fastest"

    private const val PROBE = "https://raw.githubusercontent.com/Droid-Deck/DroidDeck/main/README.md"
    private const val PROBE_TIMEOUT_MS = 4_000
    private const val PROBE_COOLDOWN_MS = 30_000L
    private const val UA = "DroidDeck-Android"

    private val MODES = listOf(MODE_AUTO, MODE_DIRECT, MODE_MIRROR, MODE_CUSTOM)

    private val GITHUB_HOSTS = listOf(
        "github.com",
        "raw.githubusercontent.com",
        "api.github.com",
    )

    private val CATALOGS = listOf(
        "https://raw.githubusercontent.com/Droid-Deck/DroidDeck-CI/",
        "https://raw.githubusercontent.com/Droid-Deck/DroidDeck-Components/",
        "https://raw.githubusercontent.com/Droid-Deck/Drivers-CI/",
    )

    /**
     * Where the project's published files are kept under the same tags, for when its GitHub cannot be reached. {repo} stands for the
     * repository: [files] is followed by tag/name, [lists] by a path on main, [releases] by the release details saved from GitHub.
     */
    data class Backup(val files: String, val lists: String, val releases: String)

    private val DEFAULT_BACKUPS = listOf(
        Backup(
            "https://gitlab.com/api/v4/projects/droiddeck%2F{repo}/packages/generic/release-files/",
            "https://gitlab.com/droiddeck/{repo}/-/raw/main/",
            "https://gitlab.com/droiddeck/DroidDeck-CI/-/raw/main/releases/{repo}/",
        ),
    )
    /** The website can name other backups, so moving the files needs no app update: {"backups": [{"files": "...", "lists": "...", "releases": "..."}]}. */
    private const val BACKUP_POINTER = "https://droid-deck.dev/backup.json"
    private const val KEY_BACKUPS = "backups"
    @Volatile
    private var backups = DEFAULT_BACKUPS
    private val PROJECT_FILE = Regex("^https://github\\.com/Droid-Deck/([^/]+)/releases/download/(.+)$")
    private val PROJECT_LIST = Regex("^https://raw\\.githubusercontent\\.com/Droid-Deck/([^/]+)/main/([^?]+)$")
    private val PROJECT_TAG = Regex("^https://api\\.github\\.com/repos/Droid-Deck/([^/]+)/releases/tags/([^/?]+)$")
    private val PROJECT_RELEASES = Regex("^https://api\\.github\\.com/repos/Droid-Deck/([^/]+)/releases(?:\\?(.*))?$")

    data class Mirror(val host: String, val api: Boolean)

    val MIRRORS = listOf(
        Mirror("gh-proxy.com", true),
        Mirror("gh-proxy.org", true),
        Mirror("ghproxy.net", false),
        Mirror("ghfast.top", false),
    )

    @Volatile
    private var app: Context? = null

    @Volatile
    private var lastGood: String? = null

    private val probing = AtomicBoolean(false)
    private val probedAt = AtomicLong(0L)

    fun init(context: Context) {
        app = context.applicationContext
        lastGood = prefs()?.getString(KEY_FASTEST, null)
        prefs()?.getString(KEY_BACKUPS, null)?.let(::parseBackups)?.let { backups = it }
        Thread(::refreshBackups, "backup-address").apply { isDaemon = true }.start()
    }

    private fun refreshBackups() {
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(BACKUP_POINTER).openConnection(httpProxy() ?: Proxy.NO_PROXY) as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", UA)
            }
            if (connection.responseCode != 200) return
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            backups = parseBackups(text) ?: return
            prefs()?.edit()?.putString(KEY_BACKUPS, text)?.apply()
        } catch (e: Exception) {
            Log.i("DownloadSource", "backup address unchanged: $e")
        } finally {
            connection?.disconnect()
        }
    }

    internal fun parseBackups(text: String): List<Backup>? = runCatching {
        val list = JSONObject(text).getJSONArray("backups")
        (0 until list.length()).map { list.getJSONObject(it) }
            .map { Backup(it.getString("files"), it.getString("lists"), it.getString("releases")) }
            .takeIf { all ->
                all.isNotEmpty() && all.flatMap { listOf(it.files, it.lists, it.releases) }
                    .all { it.startsWith("https://") && it.endsWith("/") && it.none { c -> c.isWhitespace() } }
            }
    }.getOrNull()

    fun backups(): List<Backup> = backups

    fun probe() {
        if (app == null || prefs()?.getString(KEY_MODE, MODE_AUTO) == MODE_DIRECT) return
        if (!probing.compareAndSet(false, true)) return
        val now = System.currentTimeMillis()
        if (now - probedAt.get() < PROBE_COOLDOWN_MS) {
            probing.set(false)
            return
        }
        probedAt.set(now)
        Thread {
            try {
                val times = ConcurrentHashMap<String, Long>()
                val sources = listOf<String?>(null) + MIRRORS.map { it.host }
                val latch = CountDownLatch(sources.size)
                for (mirror in sources) {
                    Thread {
                        try {
                            val ms = latency(mirror?.let { "https://$it/$PROBE" } ?: PROBE)
                            if (ms > 0) times[mirror ?: ""] = ms
                        } finally {
                            latch.countDown()
                        }
                    }.apply { isDaemon = true }.start()
                }
                latch.await(PROBE_TIMEOUT_MS * 3L, TimeUnit.MILLISECONDS)
                val best = times.minByOrNull { it.value }?.key ?: return@Thread
                lastGood = best
                prefs()?.edit()?.putString(KEY_FASTEST, best)?.apply()
            } finally {
                probing.set(false)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun latency(url: String): Long {
        val started = System.nanoTime()
        var connection: HttpURLConnection? = null
        return try {
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = PROBE_TIMEOUT_MS
                readTimeout = PROBE_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("Range", "bytes=0-1023")
                setRequestProperty("User-Agent", UA)
            }
            connection = c
            if (c.responseCode / 100 != 2) 0L else {
                c.inputStream.use { it.read() }
                (System.nanoTime() - started) / 1_000_000
            }
        } catch (e: Exception) {
            0L
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    fun isGithub(url: String): Boolean = GITHUB_HOSTS.any { url.startsWith("https://$it/") }

    fun isCatalog(url: String): Boolean = CATALOGS.any { url.startsWith(it) } || backups.any { isBackupList(it, url) }

    /** The backups' copies of a file, list or release lookup of the project; empty for any other address. */
    fun backups(target: String): List<String> = backups.mapNotNull { copy(it, target) }

    private fun copy(backup: Backup, target: String): String? {
        PROJECT_FILE.find(target)?.let { return backup.files.of(it) + it.groupValues[2] }
        PROJECT_LIST.find(target)?.let { return backup.lists.of(it) + it.groupValues[2] }
        PROJECT_TAG.find(target)?.let { return backup.releases.of(it) + "tags/${it.groupValues[2]}.json" }
        PROJECT_RELEASES.find(target)?.let {
            val page = Regex("(?:^|&)page=(\\d+)").find(it.groupValues[2])?.groupValues?.get(1)?.toInt() ?: 1
            return backup.releases.of(it) + if (page <= 1) "all.json" else "none.json"
        }
        return null
    }

    private fun String.of(match: MatchResult): String = replace("{repo}", match.groupValues[1])

    fun isBackup(source: String): Boolean = backups.any { b ->
        b.files.substringBefore("{repo}") in source || isBackupList(b, source)
    }

    private fun isBackupList(b: Backup, source: String): Boolean =
        source.startsWith(b.lists.substringBefore("{repo}")) || source.startsWith(b.releases.substringBefore("{repo}"))

    /** [target] and its backups, without the mirrors. */
    fun withBackups(target: String): List<String> = listOf(target) + backups(target)

    /** The backups come last, each followed by its own mirrors for networks that cannot reach GitHub itself. */
    fun candidates(target: String): List<String> = routes(target) + backups(target).flatMap(::routes)

    private fun routes(target: String): List<String> {
        if (isCatalog(target) || target.startsWith("https://api.github.com/")) return listOf(target)
        val prefs = prefs() ?: return listOf(target)
        if (!isGithub(target)) return listOf(target)
        val api = target.startsWith("https://api.github.com/")
        val proxies = MIRRORS.filter { !api || it.api }.map { it.proxy(target) }
        val ordered = when (prefs.getString(KEY_MODE, MODE_AUTO) ?: MODE_AUTO) {
            MODE_DIRECT -> listOf(target)
            MODE_MIRROR -> listOfNotNull(picked(prefs, api)?.proxy(target)) + listOf(target) + quickest(proxies)
            MODE_CUSTOM -> listOfNotNull(customProxy(prefs, target)) + listOf(target) + quickest(proxies)
            else -> if (api) listOf(target) else listOf(target) + quickest(proxies)
        }
        return ordered.distinct()
    }

    private fun quickest(sources: List<String>): List<String> =
        sources.sortedBy { if (host(it) == lastGood) 0 else 1 }

    fun succeeded(source: String) {
        lastGood = host(source)
    }

    fun failed() {
        lastGood = null
        prefs()?.edit()?.remove(KEY_FASTEST)?.apply()
    }

    fun mode(context: Context): String = prefs(context)?.getString(KEY_MODE, MODE_AUTO) ?: MODE_AUTO

    fun setMode(context: Context, mode: String) {
        prefs(context)?.edit()?.putString(KEY_MODE, mode.takeIf { it in MODES } ?: MODE_AUTO)?.apply()
    }

    fun mirror(context: Context): String {
        val host = prefs(context)?.getString(KEY_MIRROR, "") ?: ""
        return MIRRORS.firstOrNull { it.host == host }?.host ?: MIRRORS.first().host
    }

    fun setMirror(context: Context, host: String) {
        prefs(context)?.edit()?.putString(KEY_MIRROR, host.takeIf { h -> MIRRORS.any { it.host == h } } ?: "")?.apply()
    }

    fun custom(context: Context): String = prefs(context)?.getString(KEY_CUSTOM, "") ?: ""

    fun setCustom(context: Context, prefix: String) {
        prefs(context)?.edit()?.putString(KEY_CUSTOM, normalizePrefix(prefix))?.apply()
    }

    fun proxyHostPort(context: Context): String = prefs(context)?.getString(KEY_PROXY, "") ?: ""

    fun setProxy(context: Context, value: String) {
        prefs(context)?.edit()?.putString(KEY_PROXY, normalizeProxy(value))?.apply()
    }

    fun httpProxy(): Proxy? = proxyOf(prefs()?.getString(KEY_PROXY, "") ?: "")

    internal fun proxyOf(value: String): Proxy? {
        val host = value.substringBefore(':')
        val port = value.substringAfter(':', "").toIntOrNull() ?: return null
        if (host.isEmpty()) return null
        return Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
    }

    fun reset(context: Context) {
        lastGood = null
        prefs(context)?.edit()?.clear()?.apply()
    }

    private fun prefs(): SharedPreferences? = app?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun prefs(context: Context): SharedPreferences? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun Mirror.proxy(target: String): String = "https://$host/$target"

    private fun host(url: String): String =
        MIRRORS.firstOrNull { url.startsWith("https://${it.host}/") }?.host ?: ""

    private fun picked(prefs: SharedPreferences, api: Boolean): Mirror? {
        val chosen = MIRRORS.firstOrNull { it.host == (prefs.getString(KEY_MIRROR, "") ?: "") } ?: MIRRORS.firstOrNull()
        return if (api && chosen != null && !chosen.api) MIRRORS.firstOrNull { it.api } else chosen
    }

    private fun custom(prefs: SharedPreferences): String = prefs.getString(KEY_CUSTOM, "") ?: ""

    private fun customProxy(prefs: SharedPreferences, target: String): String? =
        normalizePrefix(custom(prefs)).takeIf { it.isNotEmpty() }?.let { "$it/$target" }

    private fun normalizePrefix(value: String): String {
        val trimmed = value.trim().trimEnd('/')
        if (trimmed.isEmpty() || trimmed.startsWith("http://")) return ""
        return if (trimmed.startsWith("https://")) trimmed else "https://$trimmed"
    }

    internal fun normalizeProxy(value: String): String {
        val trimmed = value.trim().removePrefix("http://").trimEnd('/')
        val host = trimmed.substringBefore(':')
        val port = trimmed.substringAfter(':', "").toIntOrNull() ?: 0
        return if (host.isNotEmpty() && port in 1..65535) "$host:$port" else ""
    }
}
