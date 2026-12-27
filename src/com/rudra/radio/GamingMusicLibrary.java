package com.rudra.radio;

import android.Manifest;
import android.app.Activity;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Local music library combining automatic MediaStore.Audio scanning (internal/external storage)
 * with an optional user-selected SAF folder tree for custom/USB directories.
 */
final class GamingMusicLibrary {
    static final int PICK_FOLDER = 7310;
    static final int REQUEST_AUDIO_PERMISSION = 7311;
    private static final String FOLDER_KEY = "gamingMusicFolderUri";
    private static final String PENDING_RELEASE_KEY = "gamingMusicPendingFolderGrants";
    private static final String CACHE_FILE = "gaming_music_library.json";
    private static final int MAX_TRACKS = 5000;
    private static final int MAX_DOCUMENTS = 60000;
    private static final int MAX_DEPTH = 32;
    private static final long MIN_NON_MUSIC_DURATION_MS = 10_000L;
    private static final String[] AUDIO_EXTENSIONS = {
            ".mp3", ".m4a", ".aac", ".flac", ".ogg", ".oga", ".opus", ".wav",
            ".3gp", ".amr", ".mid", ".midi", ".aif", ".aiff"
    };
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "DetoxMusicLibrary");
        thread.setDaemon(true);
        return thread;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicInteger SCAN_GENERATION = new AtomicInteger();
    private static final Object FOLDER_LOCK = new Object();
    private static final Object CACHE_FILE_LOCK = new Object();
    private static volatile List<Track> memoryCache;
    private static volatile String memoryCachePath;

    static final class Track {
        final String title;
        final String uri;
        Track(String title, String uri) { this.title = title; this.uri = uri; }
    }

    private static final class SafCandidate {
        final Track track;
        final String normalizedName;
        final long sizeBytes;
        SafCandidate(Track track, String normalizedName, long sizeBytes) {
            this.track = track;
            this.normalizedName = normalizedName;
            this.sizeBytes = sizeBytes;
        }
    }

    interface Callback { void complete(int count, Exception error); }

    static String audioPermission() {
        if (Build.VERSION.SDK_INT >= 33) return Manifest.permission.READ_MEDIA_AUDIO;
        if (Build.VERSION.SDK_INT >= 23) return Manifest.permission.READ_EXTERNAL_STORAGE;
        return null;
    }

    static boolean hasAudioPermission(Context context) {
        String permission = audioPermission();
        if (permission == null) return true;
        return Build.VERSION.SDK_INT < 23
                || context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    static void requestAudioPermission(Activity activity) {
        String permission = audioPermission();
        if (permission == null || Build.VERSION.SDK_INT < 23) {
            scan(activity.getApplicationContext(), null);
            return;
        }
        try {
            activity.requestPermissions(new String[]{permission}, REQUEST_AUDIO_PERMISSION);
        } catch (Exception error) {
            Toast.makeText(activity, "Allow audio access in TV Settings or pick a music folder", Toast.LENGTH_LONG).show();
        }
    }

    static boolean handlePermissionResult(Activity activity, int requestCode, String[] permissions,
                                          int[] grantResults, Callback callback) {
        if (requestCode != REQUEST_AUDIO_PERMISSION) return false;
        boolean granted = grantResults != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            Toast.makeText(activity, "Scanning device music…", Toast.LENGTH_SHORT).show();
            scan(activity.getApplicationContext(), callback);
        } else if (!hasFolder(activity)) {
            String perm = audioPermission();
            boolean showRationale = perm != null && Build.VERSION.SDK_INT >= 23
                    && activity.shouldShowRequestPermissionRationale(perm);
            Toast.makeText(activity,
                    showRationale
                            ? "Allow audio access to load internal music, or tap Folder"
                            : "Audio permission denied. Allow it in TV Settings or tap Folder",
                    Toast.LENGTH_LONG).show();
        }
        return true;
    }

    static boolean hasFolder(Context context) {
        return !TextUtils.isEmpty(context.getSharedPreferences("config", 0).getString(FOLDER_KEY, ""));
    }

    static boolean canRefresh(Context context) {
        return hasAudioPermission(context) || hasFolder(context);
    }

    static void chooseFolder(Activity activity) {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { activity.startActivityForResult(picker, PICK_FOLDER); }
        catch (Exception error) {
            Toast.makeText(activity, "Folder picker is not available on this TV", Toast.LENGTH_LONG).show();
        }
    }

    static boolean handleFolderResult(Activity activity, int requestCode, int resultCode, Intent data, Callback callback) {
        if (requestCode != PICK_FOLDER) return false;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            Toast.makeText(activity, "Music folder selection cancelled", Toast.LENGTH_SHORT).show();
            return true;
        }
        Uri tree = data.getData();
        int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            if ((flags & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0)
                throw new SecurityException("Folder picker did not grant read access");
            SharedPreferences prefs = activity.getSharedPreferences("config", 0);
            activity.getContentResolver().takePersistableUriPermission(tree,
                    flags & Intent.FLAG_GRANT_READ_URI_PERMISSION);
            synchronized (FOLDER_LOCK) {
                String previous = prefs.getString(FOLDER_KEY, "");
                Set<String> pendingRelease = new HashSet<>(prefs.getStringSet(PENDING_RELEASE_KEY, Collections.emptySet()));
                if (!previous.isEmpty() && !previous.equals(tree.toString())) pendingRelease.add(previous);
                prefs.edit().putString(FOLDER_KEY, tree.toString()).putStringSet(PENDING_RELEASE_KEY, pendingRelease).apply();
                SCAN_GENERATION.incrementAndGet();
            }
            Toast.makeText(activity, "Scanning music library…", Toast.LENGTH_SHORT).show();
            scan(activity.getApplicationContext(), callback);
        } catch (Exception error) {
            if (callback != null) MAIN.post(() -> callback.complete(-1, error));
            else Toast.makeText(activity, "Could not save access to that folder", Toast.LENGTH_LONG).show();
        }
        return true;
    }

    static void refresh(Context context, Callback callback) {
        if (!canRefresh(context)) {
            if (callback != null) MAIN.post(() -> callback.complete(-1, null));
            return;
        }
        scan(context.getApplicationContext(), callback);
    }

    static List<Track> load(Context context) {
        File file = new File(context.getFilesDir(), CACHE_FILE);
        String path = file.getAbsolutePath();
        synchronized (FOLDER_LOCK) {
            if (memoryCache != null && path.equals(memoryCachePath)) {
                return new ArrayList<>(memoryCache);
            }
        }
        int generation = SCAN_GENERATION.get();
        ArrayList<Track> result = new ArrayList<>();
        if (file.isFile() && file.length() <= 8L * 1024L * 1024L) {
            int initialCap = (int) Math.max(256L, Math.min(file.length(), 1024L * 1024L));
            try (FileInputStream input = new FileInputStream(file); ByteArrayOutputStream bytes = new ByteArrayOutputStream(initialCap)) {
                byte[] buffer = new byte[8192];
                for (int read; (read = input.read(buffer)) != -1;) bytes.write(buffer, 0, read);
                JSONArray tracks = new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8)).optJSONArray("tracks");
                if (tracks != null) {
                    for (int i = 0; i < tracks.length() && result.size() < MAX_TRACKS; i++) {
                        JSONObject item = tracks.optJSONObject(i);
                        if (item == null) continue;
                        String title = item.optString("title", "").trim();
                        String uri = item.optString("uri", "").trim();
                        if (!title.isEmpty() && uri.startsWith("content://")) result.add(new Track(title, uri));
                    }
                }
            } catch (Exception ignored) { }
        }
        synchronized (FOLDER_LOCK) {
            if (generation == SCAN_GENERATION.get() && (memoryCache == null || !path.equals(memoryCachePath))) {
                memoryCache = Collections.unmodifiableList(new ArrayList<>(result));
                memoryCachePath = path;
            }
        }
        return result;
    }

    private static void scan(Context context, Callback callback) {
        SharedPreferences prefs = context.getSharedPreferences("config", 0);
        String folder;
        int generation;
        synchronized (FOLDER_LOCK) {
            folder = prefs.getString(FOLDER_KEY, "");
            generation = SCAN_GENERATION.incrementAndGet();
        }
        boolean scanDevice = hasAudioPermission(context);
        boolean scanSaf = !TextUtils.isEmpty(folder);
        WORKER.execute(() -> {
            Exception firstError = null;
            boolean anySucceeded = false;
            ArrayList<Track> combined = new ArrayList<>();
            Set<String> seenUris = new HashSet<>();
            Set<String> mediaStoreKeys = new HashSet<>();
            try {
                if (scanDevice) {
                    try {
                        List<Track> deviceTracks = scanMediaStore(context, mediaStoreKeys);
                        anySucceeded = true;
                        for (Track track : deviceTracks) {
                            if (combined.size() >= MAX_TRACKS) break;
                            if (seenUris.add(track.uri)) combined.add(track);
                        }
                    } catch (Exception error) {
                        firstError = error;
                    }
                }
                if (scanSaf && combined.size() < MAX_TRACKS) {
                    try {
                        List<SafCandidate> safTracks = scanTree(context, Uri.parse(folder), generation);
                        if (generation != SCAN_GENERATION.get()) return;
                        anySucceeded = true;
                        for (SafCandidate candidate : safTracks) {
                            if (combined.size() >= MAX_TRACKS) break;
                            if (!seenUris.add(candidate.track.uri)) continue;
                            // Dedupe SAF copies against MediaStore by normalized name + exact byte size
                            // so distinct songs sharing titles like "Intro" or "Track 1" are kept.
                            if (candidate.sizeBytes > 0L
                                    && mediaStoreKeys.contains(fingerprintKey(candidate.normalizedName, candidate.sizeBytes))) {
                                continue;
                            }
                            combined.add(candidate.track);
                        }
                    } catch (Exception error) {
                        if (firstError == null) firstError = error;
                    }
                }
                if (!anySucceeded && firstError != null) throw firstError;
                Collator collator = Collator.getInstance(Locale.getDefault());
                Collections.sort(combined, (left, right) -> collator.compare(left.title, right.title));
                synchronized (CACHE_FILE_LOCK) {
                    if (generation != SCAN_GENERATION.get() || !folder.equals(prefs.getString(FOLDER_KEY, ""))) return;
                    persist(context, combined);
                }
                boolean updatedCache = false;
                synchronized (FOLDER_LOCK) {
                    if (generation == SCAN_GENERATION.get() && folder.equals(prefs.getString(FOLDER_KEY, ""))) {
                        memoryCache = Collections.unmodifiableList(new ArrayList<>(combined));
                        memoryCachePath = new File(context.getFilesDir(), CACHE_FILE).getAbsolutePath();
                        updatedCache = true;
                    }
                }
                if (!updatedCache) return;
                // Release stale persistable grants outside FOLDER_LOCK so binder IPC cannot stall UI callers.
                releaseReplacedFolderGrants(context, folder);
                int count = combined.size();
                if (callback != null) MAIN.post(() -> { if (generation == SCAN_GENERATION.get()) callback.complete(count, null); });
            } catch (Exception error) {
                if (callback != null) MAIN.post(() -> { if (generation == SCAN_GENERATION.get()) callback.complete(-1, error); });
            }
        });
    }

    private static List<Track> scanMediaStore(Context context, Set<String> indexedKeys) {
        ArrayList<Track> tracks = new ArrayList<>();
        String[] columns = {
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.IS_MUSIC,
                MediaStore.Audio.Media.SIZE
        };
        String selection = MediaStore.Audio.Media.IS_RINGTONE + "=0 AND "
                + MediaStore.Audio.Media.IS_ALARM + "=0 AND "
                + MediaStore.Audio.Media.IS_NOTIFICATION + "=0 AND ("
                + MediaStore.Audio.Media.IS_MUSIC + "!=0 OR "
                + MediaStore.Audio.Media.DURATION + ">=" + MIN_NON_MUSIC_DURATION_MS + ")";
        if (Build.VERSION.SDK_INT >= 29) {
            selection = MediaStore.Audio.Media.IS_PENDING + "=0 AND " + selection;
        }
        try (Cursor cursor = context.getContentResolver().query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                columns,
                selection,
                null,
                MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC")) {
            if (cursor == null) return tracks;
            int idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID);
            int nameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME);
            int titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE);
            int sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE);
            if (idCol < 0) return tracks;
            while (cursor.moveToNext() && tracks.size() < MAX_TRACKS) {
                long id = cursor.getLong(idCol);
                String rawName = nameCol >= 0 ? cursor.getString(nameCol) : null;
                String rawTitle = titleCol >= 0 ? cursor.getString(titleCol) : null;
                long sizeBytes = sizeCol >= 0 ? cursor.getLong(sizeCol) : 0L;
                String cleanName = rawName == null ? "" : withoutExtension(rawName.trim());
                String cleanTitle = rawTitle == null ? "" : rawTitle.trim();
                String displayTitle = (!cleanTitle.isEmpty() && !"<unknown>".equalsIgnoreCase(cleanTitle))
                        ? cleanTitle : cleanName;
                if (displayTitle.isEmpty()) continue;
                Uri uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
                tracks.add(new Track(displayTitle, uri.toString()));
                if (sizeBytes > 0L) {
                    if (!cleanName.isEmpty()) indexedKeys.add(fingerprintKey(normalizeName(cleanName), sizeBytes));
                    indexedKeys.add(fingerprintKey(normalizeName(displayTitle), sizeBytes));
                }
            }
        }
        return tracks;
    }

    private static String fingerprintKey(String normalizedName, long sizeBytes) {
        return normalizedName + "|" + sizeBytes;
    }

    private static String normalizeName(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static void releaseReplacedFolderGrants(Context context, String activeFolder) {
        SharedPreferences prefs = context.getSharedPreferences("config", 0);
        Set<String> pending = new HashSet<>(prefs.getStringSet(PENDING_RELEASE_KEY, Collections.emptySet()));
        Set<String> remaining = new HashSet<>();
        for (String oldFolder : pending) {
            if (oldFolder == null || oldFolder.isEmpty() || oldFolder.equals(activeFolder)) continue;
            try { context.getContentResolver().releasePersistableUriPermission(
                    Uri.parse(oldFolder), Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (Exception ignored) { remaining.add(oldFolder); }
        }
        SharedPreferences.Editor edit = prefs.edit();
        if (remaining.isEmpty()) edit.remove(PENDING_RELEASE_KEY); else edit.putStringSet(PENDING_RELEASE_KEY, remaining);
        edit.apply();
    }

    private static List<SafCandidate> scanTree(Context context, Uri tree, int generation) throws Exception {
        ArrayList<SafCandidate> tracks = new ArrayList<>();
        ArrayDeque<Node> pending = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        String rootId = DocumentsContract.getTreeDocumentId(tree);
        pending.add(new Node(rootId, 0));
        int documents = 0;
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE};
        while (!pending.isEmpty() && documents < MAX_DOCUMENTS && tracks.size() < MAX_TRACKS) {
            if (generation != SCAN_GENERATION.get()) return tracks;
            Node parent = pending.removeFirst();
            if (parent.depth > MAX_DEPTH || !visited.add(parent.id)) continue;
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent.id);
            try (Cursor cursor = context.getContentResolver().query(children, columns, null, null, null)) {
                if (cursor == null) continue;
                int idColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                int nameColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                int mimeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                int sizeColumn = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
                if (idColumn < 0 || nameColumn < 0) continue;
                while (cursor.moveToNext() && documents++ < MAX_DOCUMENTS && tracks.size() < MAX_TRACKS) {
                    if ((documents & 63) == 0 && generation != SCAN_GENERATION.get()) return tracks;
                    String id = cursor.getString(idColumn);
                    String name = cursor.getString(nameColumn);
                    String mime = mimeColumn < 0 ? "" : cursor.getString(mimeColumn);
                    long sizeBytes = (sizeColumn < 0 || cursor.isNull(sizeColumn)) ? 0L : cursor.getLong(sizeColumn);
                    if (id == null || name == null || name.trim().isEmpty()) continue;
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        if (parent.depth < MAX_DEPTH) pending.addLast(new Node(id, parent.depth + 1));
                    } else if (isAudio(name, mime)) {
                        String cleanTitle = withoutExtension(name.trim());
                        tracks.add(new SafCandidate(
                                new Track(cleanTitle, DocumentsContract.buildDocumentUriUsingTree(tree, id).toString()),
                                normalizeName(cleanTitle),
                                sizeBytes));
                    }
                }
            } catch (Exception error) {
                if (parent.depth == 0) throw error;
            }
        }
        return tracks;
    }

    private static boolean isAudio(String name, String mime) {
        if (mime != null && mime.toLowerCase(Locale.ROOT).startsWith("audio/")) return true;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String extension : AUDIO_EXTENSIONS) if (lower.endsWith(extension)) return true;
        return false;
    }

    private static String withoutExtension(String value) {
        int dot = value.lastIndexOf('.');
        return dot > 0 ? value.substring(0, dot) : value;
    }

    private static void persist(Context context, List<Track> tracks) throws Exception {
        JSONArray array = new JSONArray();
        for (Track track : tracks) {
            JSONObject item = new JSONObject();
            item.put("title", track.title);
            item.put("uri", track.uri);
            array.put(item);
        }
        JSONObject root = new JSONObject();
        root.put("tracks", array);
        File file = new File(context.getFilesDir(), CACHE_FILE);
        File temp = new File(context.getFilesDir(), CACHE_FILE + ".tmp");
        try (FileOutputStream output = new FileOutputStream(temp)) {
            output.write(root.toString().getBytes(StandardCharsets.UTF_8));
            output.flush();
            output.getFD().sync();
        }
        if (!temp.renameTo(file)) {
            if (file.exists() && !file.delete()) throw new java.io.IOException("Could not replace music library cache");
            if (!temp.renameTo(file)) throw new java.io.IOException("Could not save music library cache");
        }
    }

    private static final class Node {
        final String id;
        final int depth;
        Node(String id, int depth) { this.id = id; this.depth = depth; }
    }

    private GamingMusicLibrary() { }
}
