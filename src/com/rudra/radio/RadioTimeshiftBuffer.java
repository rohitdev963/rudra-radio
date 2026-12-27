package com.rudra.radio;

import android.content.Context;
import android.os.CancellationSignal;
import android.os.Looper;
import android.os.SystemClock;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Offline loopback DVR ring-buffer for direct live radio streams (MP3/AAC/OGG/OPUS).
 * Stores a capped 12 MB rolling window in cacheDir so TV users can pause and rewind live radio
 * without any external server. Strictly bound to 127.0.0.1 with a per-session secret token.
 */
final class RadioTimeshiftBuffer {
    private static final int MAX_BYTES = DetoxAudioSmartPolicy.TIMESHIFT_MAX_BYTES;
    private static final int PREBUFFER_BYTES = 16_384;
    private static final long LIVE_EDGE_BACKOFF_BYTES = 2048L;
    private static final int MAX_SERVE_THREADS = 4;
    private static final int MAX_HTTP_HEADER_LINES = 32;
    private static final String USER_AGENT = "DetoxTVLauncher/1.0";
    private static final SecureRandom RNG = new SecureRandom();
    private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();
    private static final ExecutorService TEARDOWN_EXECUTOR = createTeardownExecutor();

    private static ExecutorService createTeardownExecutor() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                0, 2, 15L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(16), r -> {
            Thread t = new Thread(r, "DetoxRadioTsClose");
            t.setDaemon(true);
            return t;
        }, new ThreadPoolExecutor.DiscardOldestPolicy());
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private final File bufferFile;
    private final int hintBitrateKbps;
    private final String token;
    private final Object lock = new Object();

    private volatile boolean stopped;
    private volatile boolean ready;
    private volatile boolean failed;
    private volatile boolean upstreamEnded;
    private volatile String contentType = "audio/mpeg";
    private volatile long startedAtMs;
    private volatile long totalWritten;
    private volatile long activeReaderId;
    private volatile long lastServedOffset;
    private volatile HttpURLConnection activeUpstream;
    private volatile Socket activeClientSocket;
    private volatile ServerSocket serverSocket;
    private volatile int port;
    private int activeServeThreads;
    private RandomAccessFile raf;

    RadioTimeshiftBuffer(Context context, int hintBitrateKbps) {
        this.hintBitrateKbps = Math.max(0, hintBitrateKbps);
        byte[] raw = new byte[12];
        RNG.nextBytes(raw);
        char[] hex = new char[raw.length * 2];
        for (int i = 0; i < raw.length; i++) {
            int v = raw[i] & 0xFF;
            hex[i * 2] = HEX_CHARS[v >>> 4];
            hex[i * 2 + 1] = HEX_CHARS[v & 0x0F];
        }
        this.token = new String(hex);
        File dir = new File(context.getCacheDir(), "radio-timeshift");
        if (!dir.exists()) dir.mkdirs();
        // Best-effort cleanup of stale buffers from killed processes.
        File[] oldFiles = dir.listFiles();
        if (oldFiles != null) {
            long cutoff = System.currentTimeMillis() - 60 * 60_000L;
            for (File f : oldFiles) {
                if (f.lastModified() < cutoff) f.delete();
            }
        }
        this.bufferFile = new File(dir, "live-" + token.substring(0, 8) + ".buf");
    }

    /**
     * Starts upstream buffering and the loopback HTTP proxy on background daemon threads.
     * Returns the initial loopback URL once enough initial bytes are buffered, or null on failure.
     */
    String startBlocking(String streamUrl, CancellationSignal signal) {
        if (stopped || streamUrl == null || streamUrl.isEmpty() || (signal != null && signal.isCanceled())) return null;
        try {
            raf = new RandomAccessFile(bufferFile, "rw");
            ServerSocket ss = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
            ss.setReuseAddress(true);
            serverSocket = ss;
            port = ss.getLocalPort();
        } catch (IOException err) {
            stop();
            return null;
        }

        Thread acceptThread = new Thread(this::acceptLoop, "DetoxRadioTsHttp");
        acceptThread.setDaemon(true);
        acceptThread.start();

        Thread writerThread = new Thread(() -> writerLoop(streamUrl), "DetoxRadioTsWrite");
        writerThread.setDaemon(true);
        writerThread.start();

        // Wait up to 4.5s for initial prebuffer so MediaPlayer starts immediately (else fallback).
        long deadline = SystemClock.elapsedRealtime() + 4_500L;
        synchronized (lock) {
            while (!stopped && !failed && !upstreamEnded && totalWritten < PREBUFFER_BYTES
                    && (signal == null || !signal.isCanceled())
                    && SystemClock.elapsedRealtime() < deadline) {
                try {
                    lock.wait(100L);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
            if (stopped || failed || (signal != null && signal.isCanceled()) || totalWritten < 2048L) {
                ready = false;
            } else {
                ready = true;
                lastServedOffset = 0L;
            }
        }
        if (!ready) {
            stop();
            return null;
        }
        return urlForOffset(0L);
    }

    boolean isActive() {
        return !stopped && ready && !failed && port > 0;
    }

    long bytesPerSecond() {
        long written;
        long elapsed = startedAtMs > 0L ? Math.max(0L, SystemClock.elapsedRealtime() - startedAtMs) : 0L;
        synchronized (lock) {
            written = totalWritten;
        }
        return DetoxAudioSmartPolicy.estimateBytesPerSecond(written, elapsed, hintBitrateKbps);
    }

    int bufferedSeconds() {
        long written;
        synchronized (lock) {
            written = Math.min(totalWritten, MAX_BYTES);
        }
        return DetoxAudioSmartPolicy.timeshiftBufferSeconds(written, bytesPerSecond());
    }

    int lagSeconds() {
        long written;
        long offset;
        synchronized (lock) {
            written = totalWritten;
            offset = lastServedOffset;
        }
        return DetoxAudioSmartPolicy.timeshiftLagSeconds(written, offset, bytesPerSecond());
    }

    float bufferFillFraction() {
        long written;
        synchronized (lock) {
            written = Math.min(totalWritten, MAX_BYTES);
        }
        return Math.max(0f, Math.min(1f, written / (float) MAX_BYTES));
    }

    float playbackPositionFraction() {
        long written;
        long offset;
        synchronized (lock) {
            written = totalWritten;
            offset = lastServedOffset;
        }
        if (written <= 0L) return 1f;
        long window = Math.min(written, MAX_BYTES);
        long minOff = Math.max(0L, written - window);
        if (window <= 0L) return 1f;
        return Math.max(0f, Math.min(1f, (offset - minOff) / (float) window));
    }

    String seekBySeconds(int deltaSec) {
        if (!isActive()) return null;
        long bps = bytesPerSecond();
        long target;
        Socket staleClient;
        synchronized (lock) {
            long window = Math.min(totalWritten, MAX_BYTES);
            target = DetoxAudioSmartPolicy.timeshiftSeekByteOffset(
                    totalWritten, window, lastServedOffset, deltaSec, bps);
            // When snapping to live edge, keep ~2 KB behind so MediaPlayer starts instantaneously.
            if (target >= totalWritten && totalWritten > LIVE_EDGE_BACKOFF_BYTES * 2L) {
                target = totalWritten - LIVE_EDGE_BACKOFF_BYTES;
            }
            lastServedOffset = target;
            activeReaderId++;
            staleClient = activeClientSocket;
            activeClientSocket = null;
            lock.notifyAll();
        }
        if (staleClient != null) {
            try { staleClient.close(); } catch (IOException ignored) { }
        }
        return urlForOffset(target);
    }

    String jumpToLive() {
        if (!isActive()) return null;
        long target;
        Socket staleClient;
        synchronized (lock) {
            target = Math.max(0L, totalWritten - Math.min(totalWritten, LIVE_EDGE_BACKOFF_BYTES));
            lastServedOffset = target;
            activeReaderId++;
            staleClient = activeClientSocket;
            activeClientSocket = null;
            lock.notifyAll();
        }
        if (staleClient != null) {
            try { staleClient.close(); } catch (IOException ignored) { }
        }
        return urlForOffset(target);
    }

    private String urlForOffset(long offset) {
        return "http://127.0.0.1:" + port + "/stream?token=" + token + "&from=" + Math.max(0L, offset);
    }

    void stop() {
        final HttpURLConnection conn;
        final Socket client;
        final ServerSocket ss;
        final RandomAccessFile r;
        synchronized (lock) {
            stopped = true;
            ready = false;
            activeReaderId++;
            conn = activeUpstream;
            activeUpstream = null;
            client = activeClientSocket;
            activeClientSocket = null;
            ss = serverSocket;
            serverSocket = null;
            r = raf;
            raf = null;
            lock.notifyAll();
        }
        Runnable teardown = () -> {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) { }
            }
            if (client != null) {
                try { client.close(); } catch (IOException ignored) { }
            }
            if (ss != null) {
                try { ss.close(); } catch (IOException ignored) { }
            }
            if (r != null) {
                try { r.close(); } catch (IOException ignored) { }
            }
            try {
                if (bufferFile.exists()) bufferFile.delete();
            } catch (Exception ignored) { }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            TEARDOWN_EXECUTOR.execute(teardown);
        } else {
            teardown.run();
        }
    }

    private boolean setActiveUpstreamIfRunning(HttpURLConnection conn) {
        synchronized (lock) {
            if (stopped) return false;
            activeUpstream = conn;
            return true;
        }
    }

    private void clearActiveUpstream(HttpURLConnection conn) {
        synchronized (lock) {
            if (activeUpstream == conn) activeUpstream = null;
        }
    }

    private void writerLoop(String startUrl) {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = openFollowingRedirects(startUrl, 5);
            if (conn == null || !setActiveUpstreamIfRunning(conn)) {
                if (conn != null) try { conn.disconnect(); } catch (Exception ignored) { }
                conn = null;
                if (!stopped) fail();
                return;
            }
            String ct = conn.getContentType();
            if (ct != null && !ct.trim().isEmpty()) {
                String lower = ct.toLowerCase(Locale.ROOT);
                // Reject HTML/playlist responses so direct fallback handles them properly.
                if (lower.contains("text/html") || lower.contains("mpegurl") || lower.contains("pls")) {
                    fail();
                    return;
                }
                int semi = ct.indexOf(';');
                String cleanCt = (semi > 0 ? ct.substring(0, semi) : ct).trim();
                contentType = isSafeMimeType(cleanCt) ? cleanCt : "audio/mpeg";
            }
            in = conn.getInputStream();
            startedAtMs = SystemClock.elapsedRealtime();
            byte[] chunk = new byte[8192];
            while (!stopped) {
                int n = in.read(chunk);
                if (n < 0) break;
                if (n == 0) continue;
                synchronized (lock) {
                    if (stopped || raf == null) break;
                    writeRingLocked(chunk, n);
                    totalWritten += n;
                    lock.notifyAll();
                }
            }
        } catch (Exception err) {
            if (!stopped) fail();
        } finally {
            upstreamEnded = true;
            if (in != null) try { in.close(); } catch (IOException ignored) { }
            if (conn != null) try { conn.disconnect(); } catch (Exception ignored) { }
            synchronized (lock) {
                if (activeUpstream == conn) activeUpstream = null;
                lock.notifyAll();
            }
        }
    }

    private static boolean isSafeMimeType(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 80) return false;
        int slash = raw.indexOf('/');
        if (slash <= 0 || slash >= raw.length() - 1) return false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '/' || c == '-' || c == '+' || c == '.';
            if (!ok) return false;
        }
        return true;
    }

    private void fail() {
        failed = true;
        synchronized (lock) {
            lock.notifyAll();
        }
    }

    private void writeRingLocked(byte[] data, int len) throws IOException {
        int remaining = len;
        int srcPos = 0;
        long cursor = totalWritten;
        while (remaining > 0) {
            long filePos = cursor % MAX_BYTES;
            int space = (int) Math.min(remaining, MAX_BYTES - filePos);
            raf.seek(filePos);
            raf.write(data, srcPos, space);
            srcPos += space;
            cursor += space;
            remaining -= space;
        }
    }

    private int readRingLocked(long absOffset, byte[] out, int maxLen) throws IOException {
        if (raf == null || maxLen <= 0) return 0;
        long minOff = Math.max(0L, totalWritten - MAX_BYTES);
        if (absOffset < minOff) return -1;
        long avail = totalWritten - absOffset;
        if (avail <= 0L) return 0;
        int toRead = (int) Math.min(avail, maxLen);
        long filePos = absOffset % MAX_BYTES;
        int first = (int) Math.min(toRead, MAX_BYTES - filePos);
        raf.seek(filePos);
        raf.readFully(out, 0, first);
        if (first < toRead) {
            raf.seek(0L);
            raf.readFully(out, first, toRead - first);
        }
        return toRead;
    }

    private HttpURLConnection openFollowingRedirects(String urlStr, int maxHops) throws IOException {
        String current = urlStr;
        for (int hop = 0; hop <= maxHops && !stopped; hop++) {
            URL url = new URL(current);
            String proto = url.getProtocol().toLowerCase(Locale.ROOT);
            if (!"http".equals(proto) && !"https".equals(proto)) return null;
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(3_000);
            conn.setReadTimeout(12_000);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Icy-MetaData", "0");
            if (!setActiveUpstreamIfRunning(conn)) {
                conn.disconnect();
                return null;
            }
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                clearActiveUpstream(conn);
                conn.disconnect();
                if (loc == null || loc.trim().isEmpty()) return null;
                current = new URL(url, loc.trim()).toString();
                continue;
            }
            if (code < 200 || code >= 300) {
                clearActiveUpstream(conn);
                conn.disconnect();
                return null;
            }
            return conn;
        }
        return null;
    }

    private void acceptLoop() {
        while (!stopped) {
            ServerSocket ss = serverSocket;
            if (ss == null || ss.isClosed()) break;
            try {
                Socket client = ss.accept();
                if (stopped) {
                    try { client.close(); } catch (IOException ignored) { }
                    break;
                }
                boolean accepted;
                synchronized (lock) {
                    if (activeServeThreads >= MAX_SERVE_THREADS) {
                        accepted = false;
                    } else {
                        activeServeThreads++;
                        accepted = true;
                    }
                }
                if (!accepted) {
                    try { client.close(); } catch (IOException ignored) { }
                    continue;
                }
                Thread reader = new Thread(() -> {
                    try {
                        serveClient(client);
                    } finally {
                        synchronized (lock) {
                            if (activeServeThreads > 0) activeServeThreads--;
                        }
                    }
                }, "DetoxRadioTsServe");
                reader.setDaemon(true);
                reader.start();
            } catch (IOException ignored) {
                if (stopped) break;
            }
        }
    }

    private void serveClient(Socket client) {
        long myId = -1L;
        try {
            client.setSoTimeout(8_000);
            BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
            String reqLine = in.readLine();
            if (reqLine == null || !reqLine.startsWith("GET ")) return;
            String line;
            int headerLines = 0;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                if (++headerLines > MAX_HTTP_HEADER_LINES) return;
            }
            int sp = reqLine.indexOf(' ', 4);
            String path = sp > 4 ? reqLine.substring(4, sp) : "";
            String reqToken = queryParam(path, "token");
            boolean tokenOk = reqToken != null && MessageDigest.isEqual(
                    token.getBytes(StandardCharsets.US_ASCII),
                    reqToken.getBytes(StandardCharsets.US_ASCII));
            if (!tokenOk) {
                OutputStream out = client.getOutputStream();
                out.write("HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }
            if (stopped || failed) return;

            Socket superseded;
            synchronized (lock) {
                if (stopped || failed) return;
                myId = ++activeReaderId;
                superseded = activeClientSocket;
                activeClientSocket = client;
                lock.notifyAll();
            }
            if (superseded != null && superseded != client) {
                try { superseded.close(); } catch (IOException ignored) { }
            }

            long requestedFrom = 0L;
            String fromRaw = queryParam(path, "from");
            if (fromRaw != null) {
                try { requestedFrom = Math.max(0L, Long.parseLong(fromRaw)); } catch (NumberFormatException ignored) { }
            }

            OutputStream out = client.getOutputStream();
            String safeCt = isSafeMimeType(contentType) ? contentType : "audio/mpeg";
            String header = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: " + safeCt + "\r\n"
                    + "Accept-Ranges: none\r\n"
                    + "Cache-Control: no-store\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(header.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            long cursor;
            byte[] buf = new byte[8192];
            synchronized (lock) {
                if (stopped || failed || activeReaderId != myId) return;
                long minOff = Math.max(0L, totalWritten - MAX_BYTES);
                cursor = Math.max(minOff, Math.min(totalWritten, requestedFrom));
                // Align to MPEG/ADTS sync when seeking mid-stream for glitch-free audio.
                if (cursor > 0L && (safeCt.contains("mpeg") || safeCt.contains("aac"))) {
                    int peekLen = readRingLocked(cursor, buf, 4096);
                    if (peekLen > 2) {
                        int syncOff = DetoxAudioSmartPolicy.findMpegSyncOffset(buf, 0, peekLen);
                        cursor += syncOff;
                    }
                }
                lastServedOffset = cursor;
            }

            while (!stopped && !failed && activeReaderId == myId) {
                int read;
                synchronized (lock) {
                    if (stopped || failed || activeReaderId != myId) break;
                    long minOff = Math.max(0L, totalWritten - MAX_BYTES);
                    if (cursor < minOff) {
                        cursor = minOff + Math.min(16_384L, (totalWritten - minOff) / 4L);
                        if (safeCt.contains("mpeg") || safeCt.contains("aac")) {
                            int peekLen = readRingLocked(cursor, buf, 4096);
                            if (peekLen > 2) {
                                cursor += DetoxAudioSmartPolicy.findMpegSyncOffset(buf, 0, peekLen);
                            }
                        }
                    }
                    read = readRingLocked(cursor, buf, buf.length);
                    if (read == 0) {
                        if (upstreamEnded) break;
                        try { lock.wait(250L); } catch (InterruptedException ignored) { break; }
                        continue;
                    }
                    if (read > 0) {
                        cursor += read;
                        lastServedOffset = cursor;
                    }
                }
                if (read > 0) {
                    out.write(buf, 0, read);
                }
            }
            out.flush();
        } catch (IOException ignored) {
            // Client closed or seek superseded this stream.
        } finally {
            if (myId >= 0L) {
                synchronized (lock) {
                    if (activeClientSocket == client) activeClientSocket = null;
                }
            }
            try { client.close(); } catch (IOException ignored) { }
        }
    }

    private static String queryParam(String path, String key) {
        int q = path.indexOf('?');
        if (q < 0) return null;
        String query = path.substring(q + 1);
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            if (key.equals(pair.substring(0, eq))) return pair.substring(eq + 1);
        }
        return null;
    }
}
