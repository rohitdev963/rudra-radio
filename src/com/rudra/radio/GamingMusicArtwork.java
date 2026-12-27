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
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Disk cache and iTunes Search online cover/artist lookup for bundled and local music tracks. */
final class GamingMusicArtwork {
    private static final String DIR_NAME = "music-covers";
    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int READ_TIMEOUT_MS = 4000;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_CACHE_DECODE_DIM = 400;
    private static final int MAX_CACHED_COVERS = 400;
    private static final int MAX_MISS_FILES = 1000;
    private static final long MISS_TTL_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final int FETCH_ERROR = -1;
    private static final int FETCH_NO_MATCH = 0;
    private static final int FETCH_SAVED = 1;
    private static final ExecutorService CANCEL_EXECUTOR = createCancelExecutor();

    private static ExecutorService createCancelExecutor() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                0, 1, 15L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread t = new Thread(r, "DetoxMusicArtCancel");
            t.setDaemon(true);
            return t;
        });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    static final class CachedArt {
        final Bitmap bitmap;
        final String artist;
        final String album;
        CachedArt(Bitmap bitmap, String artist, String album) {
            this.bitmap = bitmap;
            this.artist = artist;
            this.album = album;
        }
    }

    interface ProgressCallback {
        void onProgress(int checked, int total, int downloaded, String currentTitle);
    }

    private GamingMusicArtwork() { }

    private static File dir(Context context) {
        return new File(context.getFilesDir(), DIR_NAME);
    }

    private static String hexKey(String rawKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((rawKey == null ? "" : rawKey).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16 && i < digest.length; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i] & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(rawKey == null ? 0 : rawKey.hashCode());
        }
    }

    private static File imageFile(Context context, String trackKey) {
        return new File(dir(context), hexKey(trackKey) + ".jpg");
    }

    private static File metaFile(Context context, String trackKey) {
        return new File(dir(context), hexKey(trackKey) + ".json");
    }

    private static File missFile(Context context, String trackKey) {
        return new File(dir(context), hexKey(trackKey) + ".miss");
    }

    private static boolean hasRecentMiss(Context context, String trackKey) {
        if (context == null || trackKey == null || trackKey.isEmpty()) return false;
        File miss = missFile(context, trackKey);
        if (!miss.isFile()) return false;
        long age = System.currentTimeMillis() - miss.lastModified();
        if (age >= 0L && age < MISS_TTL_MS) return true;
        try { miss.delete(); } catch (Exception ignored) { }
        return false;
    }

    private static void markMiss(Context context, String trackKey) {
        try {
            File folder = dir(context);
            if (!folder.isDirectory() && !folder.mkdirs()) return;
            File miss = missFile(context, trackKey);
            try (FileOutputStream out = new FileOutputStream(miss)) {
                out.write('0');
            }
            pruneMissFiles(folder, miss);
        } catch (Exception ignored) { }
    }

    static boolean hasCover(Context context, String trackKey) {
        if (context == null || trackKey == null || trackKey.isEmpty()) return false;
        File img = imageFile(context, trackKey);
        return img.isFile() && img.length() > 128;
    }

    static CachedArt loadCached(Context context, String trackKey) {
        if (context == null || trackKey == null || trackKey.isEmpty()) return null;
        File img = imageFile(context, trackKey);
        File meta = metaFile(context, trackKey);
        Bitmap bmp = null;
        if (img.isFile() && img.length() > 128 && img.length() <= MAX_BYTES) {
            try {
                String path = img.getAbsolutePath();
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(path, bounds);
                if (bounds.outWidth > 0 && bounds.outHeight > 0
                        && bounds.outWidth <= 4096 && bounds.outHeight <= 4096) {
                    int sample = 1;
                    while (Math.max(bounds.outWidth / sample, bounds.outHeight / sample) > MAX_CACHE_DECODE_DIM) {
                        sample *= 2;
                    }
                    BitmapFactory.Options opts = new BitmapFactory.Options();
                    opts.inSampleSize = sample;
                    opts.inPreferredConfig = Bitmap.Config.RGB_565;
                    bmp = BitmapFactory.decodeFile(path, opts);
                }
            } catch (Exception | OutOfMemoryError ignored) {
                bmp = null;
            }
        }
        String artist = null, album = null;
        if (meta.isFile() && meta.length() > 0 && meta.length() <= 64 * 1024) {
            try (FileInputStream in = new FileInputStream(meta)) {
                byte[] bytes = readAll(in, 64 * 1024);
                JSONObject json = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                artist = cleanText(json.optString("artist", ""));
                album = cleanText(json.optString("album", ""));
            } catch (Exception ignored) { }
        }
        if (bmp == null && artist == null && album == null) return null;
        return new CachedArt(bmp, artist, album);
    }

    static String cleanSearchQuery(String rawTitle, String knownArtist) {
        String s = rawTitle == null ? "" : rawTitle;
        s = s.replaceAll("\\.[a-zA-Z0-9]{2,5}$", "");
        s = s.replace('_', ' ').replace('-', ' ');
        s = s.replaceAll("^\\s*\\d{1,3}\\s+", "");
        s = s.replaceAll("\\((?i)official[^)]*\\)|\\[(?i)official[^\\]]*\\]", " ");
        s = s.replaceAll("\\((?i)slowed[^)]*\\)|\\((?i)reverb[^)]*\\)|(?i)\\bslowed\\s*(\\+|and)?\\s*reverb\\b", " ");
        s = s.replaceAll("\\((?i)audio[^)]*\\)|\\[(?i)\\d{2,3}kbps\\]|\\((?i)90s version\\)", " ");
        s = s.replaceAll("\\s+", " ").trim();
        if (knownArtist != null && !knownArtist.trim().isEmpty()
                && !s.toLowerCase(Locale.ROOT).contains(knownArtist.trim().toLowerCase(Locale.ROOT))) {
            s = s + " " + knownArtist.trim();
        }
        return s.trim();
    }

    static boolean fetchAndCache(Context context, String trackKey, String rawTitle, String knownArtist,
                                 CancellationSignal signal) {
        if (context == null || trackKey == null || rawTitle == null) return false;
        String query = cleanSearchQuery(rawTitle, knownArtist);
        if (query.isEmpty()) return false;
        try {
            int first = fetchQuery(context, trackKey, query, signal);
            if (first == FETCH_SAVED) return true;
            if (signal != null && signal.isCanceled()) return false;
            boolean sawNoMatch = first == FETCH_NO_MATCH;
            boolean sawError = first == FETCH_ERROR;
            // Retry with shorter 2-3 word query if remix/version tag prevented match.
            String[] words = query.split("\\s+");
            if (words.length > 3) {
                String fallback = words[0] + " " + words[1] + " " + words[2];
                int second = fetchQuery(context, trackKey, fallback, signal);
                if (second == FETCH_SAVED) return true;
                if (second == FETCH_NO_MATCH) sawNoMatch = true;
                if (second == FETCH_ERROR) sawError = true;
            }
            if (sawNoMatch && !sawError && (signal == null || !signal.isCanceled())) {
                markMiss(context, trackKey);
            }
        } catch (Exception ignored) { }
        return false;
    }

    private static int fetchQuery(Context context, String trackKey, String query,
                                  CancellationSignal signal) throws Exception {
        if (signal != null && signal.isCanceled()) return FETCH_ERROR;
        String urlStr = "https://itunes.apple.com/search?term="
                + URLEncoder.encode(query, "UTF-8")
                + "&media=music&entity=song&limit=3";
        byte[] jsonBytes = httpGet(urlStr, 256 * 1024, signal);
        if (jsonBytes == null) return FETCH_ERROR;
        JSONObject root = new JSONObject(new String(jsonBytes, StandardCharsets.UTF_8));
        JSONArray results = root.optJSONArray("results");
        if (results == null || results.length() == 0) return FETCH_NO_MATCH;

        String artUrl = null, artist = null, album = null;
        for (int i = 0; i < results.length(); i++) {
            JSONObject item = results.optJSONObject(i);
            if (item == null) continue;
            String candidate = item.optString("artworkUrl100", "");
            if (candidate.isEmpty()) candidate = item.optString("artworkUrl60", "");
            if (!candidate.isEmpty()) {
                artUrl = candidate.replace("100x100bb", "400x400bb").replace("60x60bb", "400x400bb");
                artist = cleanText(item.optString("artistName", ""));
                album = cleanText(item.optString("collectionName", ""));
                break;
            }
        }
        if (artUrl == null || !(artUrl.startsWith("https://") || artUrl.startsWith("http://"))) return FETCH_NO_MATCH;
        if (signal != null && signal.isCanceled()) return FETCH_ERROR;
        byte[] imgBytes = httpGet(artUrl, MAX_BYTES, signal);
        if (imgBytes == null || imgBytes.length < 128) return FETCH_ERROR;

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 2048 || bounds.outHeight > 2048) {
            return FETCH_NO_MATCH;
        }
        int sample = 1;
        while (Math.max(bounds.outWidth / sample, bounds.outHeight / sample) > MAX_CACHE_DECODE_DIM) sample *= 2;
        BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
        decodeOpts.inSampleSize = sample;
        decodeOpts.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap bmp = null;
        try {
            bmp = BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.length, decodeOpts);
        } catch (OutOfMemoryError ignored) {
            return FETCH_ERROR;
        }
        if (bmp == null) return FETCH_NO_MATCH;
        try {
            save(context, trackKey, bmp, artist, album);
            return FETCH_SAVED;
        } finally {
            bmp.recycle();
        }
    }

    private static void save(Context context, String trackKey, Bitmap bmp, String artist, String album) throws IOException {
        File folder = dir(context);
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Cover folder unavailable");
        File imgTarget = imageFile(context, trackKey);
        AtomicFile atomicImg = new AtomicFile(imgTarget);
        FileOutputStream imgOut = atomicImg.startWrite();
        try {
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, 90, imgOut)) {
                throw new IOException("Could not encode cover image");
            }
            atomicImg.finishWrite(imgOut);
        } catch (IOException | RuntimeException e) {
            atomicImg.failWrite(imgOut);
            throw e;
        }
        File staleMiss = missFile(context, trackKey);
        if (staleMiss.isFile()) staleMiss.delete();
        if (artist != null || album != null) {
            AtomicFile atomicMeta = new AtomicFile(metaFile(context, trackKey));
            FileOutputStream metaOut = atomicMeta.startWrite();
            try {
                JSONObject json = new JSONObject();
                if (artist != null) json.put("artist", artist);
                if (album != null) json.put("album", album);
                metaOut.write(json.toString().getBytes(StandardCharsets.UTF_8));
                atomicMeta.finishWrite(metaOut);
            } catch (Exception e) {
                atomicMeta.failWrite(metaOut);
            }
        }
        pruneCoverCache(folder, imgTarget);
    }

    private static void pruneCoverCache(File folder, File keepImg) {
        File[] files = folder.listFiles((d, name) -> name.endsWith(".jpg"));
        if (files == null || files.length <= MAX_CACHED_COVERS) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int toDelete = files.length - MAX_CACHED_COVERS;
        for (File f : files) {
            if (toDelete <= 0) break;
            if (f.equals(keepImg) || !f.isFile()) continue;
            String name = f.getName();
            if (f.delete()) {
                toDelete--;
                String stem = name.substring(0, name.length() - 4);
                File meta = new File(folder, stem + ".json");
                if (meta.isFile()) meta.delete();
                File miss = new File(folder, stem + ".miss");
                if (miss.isFile()) miss.delete();
            }
        }
    }

    private static void pruneMissFiles(File folder, File keepMiss) {
        File[] files = folder.listFiles((d, name) -> name.endsWith(".miss"));
        if (files == null) return;
        long now = System.currentTimeMillis();
        int remaining = files.length;
        for (File f : files) {
            if (f.equals(keepMiss) || !f.isFile()) continue;
            long age = now - f.lastModified();
            if (age >= MISS_TTL_MS || age < 0L) {
                if (f.delete()) remaining--;
            }
        }
        if (remaining <= MAX_MISS_FILES) return;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int toDelete = remaining - MAX_MISS_FILES;
        for (File f : files) {
            if (toDelete <= 0) break;
            if (f.equals(keepMiss) || !f.isFile()) continue;
            if (f.delete()) toDelete--;
        }
    }

    static int fetchAllCovers(Context context, List<GamingMusicPlayer.TrackRef> tracks,
                              CancellationSignal signal, ProgressCallback progress) {
        if (context == null || tracks == null || tracks.isEmpty()) return 0;
        int total = tracks.size();
        int downloaded = 0;
        for (int i = 0; i < total; i++) {
            if (signal != null && signal.isCanceled()) break;
            GamingMusicPlayer.TrackRef ref = tracks.get(i);
            if (ref != null && !hasCover(context, ref.key) && !hasRecentMiss(context, ref.key)) {
                if (fetchAndCache(context, ref.key, ref.title, null, signal)) {
                    downloaded++;
                }
            }
            if (progress != null) progress.onProgress(i + 1, total, downloaded, ref == null ? "" : ref.title);
        }
        return downloaded;
    }

    private static byte[] httpGet(String urlStr, int maxBytes, CancellationSignal signal) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(READ_TIMEOUT_MS);
        conn.setRequestProperty("User-Agent", "DetoxTVLauncher/1.0");
        if (signal != null) {
            signal.setOnCancelListener(() -> CANCEL_EXECUTOR.execute(() -> {
                try {
                    conn.disconnect();
                } catch (Exception ignored) { }
            }));
        }
        try {
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) return null;
            try (InputStream in = conn.getInputStream()) {
                return readAll(in, maxBytes);
            }
        } finally {
            if (signal != null) signal.setOnCancelListener(null);
            conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0, n;
        while ((n = in.read(buf)) >= 0) {
            total += n;
            if (total > maxBytes) throw new IOException("Response too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String cleanText(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }
}
