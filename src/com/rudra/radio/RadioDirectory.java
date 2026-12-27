package com.rudra.radio;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.CancellationSignal;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Radio-Browser DNS mirror discovery, station search, favicon caching, and persisted favorites. */
final class RadioDirectory {
    private static final String USER_AGENT = "DetoxTVLauncher/1.0";
    private static final String DNS_HOST = "all.api.radio-browser.info";
    private static final String[] FALLBACK_HOSTS = {
            "de1.api.radio-browser.info",
            "fi1.api.radio-browser.info",
            "nl1.api.radio-browser.info",
            "at1.api.radio-browser.info"
    };
    private static final String FAVORITES_FILE = "music_radio_favorites.json";
    private static final String RECENTS_FILE = "radio-recents.json";
    private static final int MAX_RECENTS = 16;
    private static final String HIDDEN_STATIONS_PREF = "gamingRadioHiddenStationIds";
    private static final String COVER_DIR = "radio-covers";
    private static final int MAX_CACHED_COVERS = 80;
    private static final long FAVICON_TOUCH_INTERVAL_MS = 60_000L;
    private static final long FAVICON_FAIL_TTL_MS = 10 * 60_000L;
    private static final int MAX_FAVICON_NEG_CACHE = 64;
    private static final Object FAVICON_NEG_LOCK = new Object();
    private static final LinkedHashMap<String, Long> FAVICON_NEG_CACHE =
            new LinkedHashMap<String, Long>(32, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > MAX_FAVICON_NEG_CACHE;
                }
            };
    private static final int CONNECT_TIMEOUT_MS = 2200;
    private static final int READ_TIMEOUT_MS = 3800;
    private static final long QUERY_CACHE_TTL_MS = 3 * 60_000L;
    private static final int MAX_QUERY_CACHE = 16;
    private static final Object QUERY_CACHE_LOCK = new Object();
    private static final LinkedHashMap<String, CachedQuery> QUERY_CACHE =
            new LinkedHashMap<String, CachedQuery>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, CachedQuery> eldest) {
                    return size() > MAX_QUERY_CACHE;
                }
            };
    private static final class CachedQuery {
        final List<Station> stations;
        final long storedAtMs;
        CachedQuery(List<Station> stations, long storedAtMs) {
            this.stations = stations;
            this.storedAtMs = storedAtMs;
        }
    }
    private static final int MAX_JSON_BYTES = 1024 * 1024;
    private static final int MAX_FAVICON_BYTES = 1024 * 1024;
    private static final int MAX_STATIONS = 40;
    private static final long MIRROR_TTL_MS = 10 * 60_000L;
    private static final Object FAV_LOCK = new Object();
    private static final Object RECENT_LOCK = new Object();
    private static final Pattern XSPF_LOCATION_PATTERN = Pattern.compile(
            "<location\\b[^>]*>(.*?)</location>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern NUMERIC_IPV4_PATTERN = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern TOKEN_SPLIT_PATTERN = Pattern.compile("[,;/|\\s]+");
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern ICY_NEXT_KEY_PATTERN = Pattern.compile("'[\\s;]+[a-zA-Z]+='");
    private static final Pattern PLAYLIST_PARAM_PATTERN = Pattern.compile("=(?:pls|m3u|xspf)(?:$|&)");
    private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();
    private static final ExecutorService CANCEL_EXECUTOR = createCancelExecutor();
    private static final ExecutorService CLICK_EXECUTOR = createClickExecutor();
    private static List<Station> cachedFavorites;
    private static String cachedFavoritesPath;
    private static List<Station> cachedRecents;
    private static String cachedRecentsPath;

    static final String[][] GENRE_PRESETS = {
            {"saved", "Saved ★"},
            {"recent", "Recent"},
            {"india", "India"},
            {"lofi", "Lo-Fi"},
            {"hindi", "Hindi"},
            {"chill", "Chill"},
            {"synthwave", "Synth"},
            {"jazz", "Jazz"},
            {"news", "News"}
    };

    private static volatile String cachedBaseUrl;
    private static volatile long cachedBaseAtMs;

    static final class Station {
        final String id;
        final String name;
        final String streamUrl;
        final String countryCode;
        final String tags;
        final String language;
        final String languageCodes;
        final String codec;
        final int bitrate;
        final String favicon;
        final boolean hls;
        final boolean custom;
        final boolean lastCheckOk;

        Station(String id, String name, String streamUrl, String countryCode, String tags,
                String codec, int bitrate, String favicon, boolean hls, boolean custom) {
            this(id, name, streamUrl, countryCode, tags, "", "", codec, bitrate, favicon, hls, custom);
        }

        Station(String id, String name, String streamUrl, String countryCode, String tags,
                String language, String languageCodes, String codec, int bitrate,
                String favicon, boolean hls, boolean custom) {
            this(id, name, streamUrl, countryCode, tags, language, languageCodes, codec,
                    bitrate, favicon, hls, custom, false);
        }

        Station(String id, String name, String streamUrl, String countryCode, String tags,
                String language, String languageCodes, String codec, int bitrate,
                String favicon, boolean hls, boolean custom, boolean lastCheckOk) {
            this.id = id == null ? "" : id.trim();
            this.name = name == null ? "" : name.trim();
            this.streamUrl = streamUrl == null ? "" : streamUrl.trim();
            this.countryCode = countryCode == null ? "" : countryCode.trim().toUpperCase(Locale.ROOT);
            this.tags = tags == null ? "" : tags.trim();
            this.language = language == null ? "" : language.trim();
            this.languageCodes = languageCodes == null ? "" : languageCodes.trim();
            this.codec = codec == null ? "" : codec.trim().toUpperCase(Locale.ROOT);
            this.bitrate = Math.max(0, bitrate);
            this.favicon = favicon == null ? "" : favicon.trim();
            this.hls = hls;
            this.custom = custom;
            this.lastCheckOk = lastCheckOk;
        }

        String subtitle() {
            StringBuilder sb = new StringBuilder();
            if (!codec.isEmpty()) sb.append(codec);
            if (bitrate > 0) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(bitrate).append("k");
            }
            if (!countryCode.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(countryCode);
            }
            if (!tags.isEmpty()) {
                String cleanTag = compactTags(tags);
                if (!cleanTag.isEmpty()) {
                    if (sb.length() > 0) sb.append(" · ");
                    sb.append(cleanTag);
                }
            }
            return sb.length() > 0 ? sb.toString() : "Live Internet Radio";
        }
    }

    /** Optional directory filters. Empty values mean "Any". */
    static final class StationFilters {
        final String countryCode;
        final String language;
        final String genreTag;
        final String codec;
        final int minBitrate;

        StationFilters(String countryCode, String language, String genreTag, String codec, int minBitrate) {
            this.countryCode = countryCode == null ? "" : countryCode.trim().toUpperCase(Locale.ROOT);
            this.language = language == null ? "" : language.trim();
            this.genreTag = genreTag == null ? "" : genreTag.trim().toLowerCase(Locale.ROOT);
            this.codec = codec == null ? "" : codec.trim().toUpperCase(Locale.ROOT);
            this.minBitrate = Math.max(0, minBitrate);
        }

        boolean isEmpty() {
            return countryCode.isEmpty() && language.isEmpty() && genreTag.isEmpty()
                    && codec.isEmpty() && minBitrate == 0;
        }

        boolean matches(Station station) {
            if (station == null) return false;
            if (!countryCode.isEmpty() && !countryCode.equalsIgnoreCase(station.countryCode)) return false;
            if (!matchesLanguage(station, language)) return false;
            if (!matchesGenreTag(station.tags, genreTag)) return false;
            if (!matchesCodec(station.codec, codec)) return false;
            return minBitrate <= 0 || station.bitrate >= minBitrate;
        }

        boolean matchesAllowingMissingMeta(Station station) {
            if (station == null) return false;
            if (!countryCode.isEmpty() && !countryCode.equalsIgnoreCase(station.countryCode)) return false;
            boolean missingLanguage = station.language.isEmpty() && station.languageCodes.isEmpty();
            if (!missingLanguage && !matchesLanguage(station, language)) return false;
            if (!matchesGenreTag(station.tags, genreTag)) return false;
            if (!matchesCodec(station.codec, codec)) return false;
            return minBitrate <= 0 || station.bitrate == 0 || station.bitrate >= minBitrate;
        }
    }

    private static boolean matchesGenreTag(String stationTags, String filterTag) {
        if (filterTag.isEmpty()) return true;
        if (stationTags == null || stationTags.isEmpty()) return false;
        String lowerTags = stationTags.toLowerCase(Locale.ROOT);
        if (filterTag.indexOf(' ') >= 0 || filterTag.indexOf(',') >= 0) {
            return lowerTags.contains(filterTag);
        }
        for (String token : TOKEN_SPLIT_PATTERN.split(lowerTags)) {
            if (!token.isEmpty() && token.equals(filterTag)) return true;
        }
        return false;
    }

    private static final Map<String, Set<String>> LANGUAGE_ALIASES = buildLanguageAliases(new String[][]{
            {"hindi", "hi", "hin"},
            {"english", "en", "eng"},
            {"tamil", "ta", "tam"},
            {"bengali", "bn", "ben"},
            {"telugu", "te", "tel"},
            {"spanish", "es", "spa"},
            {"french", "fr", "fra", "fre"},
            {"german", "de", "deu", "ger"},
            {"japanese", "ja", "jpn"},
            {"korean", "ko", "kor"},
            {"portuguese", "pt", "por"}
    });

    private static Map<String, Set<String>> buildLanguageAliases(String[][] groups) {
        Map<String, Set<String>> map = new HashMap<>();
        for (String[] group : groups) {
            Set<String> aliases = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(group)));
            for (String alias : group) map.put(alias, aliases);
        }
        return Collections.unmodifiableMap(map);
    }

    private static boolean matchesLanguage(Station station, String filterLanguage) {
        if (filterLanguage.isEmpty()) return true;
        String needle = filterLanguage.toLowerCase(Locale.ROOT);
        Set<String> accepted = LANGUAGE_ALIASES.get(needle);
        return containsToken(station.language, needle, accepted)
                || containsToken(station.languageCodes, needle, accepted);
    }

    private static boolean containsToken(String raw, String needle, Set<String> accepted) {
        if (raw == null || raw.isEmpty()) return false;
        String lowerRaw = raw.toLowerCase(Locale.ROOT);
        if (needle.indexOf(' ') >= 0 || needle.indexOf(',') >= 0) {
            return lowerRaw.contains(needle);
        }
        for (String token : TOKEN_SPLIT_PATTERN.split(lowerRaw)) {
            if (token.isEmpty()) continue;
            if (accepted != null ? accepted.contains(token) : token.equals(needle)) return true;
        }
        return false;
    }

    private static boolean matchesCodec(String stationCodec, String filterCodec) {
        if (filterCodec.isEmpty()) return true;
        if (stationCodec.isEmpty()) return false;
        boolean allowAacPlus = "AAC".equalsIgnoreCase(filterCodec);
        for (String token : TOKEN_SPLIT_PATTERN.split(stationCodec)) {
            if (token.isEmpty()) continue;
            if (token.equalsIgnoreCase(filterCodec)) return true;
            if (allowAacPlus && "AAC+".equalsIgnoreCase(token)) return true;
        }
        return false;
    }

    private RadioDirectory() { }

    static String compactTags(String raw) {
        if (raw == null) return "";
        String[] parts = raw.split(",");
        StringBuilder out = new StringBuilder();
        int added = 0;
        for (String p : parts) {
            String t = p.trim();
            if (t.isEmpty() || t.length() > 24) continue;
            if (added > 0) out.append(", ");
            out.append(t);
            if (++added >= 2) break;
        }
        return out.toString();
    }

    static void trimQueryCache() {
        synchronized (QUERY_CACHE_LOCK) {
            QUERY_CACHE.clear();
        }
        synchronized (FAVICON_NEG_LOCK) {
            FAVICON_NEG_CACHE.clear();
        }
    }

    static void refreshMirrorCache() {
        cachedBaseUrl = null;
        cachedBaseAtMs = 0L;
        trimQueryCache();
    }

    private static List<String> candidateMirrors() {
        List<String> mirrors = new ArrayList<>();
        String current = cachedBaseUrl;
        if (current != null && System.currentTimeMillis() - cachedBaseAtMs < MIRROR_TTL_MS) {
            mirrors.add(current);
        }
        List<String> known = new ArrayList<>();
        for (String fb : FALLBACK_HOSTS) {
            String base = "https://" + fb;
            if (!mirrors.contains(base)) known.add(base);
        }
        Collections.shuffle(known);
        mirrors.addAll(known);
        return mirrors;
    }

    private static List<String> discoverMirrors(List<String> attempted) {
        List<String> discovered = new ArrayList<>();
        try {
            InetAddress[] resolved = InetAddress.getAllByName(DNS_HOST);
            if (resolved != null) {
                for (InetAddress addr : resolved) {
                    if (addr == null) continue;
                    String canonical = addr.getCanonicalHostName();
                    if (canonical != null) {
                        canonical = canonical.trim();
                        while (canonical.endsWith(".")) canonical = canonical.substring(0, canonical.length() - 1);
                    }
                    if (canonical != null && !canonical.isEmpty() && !isNumericIp(canonical)) {
                        String url = "https://" + canonical;
                        if (!discovered.contains(url)) discovered.add(url);
                    }
                }
                if (discovered.isEmpty() && resolved.length > 0) {
                    discovered.add("https://" + DNS_HOST);
                }
            }
        } catch (Exception ignored) { }
        return mergeMirrorUrls(attempted, discovered);
    }

    private static boolean isNumericIp(String host) {
        if (host == null || host.isEmpty()) return true;
        return host.indexOf(':') >= 0 || NUMERIC_IPV4_PATTERN.matcher(host).matches();
    }

    static List<String> mergeMirrorUrls(List<String> existing, List<String> discovered) {
        List<String> merged = new ArrayList<>();
        if (existing != null) {
            for (String url : existing) {
                if (isSupportedStreamUrl(url) && !isNumericIpUrl(url) && !merged.contains(url)) merged.add(url);
            }
        }
        if (discovered != null) {
            for (String url : discovered) {
                if (isSupportedStreamUrl(url) && !isNumericIpUrl(url) && !merged.contains(url)) merged.add(url);
            }
        }
        return merged;
    }

    private static boolean isNumericIpUrl(String rawUrl) {
        try {
            return isNumericIp(new URL(rawUrl).getHost());
        } catch (Exception ignored) {
            return false;
        }
    }

    static List<Station> fetchPreset(String presetKey, CancellationSignal signal) throws IOException {
        String key = presetKey == null ? "india" : presetKey.toLowerCase(Locale.ROOT);
        String query;
        switch (key) {
            case "lofi":
                query = "tag=lofi&order=votes&reverse=true&hidebroken=true&limit=" + MAX_STATIONS;
                break;
            case "hindi":
                query = "tag=hindi&order=votes&reverse=true&hidebroken=true&limit=" + MAX_STATIONS;
                break;
            case "chill":
                query = "tag=chillout&order=votes&reverse=true&hidebroken=true&limit=" + MAX_STATIONS;
                break;
            case "synthwave":
                query = "tag=synthwave&order=votes&reverse=true&hidebroken=true&limit=" + MAX_STATIONS;
                break;
            case "jazz":
                query = "tag=jazz&order=votes&reverse=true&hidebroken=true&limit=" + MAX_STATIONS;
                break;
            case "news":
                query = "countrycode=IN&tag=news&order=votes&reverse=true&hidebroken=true&limit=" + MAX_STATIONS;
                break;
            case "india":
            default:
                query = "countrycode=IN&order=votes&reverse=true&hidebroken=true&limit=" + MAX_STATIONS;
                break;
        }
        return queryStations("/json/stations/search?" + query, signal);
    }

    static List<Station> searchStations(String keyword, CancellationSignal signal) throws IOException {
        return searchStations(keyword, null, signal);
    }

    static String buildSearchQuery(String keyword, StationFilters filters) {
        String clean = keyword == null ? "" : WHITESPACE_PATTERN.matcher(keyword).replaceAll(" ").trim();
        StringBuilder query = new StringBuilder("/json/stations/search?");
        if (!clean.isEmpty()) appendQuery(query, "name", clean);
        if (filters != null) {
            if (!filters.countryCode.isEmpty()) appendQuery(query, "countrycode", filters.countryCode.toUpperCase(Locale.ROOT));
            if (!filters.language.isEmpty()) appendQuery(query, "language", filters.language.toLowerCase(Locale.ROOT));
            if (!filters.genreTag.isEmpty()) appendQuery(query, "tag", filters.genreTag.toLowerCase(Locale.ROOT));
            if (!filters.codec.isEmpty()) {
                String codecQuery = "AAC+".equalsIgnoreCase(filters.codec) ? "aac" : filters.codec.toLowerCase(Locale.ROOT);
                appendQuery(query, "codec", codecQuery);
            }
            if (filters.minBitrate > 0) appendQuery(query, "bitrateMin", String.valueOf(filters.minBitrate));
        }
        appendQuery(query, "order", "votes");
        appendQuery(query, "reverse", "true");
        appendQuery(query, "hidebroken", "true");
        appendQuery(query, "limit", String.valueOf(MAX_STATIONS));
        return query.toString();
    }

    static List<Station> searchStations(String keyword, StationFilters filters, CancellationSignal signal) throws IOException {
        String clean = keyword == null ? "" : WHITESPACE_PATTERN.matcher(keyword).replaceAll(" ").trim();
        if (filters == null && clean.isEmpty()) return fetchPreset("india", signal);
        List<Station> raw = queryStations(buildSearchQuery(clean, filters), signal);
        if (filters == null || filters.isEmpty() || raw.isEmpty()) return raw;
        List<Station> matched = new ArrayList<>();
        for (Station station : raw) {
            if (filters.matches(station)) matched.add(station);
        }
        // Only fall back per station when mirrors omitted language or bitrate=0, keeping
        // country, genre, codec, and any known positive bitrate strictly enforced.
        if (!matched.isEmpty()) return matched;
        List<Station> relaxed = new ArrayList<>();
        for (Station station : raw) {
            if (filters.matchesAllowingMissingMeta(station)) relaxed.add(station);
        }
        return relaxed;
    }

    private static void appendQuery(StringBuilder query, String key, String value) {
        if (query.charAt(query.length() - 1) != '?') query.append('&');
        try {
            query.append(key).append('=').append(URLEncoder.encode(value, "UTF-8"));
        } catch (Exception ignored) {
            query.append(key).append('=').append(value.replace(" ", "%20"));
        }
    }

    private static List<Station> queryStations(String pathAndQuery, CancellationSignal signal) throws IOException {
        synchronized (QUERY_CACHE_LOCK) {
            CachedQuery cached = QUERY_CACHE.get(pathAndQuery);
            if (cached != null && System.currentTimeMillis() - cached.storedAtMs < QUERY_CACHE_TTL_MS) {
                return new ArrayList<>(cached.stations);
            }
        }
        IOException lastError = null;
        boolean sawValidEmpty = false;
        List<String> attempted = new ArrayList<>();
        for (int pass = 0; pass < 2; pass++) {
            if (signal != null && signal.isCanceled()) return Collections.emptyList();
            List<String> candidates = pass == 0 ? candidateMirrors() : discoverMirrors(attempted);
            for (String base : candidates) {
                if (attempted.contains(base)) continue;
                attempted.add(base);
                if (signal != null && signal.isCanceled()) return Collections.emptyList();
                try {
                    byte[] data = httpGet(base + pathAndQuery, MAX_JSON_BYTES, signal);
                    if (data == null || data.length == 0) {
                        lastError = new IOException("Empty response from " + base);
                        continue;
                    }
                    List<Station> parsed = parseStationsJsonStrict(new String(data, StandardCharsets.UTF_8));
                    if (parsed == null) {
                        lastError = new IOException("Invalid JSON from " + base);
                        continue;
                    }
                    if (parsed.isEmpty()) {
                        sawValidEmpty = true;
                        continue;
                    }
                    cachedBaseUrl = base;
                    cachedBaseAtMs = System.currentTimeMillis();
                    synchronized (QUERY_CACHE_LOCK) {
                        QUERY_CACHE.put(pathAndQuery, new CachedQuery(new ArrayList<>(parsed), System.currentTimeMillis()));
                    }
                    return parsed;
                } catch (IOException err) {
                    lastError = err;
                }
            }
        }
        if (signal != null && signal.isCanceled()) return Collections.emptyList();
        if (sawValidEmpty) return Collections.emptyList();
        if (lastError != null) throw lastError;
        return Collections.emptyList();
    }

    static void reportClick(String stationUuid) {
        if (stationUuid == null || stationUuid.isEmpty() || stationUuid.startsWith("custom:")) return;
        CLICK_EXECUTOR.execute(() -> {
            String base = cachedBaseUrl != null ? cachedBaseUrl : "https://" + FALLBACK_HOSTS[0];
            try {
                httpGet(base + "/json/url/" + URLEncoder.encode(stationUuid, "UTF-8"), 16 * 1024, null);
            } catch (Exception ignored) { }
        });
    }

    private static String safeJsonString(JSONObject obj, String key) {
        if (obj == null || key == null || obj.isNull(key)) return "";
        String value = obj.optString(key, "");
        if (value == null) return "";
        String trimmed = value.trim();
        return "null".equals(trimmed) ? "" : trimmed;
    }

    static List<Station> parseStationsJson(String jsonText) {
        List<Station> parsed = parseStationsJsonStrict(jsonText);
        return parsed == null ? new ArrayList<>() : parsed;
    }

    private static List<Station> parseStationsJsonStrict(String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) return null;
        try {
            JSONArray array = new JSONArray(jsonText);
            Map<String, Station> dedup = new LinkedHashMap<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) continue;
                String name = WHITESPACE_PATTERN.matcher(safeJsonString(item, "name")).replaceAll(" ").trim();
                String streamUrl = safeJsonString(item, "url_resolved");
                if (streamUrl.isEmpty()) streamUrl = safeJsonString(item, "url");
                if (!isSupportedStreamUrl(streamUrl) || name.isEmpty()) continue;
                String uuid = safeJsonString(item, "stationuuid");
                if (uuid.isEmpty()) uuid = "url:" + streamUrl;
                String cc = safeJsonString(item, "countrycode");
                String tags = safeJsonString(item, "tags");
                String language = safeJsonString(item, "language");
                String languageCodes = safeJsonString(item, "languagecodes");
                String codec = safeJsonString(item, "codec");
                int bitrate = item.optInt("bitrate", 0);
                String favicon = safeJsonString(item, "favicon");
                boolean hls = item.optInt("hls", 0) == 1 || streamUrl.toLowerCase(Locale.ROOT).contains(".m3u8");
                boolean lastCheckOk = item.optInt("lastcheckok", 0) == 1;
                Station candidate = new Station(uuid, name, streamUrl, cc, tags,
                        language, languageCodes, codec, bitrate, favicon, hls, false, lastCheckOk);
                Station existing = dedup.get(streamUrl);
                if (existing == null
                        || (candidate.lastCheckOk && !existing.lastCheckOk)
                        || (candidate.lastCheckOk == existing.lastCheckOk && candidate.bitrate > existing.bitrate)) {
                    dedup.put(streamUrl, candidate);
                }
            }
            return new ArrayList<>(dedup.values());
        } catch (Exception ignored) {
            return null;
        }
    }

    static boolean isSupportedStreamUrl(String url) {
        if (url == null) return false;
        String lower = url.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    static List<Station> loadFavorites(Context context) {
        if (context == null) return Collections.emptyList();
        synchronized (FAV_LOCK) {
            return new ArrayList<>(loadFavoritesLocked(context));
        }
    }

    private static List<Station> loadFavoritesLocked(Context context) {
        File file = new File(context.getFilesDir(), FAVORITES_FILE);
        String path = file.getAbsolutePath();
        if (cachedFavorites != null && path.equals(cachedFavoritesPath)) {
            return cachedFavorites;
        }
        List<Station> loaded = readStationsFile(file);
        cachedFavorites = new ArrayList<>(loaded);
        cachedFavoritesPath = path;
        return cachedFavorites;
    }

    private static List<Station> readStationsFile(File file) {
        if (!file.isFile() || file.length() > 2 * 1024 * 1024L) return new ArrayList<>();
        byte[] bytes = null;
        try (FileInputStream in = new FileInputStream(file)) {
            bytes = readAll(in, 2 * 1024 * 1024);
            List<Station> parsed = parseFavoritesJsonStrict(new String(bytes, StandardCharsets.UTF_8));
            if (parsed != null) return parsed;
        } catch (Exception ignored) { }
        if (bytes != null && bytes.length > 0) backupCorruptFile(file, bytes);
        return new ArrayList<>();
    }

    private static void backupCorruptFile(File file, byte[] bytes) {
        try {
            File backup = new File(file.getParentFile(), file.getName() + ".corrupt");
            AtomicFile atomic = new AtomicFile(backup);
            FileOutputStream out = null;
            try {
                out = atomic.startWrite();
                out.write(bytes);
                atomic.finishWrite(out);
            } catch (IOException | RuntimeException e) {
                if (out != null) atomic.failWrite(out);
            }
        } catch (Exception ignored) { }
    }

    static List<Station> parseFavoritesJson(String jsonText) {
        List<Station> parsed = parseFavoritesJsonStrict(jsonText);
        return parsed == null ? new ArrayList<>() : parsed;
    }

    private static List<Station> parseFavoritesJsonStrict(String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) return new ArrayList<>();
        List<Station> out = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(jsonText);
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o == null) continue;
                String id = safeJsonString(o, "id");
                String name = safeJsonString(o, "name");
                String url = safeJsonString(o, "streamUrl");
                if (id.isEmpty() || name.isEmpty() || !isSupportedStreamUrl(url)) continue;
                out.add(new Station(
                        id, name, url,
                        safeJsonString(o, "countryCode"),
                        safeJsonString(o, "tags"),
                        safeJsonString(o, "language"),
                        safeJsonString(o, "languageCodes"),
                        safeJsonString(o, "codec"),
                        o.optInt("bitrate", 0),
                        safeJsonString(o, "favicon"),
                        o.optBoolean("hls", false),
                        o.optBoolean("custom", false),
                        o.optBoolean("lastCheckOk", false)));
            }
            return out;
        } catch (Exception ignored) {
            return null;
        }
    }

    static String serializeFavorites(List<Station> stations) {
        JSONArray array = new JSONArray();
        if (stations != null) {
            for (Station s : stations) {
                if (s == null || !isSupportedStreamUrl(s.streamUrl)) continue;
                try {
                    JSONObject o = new JSONObject();
                    o.put("id", s.id);
                    o.put("name", s.name);
                    o.put("streamUrl", s.streamUrl);
                    o.put("countryCode", s.countryCode);
                    o.put("tags", s.tags);
                    o.put("language", s.language);
                    o.put("languageCodes", s.languageCodes);
                    o.put("codec", s.codec);
                    o.put("bitrate", s.bitrate);
                    o.put("favicon", s.favicon);
                    o.put("hls", s.hls);
                    o.put("custom", s.custom);
                    o.put("lastCheckOk", s.lastCheckOk);
                    array.put(o);
                } catch (Exception ignored) { }
            }
        }
        return array.toString();
    }

    private static boolean writeStationsAtomic(File file, List<Station> stations) {
        AtomicFile atomic = new AtomicFile(file);
        FileOutputStream out = null;
        try {
            out = atomic.startWrite();
            out.write(serializeFavorites(stations).getBytes(StandardCharsets.UTF_8));
            atomic.finishWrite(out);
            return true;
        } catch (IOException | RuntimeException e) {
            if (out != null) atomic.failWrite(out);
            return false;
        }
    }

    private static void saveFavoritesLocked(Context context, List<Station> stations) {
        if (context == null) return;
        File file = new File(context.getFilesDir(), FAVORITES_FILE);
        if (writeStationsAtomic(file, stations)) {
            cachedFavorites = new ArrayList<>(stations);
            cachedFavoritesPath = file.getAbsolutePath();
        }
    }

    static List<Station> loadRecents(Context context) {
        if (context == null) return Collections.emptyList();
        synchronized (RECENT_LOCK) {
            return new ArrayList<>(loadRecentsLocked(context));
        }
    }

    private static List<Station> loadRecentsLocked(Context context) {
        File file = new File(context.getFilesDir(), RECENTS_FILE);
        String path = file.getAbsolutePath();
        if (cachedRecents != null && path.equals(cachedRecentsPath)) {
            return cachedRecents;
        }
        List<Station> loaded = readStationsFile(file);
        cachedRecents = new ArrayList<>(loaded);
        cachedRecentsPath = path;
        return cachedRecents;
    }

    static void recordRecentStation(Context context, Station station) {
        if (context == null || station == null || !isSupportedStreamUrl(station.streamUrl)) return;
        synchronized (RECENT_LOCK) {
            List<Station> list = new ArrayList<>(loadRecentsLocked(context));
            for (int i = list.size() - 1; i >= 0; i--) {
                if (sameStation(list.get(i), station)) list.remove(i);
            }
            list.add(0, station);
            while (list.size() > MAX_RECENTS) list.remove(list.size() - 1);
            saveRecentsLocked(context, list);
        }
    }

    private static void saveRecentsLocked(Context context, List<Station> stations) {
        if (context == null) return;
        File file = new File(context.getFilesDir(), RECENTS_FILE);
        if (writeStationsAtomic(file, stations)) {
            cachedRecents = new ArrayList<>(stations);
            cachedRecentsPath = file.getAbsolutePath();
        }
    }

    static String parseIcyStreamTitle(String rawMeta) {
        if (rawMeta == null || rawMeta.isEmpty()) return null;
        String lower = rawMeta.toLowerCase(Locale.ROOT);
        int idx = lower.indexOf("streamtitle='");
        if (idx < 0) return null;
        int start = idx + 13;
        int end = rawMeta.indexOf("';", start);
        if (end < 0) {
            Matcher nextKey = ICY_NEXT_KEY_PATTERN.matcher(rawMeta);
            if (nextKey.find(start)) {
                end = nextKey.start();
            } else {
                String trimmedMeta = rawMeta.trim();
                int lastQuote = rawMeta.lastIndexOf('\'');
                if (trimmedMeta.endsWith("'") && lastQuote >= start) {
                    end = lastQuote;
                } else {
                    end = rawMeta.indexOf('\'', start);
                }
            }
        }
        if (end < 0) end = rawMeta.length();
        String title = WHITESPACE_PATTERN.matcher(rawMeta.substring(start, end)).replaceAll(" ").trim();
        while (title.startsWith("-") || title.startsWith("·")) title = title.substring(1).trim();
        while (title.endsWith("-") || title.endsWith("·")) title = title.substring(0, title.length() - 1).trim();
        if (title.isEmpty() || "null".equalsIgnoreCase(title)
                || title.startsWith("http://") || title.startsWith("https://")) {
            return null;
        }
        return title;
    }

    private static String decodeIcyText(byte[] bytes, int len) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, 0, len))
                    .toString();
        } catch (CharacterCodingException ignored) {
            return new String(bytes, 0, len, StandardCharsets.ISO_8859_1);
        }
    }

    static String fetchIcyStreamTitle(String streamUrl, CancellationSignal signal) {
        if (!isSupportedStreamUrl(streamUrl) || looksLikePlaylistUrl(streamUrl)) return null;
        String currentUrl = streamUrl.trim();
        for (int hop = 0; hop < 4; hop++) {
            String lower = currentUrl.toLowerCase(Locale.ROOT);
            if (lower.contains(".m3u8")) return null;
            HttpURLConnection conn = null;
            try {
                if (signal != null && signal.isCanceled()) return null;
                conn = (HttpURLConnection) new URL(currentUrl).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setUseCaches(false);
                conn.setConnectTimeout(2800);
                conn.setReadTimeout(2800);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                conn.setRequestProperty("Icy-MetaData", "1");
                attachCancelDisconnect(signal, conn);
                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER || code == 307 || code == 308) {
                    String resolved = resolveRedirectUrl(currentUrl, conn.getHeaderField("Location"));
                    if (!isSupportedStreamUrl(resolved)) return null;
                    currentUrl = resolved;
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) return null;
                String metaintHeader = conn.getHeaderField("icy-metaint");
                if (metaintHeader == null || metaintHeader.trim().isEmpty()) return null;
                int metaint = Integer.parseInt(metaintHeader.trim());
                if (metaint <= 0 || metaint > 128 * 1024) return null;
                try (InputStream in = conn.getInputStream()) {
                    int remaining = metaint;
                    byte[] skipBuf = new byte[4096];
                    while (remaining > 0) {
                        if (signal != null && signal.isCanceled()) return null;
                        int read = in.read(skipBuf, 0, Math.min(skipBuf.length, remaining));
                        if (read <= 0) return null;
                        remaining -= read;
                    }
                    int lenByte = in.read();
                    if (lenByte <= 0) return null;
                    int metaLen = Math.min(4080, lenByte * 16);
                    byte[] metaBytes = new byte[metaLen];
                    int got = 0;
                    while (got < metaLen) {
                        if (signal != null && signal.isCanceled()) return null;
                        int r = in.read(metaBytes, got, metaLen - got);
                        if (r <= 0) break;
                        got += r;
                    }
                    return parseIcyStreamTitle(decodeIcyText(metaBytes, got));
                }
            } catch (Exception ignored) {
                return null;
            } finally {
                if (signal != null) signal.setOnCancelListener(null);
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

    /** Only unwraps .pls/.m3u/.xspf playlists off the main thread; direct audio/HLS streams pass straight to MediaPlayer. */
    static boolean looksLikePlaylistUrl(String rawUrl) {
        if (!isSupportedStreamUrl(rawUrl)) return false;
        String lower = rawUrl.trim().toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        if (path.endsWith(".m3u8") || lower.contains(".m3u8?")) return false;
        return path.endsWith(".pls") || path.endsWith(".m3u") || path.endsWith(".xspf")
                || lower.contains(".pls?") || lower.contains(".m3u?") || lower.contains(".xspf?")
                || (q >= 0 && PLAYLIST_PARAM_PATTERN.matcher(lower.substring(q)).find());
    }

    private static boolean looksLikeDirectAudioUrl(String rawUrl) {
        String lower = rawUrl.trim().toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        return path.endsWith(".m3u8") || lower.contains(".m3u8?")
                || path.endsWith(".mp3") || path.endsWith(".aac") || path.endsWith(".ogg")
                || path.endsWith(".opus") || path.endsWith(".flac") || path.endsWith(".m4a")
                || path.endsWith(".wav");
    }

    /** Follows HTTP redirects and unwraps .pls/.m3u/.xspf radio playlists off the main thread before MediaPlayer starts. */
    static String resolvePlayableStreamUrl(String rawUrl, CancellationSignal signal) {
        if (!isSupportedStreamUrl(rawUrl)) return rawUrl;
        String currentUrl = rawUrl.trim();
        if (!looksLikePlaylistUrl(currentUrl) && looksLikeDirectAudioUrl(currentUrl)) return currentUrl;
        for (int hop = 0; hop < 4; hop++) {
            if (signal != null && signal.isCanceled()) return currentUrl;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(currentUrl).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(3000);
                conn.setRequestProperty("User-Agent", USER_AGENT);
                attachCancelDisconnect(signal, conn);
                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER || code == 307 || code == 308) {
                    String location = conn.getHeaderField("Location");
                    String resolved = resolveRedirectUrl(currentUrl, location);
                    if (!isSupportedStreamUrl(resolved)) return currentUrl;
                    currentUrl = resolved;
                    continue;
                }
                String lowerUrl = currentUrl.toLowerCase(Locale.ROOT);
                String ct = conn.getContentType();
                String lowerCt = ct == null ? "" : ct.toLowerCase(Locale.ROOT);
                boolean isHls = lowerUrl.contains(".m3u8") || lowerCt.contains("vnd.apple.mpegurl");
                boolean isPlaylist = !isHls && (looksLikePlaylistUrl(currentUrl)
                        || lowerCt.contains("scpls") || lowerCt.contains("pls+xml")
                        || lowerCt.contains("x-mpegurl") || lowerCt.contains("mpegurl")
                        || lowerCt.contains("xspf+xml"));
                if (isPlaylist && code == HttpURLConnection.HTTP_OK) {
                    try (InputStream in = conn.getInputStream()) {
                        byte[] data = readAllBounded(in, 32 * 1024);
                        String extracted = extractPlaylistStreamUrl(new String(data, StandardCharsets.UTF_8), currentUrl);
                        if (isSupportedStreamUrl(extracted)) {
                            currentUrl = extracted;
                            if (!looksLikePlaylistUrl(currentUrl) && looksLikeDirectAudioUrl(currentUrl)) {
                                return currentUrl;
                            }
                            continue;
                        }
                    }
                }
                return currentUrl;
            } catch (Exception ignored) {
                return currentUrl;
            } finally {
                if (signal != null) signal.setOnCancelListener(null);
                if (conn != null) conn.disconnect();
            }
        }
        return currentUrl;
    }

    static String resolveRedirectUrl(String baseUrl, String location) {
        if (location == null) return null;
        String trimmed = location.trim();
        if (trimmed.isEmpty()) return null;
        try {
            return new URL(new URL(baseUrl), trimmed).toString();
        } catch (Exception ignored) {
            return trimmed;
        }
    }

    static String extractPlaylistStreamUrl(String body) {
        return extractPlaylistStreamUrl(body, null);
    }

    static String extractPlaylistStreamUrl(String body, String playlistUrl) {
        if (body == null || body.isEmpty()) return null;
        String trimmedBody = body.charAt(0) == '\uFEFF' ? body.substring(1).trim() : body.trim();
        if (trimmedBody.isEmpty() || trimmedBody.contains("#EXT-X-")) return null;
        if (trimmedBody.startsWith("<")) {
            Matcher matcher = XSPF_LOCATION_PATTERN.matcher(trimmedBody);
            while (matcher.find()) {
                String candidate = decodeBasicXmlEntities(matcher.group(1).trim());
                String resolved = resolvePlaylistEntry(candidate, playlistUrl);
                if (isSupportedStreamUrl(resolved)) return resolved;
            }
            return null;
        }
        for (String rawLine : trimmedBody.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")
                    || line.startsWith("[") || line.startsWith("<")) {
                continue;
            }
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.startsWith("file")) {
                int eq = line.indexOf('=');
                if (eq > 0 && lower.substring(0, eq).trim().matches("file\\d*")) {
                    String candidate = line.substring(eq + 1).trim();
                    String resolved = resolvePlaylistEntry(candidate, playlistUrl);
                    if (isSupportedStreamUrl(resolved)) return resolved;
                    continue;
                }
            }
            int eq = line.indexOf('=');
            if (eq > 0 && !line.contains("://")) {
                String keyPart = line.substring(0, eq).trim();
                if (!keyPart.contains("/") && !keyPart.contains("?") && !keyPart.contains(".")) {
                    continue;
                }
            }
            String resolved = resolvePlaylistEntry(line, playlistUrl);
            if (isSupportedStreamUrl(resolved)) return resolved;
        }
        return null;
    }

    private static String decodeBasicXmlEntities(String raw) {
        return raw.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'");
    }

    private static String resolvePlaylistEntry(String entry, String playlistUrl) {
        if (isSupportedStreamUrl(entry)) return entry;
        return playlistUrl == null ? entry : resolveRedirectUrl(playlistUrl, entry);
    }

    private static byte[] readAllBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        for (int n; total < maxBytes && (n = in.read(buf, 0, Math.min(buf.length, maxBytes - total))) != -1; ) {
            total += n;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static boolean isFavorite(Context context, Station station) {
        if (context == null || station == null) return false;
        for (Station item : loadFavorites(context)) {
            if (sameStation(item, station)) return true;
        }
        return false;
    }

    static boolean toggleFavorite(Context context, Station station) {
        if (context == null || station == null || !isSupportedStreamUrl(station.streamUrl)) return false;
        synchronized (FAV_LOCK) {
            List<Station> list = new ArrayList<>(loadFavoritesLocked(context));
            for (int i = 0; i < list.size(); i++) {
                if (sameStation(list.get(i), station)) {
                    list.remove(i);
                    saveFavoritesLocked(context, list);
                    return false;
                }
            }
            list.add(0, station);
            saveFavoritesLocked(context, list);
            return true;
        }
    }

    static boolean removeFavorite(Context context, Station station) {
        if (context == null || station == null) return false;
        synchronized (FAV_LOCK) {
            List<Station> list = new ArrayList<>(loadFavoritesLocked(context));
            for (int i = 0; i < list.size(); i++) {
                if (sameStation(list.get(i), station)) {
                    list.remove(i);
                    saveFavoritesLocked(context, list);
                    return true;
                }
            }
            return false;
        }
    }

    static int hiddenStationCount(Context context) {
        return context == null ? 0 : context.getSharedPreferences("config", 0)
                .getStringSet(HIDDEN_STATIONS_PREF, Collections.emptySet()).size();
    }

    static boolean hideStation(Context context, Station station) {
        if (context == null || station == null) return false;
        String key = stationKey(station);
        if (key.isEmpty()) return false;
        android.content.SharedPreferences prefs = context.getSharedPreferences("config", 0);
        Set<String> hidden = new HashSet<>(prefs.getStringSet(HIDDEN_STATIONS_PREF, Collections.emptySet()));
        if (!hidden.add(key)) return false;
        prefs.edit().putStringSet(HIDDEN_STATIONS_PREF, hidden).apply();
        return true;
    }

    static void restoreHiddenStations(Context context) {
        if (context != null) context.getSharedPreferences("config", 0).edit()
                .remove(HIDDEN_STATIONS_PREF).apply();
    }

    static List<Station> visibleStations(Context context, List<Station> stations) {
        if (stations == null || stations.isEmpty()) return new ArrayList<>();
        if (context == null) return new ArrayList<>(stations);
        Set<String> hidden = context.getSharedPreferences("config", 0)
                .getStringSet(HIDDEN_STATIONS_PREF, Collections.emptySet());
        if (hidden.isEmpty()) return new ArrayList<>(stations);
        List<Station> visible = new ArrayList<>(stations.size());
        for (Station station : stations) {
            if (station != null && !hidden.contains(stationKey(station))) visible.add(station);
        }
        return visible;
    }

    private static String stationKey(Station station) {
        if (station == null) return "";
        return !station.id.isEmpty() ? station.id : station.streamUrl;
    }

    static Station addCustomStation(Context context, String name, String streamUrl) {
        String cleanUrl = streamUrl == null ? "" : streamUrl.trim();
        if (!isSupportedStreamUrl(cleanUrl)) return null;
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty()) cleanName = cleanUrl.replaceFirst("^https?://", "");
        String id = "custom:" + hexKey(cleanUrl);
        Station station = new Station(id, cleanName, cleanUrl, "", "Custom", "STREAM", 0, "",
                cleanUrl.toLowerCase(Locale.ROOT).contains(".m3u8"), true);
        synchronized (FAV_LOCK) {
            List<Station> list = new ArrayList<>(loadFavoritesLocked(context));
            for (int i = 0; i < list.size(); i++) {
                if (sameStation(list.get(i), station)) {
                    list.remove(i);
                    break;
                }
            }
            list.add(0, station);
            saveFavoritesLocked(context, list);
        }
        return station;
    }

    static boolean sameStation(Station a, Station b) {
        if (a == null || b == null) return false;
        if (!a.id.isEmpty() && a.id.equals(b.id)) return true;
        return !a.streamUrl.isEmpty() && a.streamUrl.equals(b.streamUrl);
    }

    static Bitmap loadOrFetchFavicon(Context context, Station station, CancellationSignal signal) {
        if (context == null || station == null || station.favicon.isEmpty()) return null;
        if (!isSupportedStreamUrl(station.favicon)) return null;
        if (signal != null && signal.isCanceled()) return null;
        File dir = new File(context.getFilesDir(), COVER_DIR);
        File file = new File(dir, hexKey(station.favicon) + ".png");
        if (file.isFile() && file.length() > 64 && file.length() <= MAX_FAVICON_BYTES) {
            Bitmap cached = decodeBounded(file.getAbsolutePath());
            if (cached != null) {
                long now = System.currentTimeMillis();
                if (now - file.lastModified() > FAVICON_TOUCH_INTERVAL_MS) {
                    file.setLastModified(now);
                }
                return cached;
            }
        }
        if (isFaviconRecentlyFailed(station.favicon)) return null;
        try {
            byte[] bytes = httpGet(station.favicon, MAX_FAVICON_BYTES, signal);
            if (signal != null && signal.isCanceled()) return null;
            if (bytes == null || bytes.length < 64) {
                markFaviconFailed(station.favicon);
                return null;
            }
            Bitmap bmp = decodeBoundedBytes(bytes);
            if (bmp == null) {
                markFaviconFailed(station.favicon);
                return null;
            }
            clearFaviconFailed(station.favicon);
            if (signal != null && signal.isCanceled()) return null;
            try {
                if (!dir.isDirectory()) dir.mkdirs();
                AtomicFile atomic = new AtomicFile(file);
                FileOutputStream out = null;
                try {
                    out = atomic.startWrite();
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
                    atomic.finishWrite(out);
                    pruneCoverCache(dir, file);
                } catch (Exception e) {
                    if (out != null) atomic.failWrite(out);
                }
            } catch (Exception ignored) { }
            return bmp;
        } catch (Exception ignored) {
            if (signal == null || !signal.isCanceled()) {
                markFaviconFailed(station.favicon);
            }
            return null;
        }
    }

    private static boolean isFaviconRecentlyFailed(String url) {
        synchronized (FAVICON_NEG_LOCK) {
            Long failedAt = FAVICON_NEG_CACHE.get(url);
            if (failedAt == null) return false;
            if (System.currentTimeMillis() - failedAt < FAVICON_FAIL_TTL_MS) return true;
            FAVICON_NEG_CACHE.remove(url);
            return false;
        }
    }

    private static void markFaviconFailed(String url) {
        synchronized (FAVICON_NEG_LOCK) {
            FAVICON_NEG_CACHE.put(url, System.currentTimeMillis());
        }
    }

    private static void clearFaviconFailed(String url) {
        synchronized (FAVICON_NEG_LOCK) {
            FAVICON_NEG_CACHE.remove(url);
        }
    }

    private static void pruneCoverCache(File dir, File keep) {
        File[] files = dir.listFiles();
        if (files == null || files.length <= MAX_CACHED_COVERS) return;
        final long[] mtimes = new long[files.length];
        Integer[] order = new Integer[files.length];
        for (int i = 0; i < files.length; i++) {
            mtimes[i] = files[i].lastModified();
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Long.compare(mtimes[a], mtimes[b]));
        int toDelete = files.length - MAX_CACHED_COVERS;
        for (int idx : order) {
            if (toDelete <= 0) break;
            File f = files[idx];
            if (f.equals(keep) || !f.isFile()) continue;
            if (f.delete()) toDelete--;
        }
    }

    private static int computeBoundedSampleSize(BitmapFactory.Options bounds) {
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 2048 || bounds.outHeight > 2048) {
            return -1;
        }
        int sample = 1;
        while (Math.max(bounds.outWidth / sample, bounds.outHeight / sample) > 256) sample *= 2;
        return sample;
    }

    private static Bitmap decodeBounded(String path) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bounds);
            int sample = computeBoundedSampleSize(bounds);
            if (sample < 1) return null;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(path, opts);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Bitmap decodeBoundedBytes(byte[] data) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        int sample = computeBoundedSampleSize(bounds);
        if (sample < 1) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
    }

    private static String hexKey(String raw) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest((raw == null ? "" : raw).getBytes(StandardCharsets.UTF_8));
            int count = Math.min(16, d.length);
            char[] hex = new char[count * 2];
            for (int i = 0; i < count; i++) {
                int v = d[i] & 0xFF;
                hex[i * 2] = HEX_CHARS[v >>> 4];
                hex[i * 2 + 1] = HEX_CHARS[v & 0x0F];
            }
            return new String(hex);
        } catch (Exception e) {
            return Integer.toHexString(raw == null ? 0 : raw.hashCode());
        }
    }

    private static ExecutorService createCancelExecutor() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                0, 4, 15L, TimeUnit.SECONDS, new SynchronousQueue<>(), r -> {
            Thread t = new Thread(r, "DetoxRadioCancel");
            t.setDaemon(true);
            return t;
        });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static ExecutorService createClickExecutor() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                0, 1, 20L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(16), r -> {
            Thread t = new Thread(r, "DetoxRadioClick");
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.DiscardOldestPolicy());
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static void attachCancelDisconnect(CancellationSignal signal, HttpURLConnection conn) {
        if (signal == null || conn == null) return;
        signal.setOnCancelListener(() -> {
            try {
                CANCEL_EXECUTOR.execute(() -> {
                    try {
                        conn.disconnect();
                    } catch (Exception ignored) { }
                });
            } catch (RuntimeException ignored) { }
        });
    }

    private static byte[] httpGet(String urlStr, int maxBytes, CancellationSignal signal) throws IOException {
        String currentUrl = urlStr;
        for (int hop = 0; hop < 4; hop++) {
            if (signal != null && signal.isCanceled()) return null;
            HttpURLConnection conn = (HttpURLConnection) new URL(currentUrl).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            attachCancelDisconnect(signal, conn);
            try {
                int code = conn.getResponseCode();
                if (code == HttpURLConnection.HTTP_MOVED_PERM || code == HttpURLConnection.HTTP_MOVED_TEMP
                        || code == HttpURLConnection.HTTP_SEE_OTHER || code == 307 || code == 308) {
                    String location = conn.getHeaderField("Location");
                    String resolved = resolveRedirectUrl(currentUrl, location);
                    if (!isSupportedStreamUrl(resolved)) throw new IOException("Invalid redirect location");
                    currentUrl = resolved;
                    continue;
                }
                if (code != HttpURLConnection.HTTP_OK) throw new IOException("HTTP " + code);
                try (InputStream in = conn.getInputStream()) {
                    return readAll(in, maxBytes);
                }
            } finally {
                if (signal != null) signal.setOnCancelListener(null);
                conn.disconnect();
            }
        }
        throw new IOException("Too many redirects");
    }

    private static byte[] readAll(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        for (int n; (n = in.read(buf)) != -1; ) {
            total += n;
            if (total > maxBytes) throw new IOException("Response too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
