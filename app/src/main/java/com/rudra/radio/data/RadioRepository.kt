package com.rudra.radio.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Radio-Browser directory repository using strict HTTPS mirror validation,
 * public-URL SSRF guards, and mutex-protected atomic JSON persistence.
 */
class RadioRepository(context: Context) {
    private val appContext = context.applicationContext
    private val favoritesFile = AtomicFile(File(appContext.filesDir, "radio_v2_favorites.json"))
    private val recentsFile = AtomicFile(File(appContext.filesDir, "radio_v2_recents.json"))
    private val favoritesMutex = Mutex()
    private val recentsMutex = Mutex()

    @Volatile
    private var cachedHost: String? = null
    @Volatile
    private var cachedHostAtMs: Long = 0L

    private val queryCache = LinkedHashMap<String, Pair<Long, List<AudioItem>>>(16, 0.75f, true)

    suspend fun fetchPreset(presetId: String): List<AudioItem> = withContext(Dispatchers.IO) {
        when (presetId) {
            "saved" -> favoritesMutex.withLock { loadList(favoritesFile) }
            "recent" -> recentsMutex.withLock { loadList(recentsFile) }
            "india" -> queryStations(
                cacheKey = "preset:india",
                path = "/json/stations/search?countrycode=IN&hidebroken=true&order=clickcount&reverse=true&limit=36",
            )
            "lofi" -> queryStations(
                cacheKey = "preset:lofi",
                path = "/json/stations/search?tag=lofi&hidebroken=true&order=votes&reverse=true&limit=36",
            )
            "hindi" -> queryStations(
                cacheKey = "preset:hindi",
                path = "/json/stations/search?language=hindi&hidebroken=true&order=clickcount&reverse=true&limit=36",
            )
            "chill" -> queryStations(
                cacheKey = "preset:chill",
                path = "/json/stations/search?tag=chill&hidebroken=true&order=votes&reverse=true&limit=36",
            )
            "synthwave" -> queryStations(
                cacheKey = "preset:synthwave",
                path = "/json/stations/search?tag=synthwave&hidebroken=true&order=votes&reverse=true&limit=36",
            )
            "jazz" -> queryStations(
                cacheKey = "preset:jazz",
                path = "/json/stations/search?tag=jazz&hidebroken=true&order=clickcount&reverse=true&limit=36",
            )
            "news" -> queryStations(
                cacheKey = "preset:news",
                path = "/json/stations/search?tag=news&hidebroken=true&order=clickcount&reverse=true&limit=36",
            )
            else -> fetchPreset("india")
        }
    }

    suspend fun search(query: String): List<AudioItem> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()
        val encoded = URLEncoder.encode(clean, "UTF-8")
        queryStations(
            cacheKey = "search:${clean.lowercase(Locale.ROOT)}",
            path = "/json/stations/search?name=$encoded&hidebroken=true&order=clickcount&reverse=true&limit=36",
        )
    }

    suspend fun loadFavorites(): List<AudioItem> = withContext(Dispatchers.IO) {
        favoritesMutex.withLock { loadList(favoritesFile) }
    }

    suspend fun toggleFavorite(station: AudioItem): List<AudioItem> = withContext(Dispatchers.IO) {
        favoritesMutex.withLock {
            val current = loadList(favoritesFile).toMutableList()
            val idx = current.indexOfFirst { it.id == station.id }
            if (idx >= 0) current.removeAt(idx)
            else if (isSafePublicHttpUrl(station.streamUrl)) current.add(0, station)
            val trimmed = current.take(MAX_FAVORITES)
            saveList(favoritesFile, trimmed)
            trimmed
        }
    }

    suspend fun recordRecent(station: AudioItem): List<AudioItem> = withContext(Dispatchers.IO) {
        if (!isSafePublicHttpUrl(station.streamUrl)) return@withContext emptyList()
        recentsMutex.withLock {
            val current = loadList(recentsFile).filterNot { it.id == station.id }.toMutableList()
            current.add(0, station)
            val trimmed = current.take(MAX_RECENTS)
            saveList(recentsFile, trimmed)
            trimmed
        }
    }

    private fun queryStations(cacheKey: String, path: String): List<AudioItem> {
        val now = System.currentTimeMillis()
        synchronized(queryCache) {
            val cached = queryCache[cacheKey]
            if (cached != null && now - cached.first < CACHE_TTL_MS) return cached.second
        }
        val hosts = discoverHosts()
        var lastError: Exception? = null
        for (host in hosts) {
            try {
                val json = httpGetStrictHttps("https://$host$path")
                val parsed = parseStations(json)
                if (parsed.isNotEmpty()) {
                    cachedHost = host
                    cachedHostAtMs = now
                    synchronized(queryCache) {
                        queryCache[cacheKey] = now to parsed
                        if (queryCache.size > MAX_QUERY_CACHE) {
                            queryCache.entries.iterator().let { if (it.hasNext()) { it.next(); it.remove() } }
                        }
                    }
                    return parsed
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        if (lastError != null) throw lastError
        return emptyList()
    }

    private fun discoverHosts(): List<String> {
        val ordered = LinkedHashSet<String>()
        val now = System.currentTimeMillis()
        cachedHost?.takeIf { now - cachedHostAtMs < MIRROR_TTL_MS && isAllowedDirectoryHost(it) }?.let(ordered::add)
        runCatching {
            InetAddress.getAllByName(DNS_HOST).forEach { addr ->
                val name = addr.canonicalHostName?.lowercase(Locale.ROOT)?.trimEnd('.')
                if (name != null && isAllowedDirectoryHost(name)) {
                    ordered.add(name)
                }
            }
        }
        ordered.addAll(FALLBACK_HOSTS)
        return ordered.toList()
    }

    private fun isAllowedDirectoryHost(host: String): Boolean {
        val h = host.lowercase(Locale.ROOT).trimEnd('.')
        return h == DNS_HOST || h.endsWith(".radio-browser.info")
    }

    private fun httpGetStrictHttps(startUrl: String): String {
        var currentUrl = startUrl
        repeat(MAX_REDIRECTS + 1) {
            val uri = URI(currentUrl)
            val host = uri.host ?: throw IOException("Missing directory host")
            if (!"https".equals(uri.scheme, ignoreCase = true) || !isAllowedDirectoryHost(host)) {
                throw IOException("Blocked unexpected directory redirect")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IOException("Redirect without location")
                    currentUrl = uri.resolve(location).toString()
                    return@repeat
                }
                if (code !in 200..299) throw IOException("HTTP $code")
                return conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_JSON_BYTES) throw IOException("Directory response exceeded size limit")
                        out.write(buf, 0, n)
                    }
                    out.toString(StandardCharsets.UTF_8.name())
                }
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    private fun parseStations(raw: String): List<AudioItem> {
        val arr = JSONArray(raw)
        val out = ArrayList<AudioItem>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val uuid = o.optString("stationuuid").trim()
            val name = o.optString("name").trim().replace(WHITESPACE_RE, " ")
            val url = o.optString("url_resolved").ifBlank { o.optString("url") }.trim()
            if (name.isEmpty() || !isSafePublicHttpUrl(url)) continue
            val id = uuid.ifEmpty { url }
            if (!seen.add(id)) continue
            val country = o.optString("country").trim()
            val tags = o.optString("tags").split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(3).joinToString(" · ")
            val codec = o.optString("codec").trim().uppercase(Locale.ROOT)
            val bitrate = o.optInt("bitrate", 0).coerceAtLeast(0)
            val favicon = o.optString("favicon").trim().takeIf { isSafePublicHttpUrl(it) }
            val subtitle = listOf(country, tags).filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { "Live Radio" }
            out.add(
                AudioItem(
                    id = id,
                    title = name,
                    subtitle = subtitle,
                    streamUrl = url,
                    artworkUrl = favicon,
                    isLiveRadio = true,
                    country = country,
                    tags = tags,
                    codec = codec,
                    bitrateKbps = bitrate,
                )
            )
        }
        return out
    }

    private fun loadList(file: AtomicFile): List<AudioItem> {
        if (!file.baseFile.exists()) return emptyList()
        return runCatching {
            val bytes = file.openRead().use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_LIST_FILE_BYTES) throw IOException("List file too large")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            val arr = JSONArray(String(bytes, StandardCharsets.UTF_8))
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val url = o.optString("streamUrl")
                    if (id.isEmpty() || !isSafePublicHttpUrl(url)) continue
                    add(
                        AudioItem(
                            id = id,
                            title = o.optString("title", "Station"),
                            subtitle = o.optString("subtitle", "Live Radio"),
                            streamUrl = url,
                            artworkUrl = o.optString("artworkUrl").takeIf { isSafePublicHttpUrl(it) },
                            isLiveRadio = true,
                            country = o.optString("country"),
                            tags = o.optString("tags"),
                            codec = o.optString("codec"),
                            bitrateKbps = o.optInt("bitrateKbps", 0).coerceAtLeast(0),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveList(file: AtomicFile, items: List<AudioItem>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject()
                    .put("id", item.id)
                    .put("title", item.title)
                    .put("subtitle", item.subtitle)
                    .put("streamUrl", item.streamUrl)
                    .put("artworkUrl", item.artworkUrl ?: "")
                    .put("country", item.country)
                    .put("tags", item.tags)
                    .put("codec", item.codec)
                    .put("bitrateKbps", item.bitrateKbps)
            )
        }
        val out = file.startWrite()
        try {
            out.write(arr.toString().toByteArray(StandardCharsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
        }
    }

    companion object {
        private const val USER_AGENT = "RudraRadio/2.0"
        private const val DNS_HOST = "all.api.radio-browser.info"
        private val FALLBACK_HOSTS = listOf(
            "de1.api.radio-browser.info",
            "fi1.api.radio-browser.info",
            "nl1.api.radio-browser.info",
            "at1.api.radio-browser.info",
        )
        private const val CONNECT_TIMEOUT_MS = 2800
        private const val READ_TIMEOUT_MS = 4500
        private const val CACHE_TTL_MS = 3 * 60_000L
        private const val MIRROR_TTL_MS = 10 * 60_000L
        private const val MAX_REDIRECTS = 3
        private const val MAX_JSON_BYTES = 1024 * 1024
        private const val MAX_LIST_FILE_BYTES = 512 * 1024
        private const val MAX_QUERY_CACHE = 16
        private const val MAX_FAVORITES = 80
        private const val MAX_RECENTS = 20
        private val WHITESPACE_RE = Regex("\\s+")
        private val IPV4_LITERAL_RE = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

        /**
         * Rejects non-HTTP(S) schemes, userinfo credentials, control chars, localhost,
         * and numeric loopback/private/link-local IP literals (SSRF defense).
         */
        fun isSafePublicHttpUrl(raw: String?): Boolean {
            if (raw.isNullOrBlank() || raw.length > 2048) return false
            if (raw.any { it.code < 0x20 || it.code == 0x7F }) return false
            val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
            if (scheme != "http" && scheme != "https") return false
            if (uri.userInfo != null) return false
            val host = uri.host?.lowercase(Locale.ROOT)?.trim('[', ']', '.') ?: return false
            if (host.isEmpty() || host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return false

            val ipv4 = IPV4_LITERAL_RE.matchEntire(host)
            if (ipv4 != null) {
                val o = ipv4.groupValues.drop(1).map { it.toIntOrNull() ?: return false }
                if (o.any { it !in 0..255 }) return false
                val a = o[0]; val b = o[1]
                if (a == 0 || a == 10 || a == 127) return false
                if (a == 169 && b == 254) return false
                if (a == 172 && b in 16..31) return false
                if (a == 192 && b == 168) return false
                if (a == 100 && b in 64..127) return false // CGNAT
                if (a >= 224) return false // multicast / reserved
            } else if (host.contains(':')) {
                val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
                if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress || addr.isMulticastAddress
                ) return false
                if (addr is Inet6Address) {
                    val b0 = addr.address[0].toInt() and 0xFF
                    if (b0 == 0xFC || b0 == 0xFD) return false // IPv6 ULA
                } else if (addr is Inet4Address) {
                    val b0 = addr.address[0].toInt() and 0xFF
                    val b1 = addr.address[1].toInt() and 0xFF
                    if (b0 == 10 || b0 == 127 || (b0 == 169 && b1 == 254) || (b0 == 192 && b1 == 168)) return false
                }
            }
            return true
        }
    }
}
