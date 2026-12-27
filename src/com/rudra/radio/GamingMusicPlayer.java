package com.rudra.radio;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.media.*;
import android.net.Uri;
import android.os.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Shared local music session for Home and Gaming decoded to 16-bit PCM AudioTrack to avoid TV NuPlayer/ACodec static glitches. */
final class GamingMusicPlayer implements AudioManager.OnAudioFocusChangeListener {
    static final int REPEAT_ALL = 0, REPEAT_ONE = 1, REPEAT_OFF = 2;
    private static final int DEFAULT_ACCENT = 0xFF7BE4FF;
    private static GamingMusicPlayer shared;
    private final Context context;
    private final SharedPreferences prefs;
    private final AudioManager audio;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private GamingMusicQueue queue;
    private List<Track> tracks;
    private final ArrayDeque<Integer> history=new ArrayDeque<>();
    private final AudioAttributes attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    private final LinkedHashMap<String, TrackMeta> metaCache = new LinkedHashMap<String, TrackMeta>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, TrackMeta> entry) { return size() > 16; }
    };
    private final Set<String> metaPending = new HashSet<>();
    private final ExecutorService catalogLoadExecutor = createPool(1, "DetoxMusicCatalog");
    private final ExecutorService metaWorker = createPool(1, "DetoxMusicMeta");
    private final ExecutorService radioArtWorker = createPool(1, "DetoxRadioArt");
    private final ExecutorService radioDiskWorker = createPool(1, "DetoxRadioDisk");
    private final Object pcmDecoderLock = new Object();
    private volatile boolean catalogLoaded;
    private boolean pendingActivateAfterLoad, radioModeOverridden, radioStationsOverridden;
    private int tracksGeneration;
    private int metaGeneration;
    private static final long HANDOFF_TIMEOUT_MS=2500L;
    private static final long RADIO_RESOLVE_TIMEOUT_MS=15_000L;
    private AudioFocusRequest focusRequest;
    private PcmPlayer current;
    private int currentIndex,resumePosition,lastDurationMs,failures,shuffledRoundPlayed;
    private boolean foreground,focused,currentReady,handoffPending,sessionPlaybackAuthorized,pausedByTransientFocus,duckedByFocus;
    private float launchGain=1f;
    private Runnable launchFade;
    private Runnable bedtimeFadeTask;
    private Runnable focusRampTask;
    private Runnable radioDeadAirTask;
    private long radioConnectStartedMs;
    private volatile RadioTimeshiftBuffer radioTimeshift;
    private volatile String radioDirectUrl;
    private boolean radioMode;
    private final List<RadioDirectory.Station> radioStations=new ArrayList<>();
    private String radioStationsPreset;
    private RadioDirectory.Station activeStation;
    private int radioIndex=-1;
    private MediaPlayer radioPlayer;
    private boolean radioLoading,radioPrepared,radioBuffering;
    private String radioError;
    private int radioSessionToken;
    private Bitmap radioArtBitmap;
    private int radioArtAccent=DEFAULT_ACCENT;
    private String radioArtKey;
    private boolean radioArtLoading;
    private CancellationSignal radioArtCancel;
    private final List<Runnable> pendingRadioArtReady=new ArrayList<>();
    private Runnable stateListener;
    private final ExecutorService radioReleaseExecutor = createPool(2, "DetoxRadioRelease");
    private final ExecutorService radioTimeshiftReleaseExecutor = createPool(2, "DetoxRadioTsStop");
    private final ExecutorService radioResolveExecutor = createPool(3, "DetoxRadioResolve");
    private final ExecutorService radioIcyExecutor = createPool(1, "DetoxRadioIcy");
    private CancellationSignal radioResolveCancel;
    private Runnable radioResolveTimeout;
    private Runnable radioPrepareTimeout;
    private Runnable radioReconnectTask;
    private Runnable radioStableResetTask;
    private int radioReconnectAttempts;
    private int radioAutoFailoverHops;
    private volatile String radioNowPlaying;
    private CancellationSignal radioIcyCancel;
    private Runnable radioIcyPoller;
    private int radioIcyEmptyStreak;
    private long radioSleepDeadlineMs;
    private Runnable radioSleepTask;

    private static ExecutorService createPool(int maxThreads, String name) {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                0, maxThreads, 20L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            Thread thread = new Thread(r, name);
            thread.setDaemon(true);
            return thread;
        });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }
    private final Runnable retryFailedTrack=()->{if(playingAllowed()&&sessionPlaybackAuthorized&&current==null)openCurrent();};
    private final Runnable stopUnclaimedHandoff=()->{
        if(!handoffPending)return;
        handoffPending=false;
        foreground=false;
        sessionPlaybackAuthorized=false;
        stop(true);
    };

    static synchronized GamingMusicPlayer shared(Context context) {
        if (shared == null) shared = new GamingMusicPlayer(context.getApplicationContext());
        return shared;
    }
    static synchronized GamingMusicPlayer existing(){return shared;}

    void setStateListener(Runnable listener){this.stateListener=listener;}
    private void notifyStateChanged(){
        Runnable cb=stateListener;
        if(cb==null)return;
        if(Looper.myLooper()==handler.getLooper())cb.run();
        else handler.post(cb);
    }

    GamingMusicPlayer(Context context){
        this.context=context.getApplicationContext();prefs=context.getSharedPreferences("config",0);
        audio=(AudioManager)context.getSystemService(Context.AUDIO_SERVICE);
        tracks=new ArrayList<>();
        queue=new GamingMusicQueue(1,new Random());
        radioStationsPreset="saved";
        final boolean savedRadioMode=prefs.getBoolean("gamingMusicRadioMode",false);
        radioMode=savedRadioMode;
        final String savedKey=prefs.getString("gamingMusicAsset","");
        final int savedTrackIdx=prefs.getInt("gamingMusicTrack",0);
        final int savedPos=Math.max(0,prefs.getInt("gamingMusicPosition",0));
        final String savedStationJson=prefs.getString("gamingRadioStationJson","");
        final int initTracksGen=tracksGeneration;
        catalogLoadExecutor.execute(()->{
            final List<Track> loadedTracks=loadTracks();
            final List<RadioDirectory.Station> loadedFavs=RadioDirectory.loadFavorites(this.context);
            DetoxAudioSmartEngine.sortStationsByHealth(this.context,loadedFavs);
            RadioDirectory.Station parsedStation=null;
            if(!savedStationJson.isEmpty()){
                List<RadioDirectory.Station> parsed=RadioDirectory.parseFavoritesJson("["+savedStationJson+"]");
                if(!parsed.isEmpty())parsedStation=parsed.get(0);
            }
            final RadioDirectory.Station initialStation=parsedStation;
            handler.post(()->{
                if(tracksGeneration==initTracksGen){
                    tracks=loadedTracks;
                    queue=new GamingMusicQueue(Math.max(1,tracks.size()),new Random());
                    int idx=Math.max(0,Math.min(Math.max(0,tracks.size()-1),savedTrackIdx));
                    if(!savedKey.isEmpty()){
                        for(int i=0;i<tracks.size();i++){
                            if(tracks.get(i).matches(savedKey)){idx=i;break;}
                        }
                    }
                    currentIndex=idx;
                    if(!tracks.isEmpty()&&tracks.get(currentIndex).matches(savedKey))resumePosition=savedPos;
                }
                if(!radioStationsOverridden){
                    radioStations.clear();
                    radioStations.addAll(loadedFavs);
                    radioStationsPreset="saved";
                }
                if(activeStation==null){
                    if(initialStation!=null)activeStation=initialStation;
                    else if(!radioStations.isEmpty())activeStation=radioStations.get(0);
                }
                radioIndex=findRadioIndex(activeStation);
                if(!radioModeOverridden){
                    radioMode=tracks.isEmpty()||savedRadioMode;
                }
                catalogLoaded=true;
                boolean shouldActivate=pendingActivateAfterLoad;
                pendingActivateAfterLoad=false;
                if(shouldActivate&&foreground&&sessionPlaybackAuthorized&&available()){
                    active(true);
                }
                notifyStateChanged();
            });
        });
    }
    private List<Track> loadTracks(){
        ArrayList<Track> result=new ArrayList<>();
        java.util.HashSet<String> seenTitles=new java.util.HashSet<>();
        for(GamingMusicLibrary.Track local:GamingMusicLibrary.load(context)){
            result.add(new Track(local.title,local.uri));
            seenTitles.add(normalizeMusicTitle(local.title));
        }
        try{
            String[] assets=context.getAssets().list("gaming/music");
            if(assets!=null){
                java.util.Arrays.sort(assets,String.CASE_INSENSITIVE_ORDER);
                for(String name:assets){
                    if(name==null)continue;
                    String lower=name.toLowerCase(java.util.Locale.ROOT);
                    if(!(lower.endsWith(".m4a")||lower.endsWith(".mp3")||lower.endsWith(".aac")
                            ||lower.endsWith(".flac")||lower.endsWith(".ogg")||lower.endsWith(".opus")
                            ||lower.endsWith(".wav")))continue;
                    String title=formatBundledMusicTitle(name);
                    if(title.isEmpty()||!seenTitles.add(normalizeMusicTitle(title)))continue;
                    result.add(new Track(title,"asset:gaming/music/"+name));
                }
            }
        }catch(Exception ignored){}
        return result;
    }
    private static String formatBundledMusicTitle(String fileName){
        int dot=fileName.lastIndexOf('.');
        String base=dot>0?fileName.substring(0,dot):fileName;
        base=base.replaceFirst("^\\d+[-_\\s]+","");
        base=base.replace('-',' ').replace('_',' ').trim().replaceAll("\\s+"," ");
        if(base.isEmpty())return "";
        StringBuilder out=new StringBuilder(base.length());
        for(String word:base.split(" ")){
            if(word.isEmpty())continue;
            if(out.length()>0)out.append(' ');
            if(word.equalsIgnoreCase("gta")||word.equalsIgnoreCase("iv")||word.equalsIgnoreCase("iii")
                    ||word.equalsIgnoreCase("ii")||word.equalsIgnoreCase("dj")||word.equalsIgnoreCase("fm")){
                out.append(word.toUpperCase(java.util.Locale.ROOT));
            }else if(word.length()>=2&&Character.isDigit(word.charAt(0))){
                out.append(word);
            }else{
                out.append(Character.toUpperCase(word.charAt(0)));
                if(word.length()>1)out.append(word.substring(1).toLowerCase(java.util.Locale.ROOT));
            }
        }
        return out.toString();
    }
    private static String normalizeMusicTitle(String title){
        if(title==null)return "";
        return title.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+"," ").trim();
    }
    static final class TrackRef {
        final String key;
        final String title;
        TrackRef(String key, String title) { this.key = key; this.title = title; }
    }

    boolean hasLocalTracks(){return !tracks.isEmpty();}
    boolean isRadioMode(){return radioMode;}
    boolean available(){return radioMode?(activeStation!=null||!radioStations.isEmpty()):!tracks.isEmpty();}
    int trackCount(){return radioMode?radioStations.size():tracks.size();}
    RadioDirectory.Station activeRadioStation(){return activeStation;}
    String radioStationsPreset(){return radioStationsPreset;}
    List<RadioDirectory.Station> radioStations(){return new ArrayList<>(radioStations);}
    String radioError(){return radioError;}
    String radioNowPlaying(){return radioNowPlaying;}
    boolean radioBuffering(){return radioBuffering;}
    String currentTrackKey(){return radioMode?"":trackKey(currentIndex);}
    String currentTrackUri(){return (radioMode||currentIndex<0||currentIndex>=tracks.size())?"":tracks.get(currentIndex).uri;}
    boolean radioTimeshiftActive(){
        RadioTimeshiftBuffer ts=radioTimeshift;
        return radioMode&&ts!=null&&ts.isActive();
    }
    int radioTimeshiftLagSeconds(){
        RadioTimeshiftBuffer ts=radioTimeshift;
        return ts!=null&&ts.isActive()?ts.lagSeconds():0;
    }
    int radioTimeshiftBufferedSeconds(){
        RadioTimeshiftBuffer ts=radioTimeshift;
        return ts!=null&&ts.isActive()?ts.bufferedSeconds():0;
    }
    float radioTimeshiftBufferFraction(){
        RadioTimeshiftBuffer ts=radioTimeshift;
        return ts!=null&&ts.isActive()?ts.bufferFillFraction():0f;
    }
    float radioTimeshiftPosFraction(){
        RadioTimeshiftBuffer ts=radioTimeshift;
        return ts!=null&&ts.isActive()?ts.playbackPositionFraction():1f;
    }
    void seekRadioBySeconds(int deltaSec){
        RadioTimeshiftBuffer ts=radioTimeshift;
        RadioDirectory.Station station=activeStation;
        if(!radioMode||ts==null||!ts.isActive()||station==null)return;
        String targetUrl=ts.seekBySeconds(deltaSec);
        if(targetUrl==null)return;
        reopenRadioOnTimeshift(station,targetUrl);
    }
    void jumpRadioToLive(){
        RadioTimeshiftBuffer ts=radioTimeshift;
        RadioDirectory.Station station=activeStation;
        if(!radioMode||ts==null||!ts.isActive()||station==null)return;
        String targetUrl=ts.jumpToLive();
        if(targetUrl==null)return;
        reopenRadioOnTimeshift(station,targetUrl);
    }
    private void reopenRadioOnTimeshift(RadioDirectory.Station station,String localUrl){
        if(!playingAllowed()||!sessionPlaybackAuthorized)return;
        if(radioReconnectTask!=null){handler.removeCallbacks(radioReconnectTask);radioReconnectTask=null;}
        cancelRadioResolveTimeout();
        CancellationSignal resolveSig=radioResolveCancel;
        radioResolveCancel=null;
        if(resolveSig!=null){try{resolveSig.cancel();}catch(Exception ignored){}}
        stopIcyPoller();
        releaseRadioMediaPlayerOnly();
        radioLoading=true;
        radioPrepared=false;
        final int token=++radioSessionToken;
        startPreparedRadioPlayer(token,station,localUrl,radioDirectUrl!=null?radioDirectUrl:station.streamUrl,false);
        notifyStateChanged();
    }
    boolean radioRetryAvailable(){
        return radioMode&&radioError!=null&&!radioLoading&&!radioBuffering&&!playing()
                &&prefs.getBoolean("gamingMusicEnabled",true);
    }
    void retryRadio(){
        if(!radioMode)return;
        radioReconnectAttempts=0;
        radioAutoFailoverHops=0;
        sessionPlaybackAuthorized=true;
        prefs.edit().putBoolean("gamingMusicEnabled",true).apply();
        active(true);
    }
    long radioSleepRemainingMs(){
        if(radioSleepDeadlineMs<=0L)return 0L;
        long left=radioSleepDeadlineMs-SystemClock.elapsedRealtime();
        return left>0L?left:0L;
    }
    void setRadioSleepMinutes(int minutes){
        if(radioSleepTask!=null){handler.removeCallbacks(radioSleepTask);radioSleepTask=null;}
        if(minutes<=0){radioSleepDeadlineMs=0L;notifyStateChanged();return;}
        long delayMs=minutes*60_000L;
        radioSleepDeadlineMs=SystemClock.elapsedRealtime()+delayMs;
        Runnable task=new Runnable(){
            @Override public void run(){
                if(radioSleepTask!=this)return;
                radioSleepTask=null;
                radioSleepDeadlineMs=0L;
                if(!radioMode)return;
                sessionPlaybackAuthorized=false;
                prefs.edit().putBoolean("gamingMusicEnabled",false).apply();
                stop(true);
            }
        };
        radioSleepTask=task;
        handler.postDelayed(task,delayMs);
        notifyStateChanged();
    }
    Bitmap radioArtwork(){return radioArtBitmap;}
    int radioAccentColor(){return radioArtAccent;}

    void setRadioMode(boolean enabled){
        if(radioMode==enabled)return;
        boolean wasPlaying=playing()||loading();
        boolean canResume=wasPlaying&&foreground&&prefs.getBoolean("gamingMusicEnabled",true)
                &&(enabled?(activeStation!=null||!radioStations.isEmpty()):!tracks.isEmpty());
        stop(!canResume);
        if(!enabled&&radioSleepTask!=null)setRadioSleepMinutes(0);
        radioError=null;
        radioAutoFailoverHops=0;
        radioMode=enabled;
        // Avoid persisting an automatic fallback to Radio before async catalog bootstrap finishes.
        if(catalogLoaded||!enabled){
            radioModeOverridden=true;
            prefs.edit().putBoolean("gamingMusicRadioMode",enabled).apply();
        }
        if(!enabled&&tracks.isEmpty())return;
        if(canResume){
            sessionPlaybackAuthorized=true;
            active(true);
        }
    }

    void setRadioStations(List<RadioDirectory.Station> stations){
        setRadioStations(stations,null);
    }

    void setRadioStations(List<RadioDirectory.Station> stations,String preset){
        radioStationsOverridden=true;
        radioStations.clear();
        if(stations!=null)radioStations.addAll(stations);
        if(preset!=null)radioStationsPreset=preset;
        radioIndex=findRadioIndex(activeStation);
    }

    void playRadioStation(RadioDirectory.Station station){
        playRadioStation(station,true);
    }

    private void playRadioStation(RadioDirectory.Station station,boolean manualSelection){
        if(station==null||!RadioDirectory.isSupportedStreamUrl(station.streamUrl))return;
        stop(false);
        if(manualSelection){
            sessionPlaybackAuthorized=true;
            radioReconnectAttempts=0;
            radioAutoFailoverHops=0;
        }else if(!sessionPlaybackAuthorized){
            return;
        }
        radioNowPlaying=null;
        radioMode=true;
        radioModeOverridden=true;
        radioStationsOverridden=true;
        radioError=null;
        activeStation=station;
        MusicRadioWatchdog.recordRadioTuneAttempt(context);
        if(manualSelection){
            final RadioDirectory.Station recentStation=station;
            radioDiskWorker.execute(()->RadioDirectory.recordRecentStation(context,recentStation));
        }
        radioIndex=findRadioIndex(station);
        if(radioIndex<0){
            radioStations.add(0,station);
            radioIndex=0;
        }
        SharedPreferences.Editor editor=prefs.edit().putBoolean("gamingMusicRadioMode",true)
                .putBoolean("gamingMusicEnabled",true);
        if(manualSelection){
            editor.putString("gamingRadioStationJson",RadioDirectory.serializeFavorites(java.util.Collections.singletonList(station))
                    .replaceFirst("^\\[","").replaceFirst("\\]$",""));
        }
        editor.apply();
        loadRadioArtwork(station,null);
        if(manualSelection)RadioDirectory.reportClick(station.id);
        active(true);
    }

    void loadRadioArtwork(RadioDirectory.Station station,Runnable onReady){
        if(station==null){
            if(radioArtCancel!=null){try{radioArtCancel.cancel();}catch(Exception ignored){}radioArtCancel=null;}
            radioArtBitmap=null;radioArtAccent=DEFAULT_ACCENT;radioArtKey=null;
            radioArtLoading=false;pendingRadioArtReady.clear();return;
        }
        String key=station.id+"|"+station.favicon;
        if(key.equals(radioArtKey)){
            if(radioArtLoading){
                if(onReady!=null&&!pendingRadioArtReady.contains(onReady))pendingRadioArtReady.add(onReady);
            }else if(onReady!=null){
                handler.post(onReady);
            }
            return;
        }
        if(radioArtCancel!=null){try{radioArtCancel.cancel();}catch(Exception ignored){}radioArtCancel=null;}
        radioArtKey=key;
        pendingRadioArtReady.clear();
        if(onReady!=null)pendingRadioArtReady.add(onReady);
        if(station.favicon.isEmpty()){
            radioArtBitmap=null;
            radioArtAccent=DEFAULT_ACCENT;
            radioArtLoading=false;
            List<Runnable> callbacks=new ArrayList<>(pendingRadioArtReady);
            pendingRadioArtReady.clear();
            for(Runnable cb:callbacks)handler.post(cb);
            return;
        }
        radioArtBitmap=null;
        radioArtAccent=DEFAULT_ACCENT;
        radioArtLoading=true;
        final CancellationSignal artSig=new CancellationSignal();
        radioArtCancel=artSig;
        radioArtWorker.execute(()->{
            if(artSig.isCanceled())return;
            Bitmap bmp=null;
            int accent=DEFAULT_ACCENT;
            try{
                bmp=RadioDirectory.loadOrFetchFavicon(context,station,artSig);
                if(artSig.isCanceled())return;
                accent=bmp!=null?extractAccentColor(bmp):DEFAULT_ACCENT;
            }catch(Throwable ignored){
                bmp=null;
                accent=DEFAULT_ACCENT;
            }
            final Bitmap finalBmp=bmp;
            final int finalAccent=accent;
            handler.post(()->{
                if(artSig.isCanceled()||!key.equals(radioArtKey))return;
                if(radioArtCancel==artSig)radioArtCancel=null;
                radioArtLoading=false;
                radioArtBitmap=finalBmp;
                radioArtAccent=finalAccent;
                List<Runnable> callbacks=new ArrayList<>(pendingRadioArtReady);
                pendingRadioArtReady.clear();
                for(Runnable cb:callbacks)cb.run();
            });
        });
    }

    private int findRadioIndex(RadioDirectory.Station target){
        if(target==null)return -1;
        for(int i=0;i<radioStations.size();i++){
            if(RadioDirectory.sameStation(radioStations.get(i),target))return i;
        }
        return -1;
    }

    List<TrackRef> trackRefs(){
        ArrayList<TrackRef> out = new ArrayList<>(tracks.size());
        for (Track t : tracks) out.add(new TrackRef(t.key(), t.title));
        return out;
    }
    void reloadTrackMeta(){
        synchronized(metaCache){metaGeneration++;metaCache.clear();metaPending.clear();}
    }
    String[] trackNames(){
        if(radioMode){
            String[] names=new String[radioStations.size()];
            for(int i=0;i<radioStations.size();i++)names[i]=radioStations.get(i).name;
            return names;
        }
        String[] names=new String[tracks.size()];for(int i=0;i<tracks.size();i++)names[i]=tracks.get(i).title;return names;
    }
    String title(){
        if(radioMode)return activeStation!=null?activeStation.name:"Select a radio station";
        return !tracks.isEmpty()?tracks.get(Math.max(0,Math.min(currentIndex,tracks.size()-1))).title:"No music found";
    }
    int trackIndex(){return radioMode?Math.max(0,radioIndex):currentIndex;}
    private String trackKey(int index){return index<0||index>=tracks.size()?"":tracks.get(index).key();}
    int repeatMode(){
        int mode=prefs.getInt("gamingMusicRepeat",REPEAT_ALL);
        return mode>=REPEAT_ALL&&mode<=REPEAT_OFF?mode:REPEAT_ALL;
    }
    int cycleRepeatMode(){
        int next=(repeatMode()+1)%3;
        prefs.edit().putInt("gamingMusicRepeat",next).apply();
        shuffledRoundPlayed=0;
        if(current!=null)current.setLoop(shouldLoopCurrent());
        return next;
    }
    private boolean shouldLoopCurrent(){
        int mode=repeatMode();
        return tracks.size()<=1?mode!=REPEAT_OFF:mode==REPEAT_ONE;
    }
    TrackMeta trackMeta(int index){
        String key=trackKey(index);
        if(key.isEmpty())return null;
        synchronized(metaCache){return metaCache.get(key);}
    }
    void loadTrackMeta(int index,Runnable onReady){
        if(index<0||index>=tracks.size())return;
        Track track=tracks.get(index);
        String key=track.key();
        final int generation;
        synchronized(metaCache){
            if(metaCache.containsKey(key)||!metaPending.add(key))return;
            generation=metaGeneration;
        }
        metaWorker.execute(()->{
            TrackMeta meta=null;
            try{
                meta=readTrackMeta(track);
            }catch(Throwable ignored){
                meta=new TrackMeta(null,null,null,DEFAULT_ACCENT);
            }finally{
                synchronized(metaCache){
                    metaPending.remove(key);
                    if(generation==metaGeneration){
                        if(meta==null)meta=new TrackMeta(null,null,null,DEFAULT_ACCENT);
                        metaCache.put(key,meta);
                    }
                }
            }
            if(onReady!=null&&generation==metaGeneration)handler.post(onReady);
        });
    }
    private TrackMeta readTrackMeta(Track track){
        String artist=null, album=null;
        Bitmap cover=null;
        MediaMetadataRetriever retriever=new MediaMetadataRetriever();
        android.content.res.AssetFileDescriptor afd=null;
        try{
            if(track.uri!=null&&track.uri.startsWith("asset:")){
                afd=context.getAssets().openFd(track.uri.substring(6));
                retriever.setDataSource(afd.getFileDescriptor(),afd.getStartOffset(),afd.getLength());
            }else if(track.uri!=null){
                retriever.setDataSource(context,Uri.parse(track.uri));
            }
            artist=cleanMeta(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
            if(artist==null)artist=cleanMeta(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST));
            album=cleanMeta(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM));
            cover=decodeCover(retriever.getEmbeddedPicture());
        }catch(Exception ignored){
        }finally{
            try{retriever.release();}catch(Exception ignored){}
            if(afd!=null)try{afd.close();}catch(Exception ignored){}
        }
        GamingMusicArtwork.CachedArt cached = (cover == null || artist == null || album == null)
                ? GamingMusicArtwork.loadCached(context, track.key()) : null;
        if (cached != null) {
            if (cover == null) cover = cached.bitmap;
            if (artist == null) artist = cached.artist;
            if (album == null) album = cached.album;
        }
        int accent=cover!=null?extractAccentColor(cover):DEFAULT_ACCENT;
        return new TrackMeta(artist,album,cover,accent);
    }
    private static String cleanMeta(String raw){
        if(raw==null)return null;
        String trimmed=raw.trim();
        return trimmed.isEmpty()?null:trimmed;
    }
    private static Bitmap decodeCover(byte[] picture){
        if(picture==null||picture.length==0)return null;
        BitmapFactory.Options bounds=new BitmapFactory.Options();
        bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(picture,0,picture.length,bounds);
        int sample=1;
        while(Math.max(bounds.outWidth/sample,bounds.outHeight/sample)>256)sample*=2;
        BitmapFactory.Options options=new BitmapFactory.Options();
        options.inSampleSize=sample;
        options.inPreferredConfig=Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(picture,0,picture.length,options);
    }
    private static int extractAccentColor(Bitmap bitmap){
        if(bitmap==null||bitmap.isRecycled()||bitmap.getWidth()<1||bitmap.getHeight()<1)return DEFAULT_ACCENT;
        float[] hsv=new float[3];
        int stepX=Math.max(1,bitmap.getWidth()/12),stepY=Math.max(1,bitmap.getHeight()/12);
        long rSum=0,gSum=0,bSum=0;int count=0;
        for(int y=stepY/2;y<bitmap.getHeight();y+=stepY)for(int x=stepX/2;x<bitmap.getWidth();x+=stepX){
            int px=bitmap.getPixel(x,y);if(Color.alpha(px)<160)continue;
            Color.RGBToHSV(Color.red(px),Color.green(px),Color.blue(px),hsv);
            if(hsv[1]<0.25f||hsv[2]<0.22f||hsv[2]>0.95f)continue;
            rSum+=Color.red(px);gSum+=Color.green(px);bSum+=Color.blue(px);count++;
        }
        if(count<2)return DEFAULT_ACCENT;
        return Color.rgb(Math.min(255,(int)(rSum/count+24)),Math.min(255,(int)(gSum/count+24)),Math.min(255,(int)(bSum/count+24)));
    }

    /** Replace the cached playlist after an explicit folder scan, keeping the current song when possible. */
    void libraryRefreshed(){
        String currentKey=trackKey(currentIndex);
        int prevCount=tracks.size();
        tracksGeneration++;
        List<Track> updated=loadTracks();
        synchronized(metaCache){metaGeneration++;metaCache.clear();metaPending.clear();}
        tracks=updated;
        int kept=-1;for(int i=0;i<tracks.size();i++)if(tracks.get(i).key().equals(currentKey)){kept=i;break;}
        if(kept<0||tracks.size()!=prevCount){
            queue=new GamingMusicQueue(Math.max(1,tracks.size()),new Random());
            queue.reset();history.clear();shuffledRoundPlayed=0;
        }
        if(kept>=0){
            currentIndex=kept;
            if(current!=null)current.setLoop(shouldLoopCurrent());
            savePosition();
            notifyStateChanged();
            return;
        }
        lastDurationMs=0;
        if(radioMode){currentIndex=0;resumePosition=0;savePosition();notifyStateChanged();return;}
        if(!tracks.isEmpty()){currentIndex=0;jumpToTrack(0,false);return;}
        stop(true);
    }
    int positionMillis(){
        if(radioMode)return 0;
        if(currentReady&&current!=null)return current.positionMs;
        return resumePosition;
    }
    int durationMillis(){
        if(radioMode)return 0;
        if(currentReady&&current!=null&&current.durationMs>0)return current.durationMs;
        return lastDurationMs;
    }
    void previous(){
        if(radioMode){
            if(radioStations.isEmpty())return;
            int idx=radioIndex<=0?radioStations.size()-1:radioIndex-1;
            playRadioStation(radioStations.get(idx));
            return;
        }
        int count=tracks.size();
        if(count==1){next();return;}
        if(count>1){
            int index=history.isEmpty()?(currentIndex+count-1)%count:history.removeLast();
            selectTrack(index,true);
        }
    }

    void startPlayback(){
        sessionPlaybackAuthorized=true;
        radioAutoFailoverHops=0;
        pausedByTransientFocus=false;
        prefs.edit().putBoolean("gamingMusicEnabled",true).apply();
        active(true);
    }

    void active(boolean value){
        foreground=value;
        if(value&&!catalogLoaded&&!available()&&prefs.getBoolean("gamingMusicEnabled",true)&&sessionPlaybackAuthorized){
            pendingActivateAfterLoad=true;
            handoffPending=false;handler.removeCallbacks(stopUnclaimedHandoff);
            return;
        }
        pendingActivateAfterLoad=false;
        if(!available()||!value||!prefs.getBoolean("gamingMusicEnabled",true)){handoffPending=false;handler.removeCallbacks(stopUnclaimedHandoff);sessionPlaybackAuthorized=false;stop(true);return;}
        if(!sessionPlaybackAuthorized){handoffPending=false;handler.removeCallbacks(stopUnclaimedHandoff);stop(true);return;}
        handoffPending=false;handler.removeCallbacks(stopUnclaimedHandoff);pausedByTransientFocus=false;
        if(!focused){
            if(audio==null)return;
            int result;
            if(Build.VERSION.SDK_INT>=26){
                focusRequest=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
                        .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(this,handler).build();
                result=audio.requestAudioFocus(focusRequest);
            }else result=audio.requestAudioFocus(this,AudioManager.STREAM_MUSIC,AudioManager.AUDIOFOCUS_GAIN);
            focused=result==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        }
        if(focused){
            if(radioMode){
                if(radioPlayer==null&&!radioLoading&&radioReconnectTask==null){
                    if(radioError!=null)radioReconnectAttempts=0;
                    openRadio();
                }
            }else if(current==null){
                openCurrent();
            }
        }
    }
    /** Preserve the live decoder only while Home and Gaming exchange foreground ownership. */
    void handoff(){
        if(!available()||!prefs.getBoolean("gamingMusicEnabled",true)
                ||!sessionPlaybackAuthorized
                ||(!loading()&&!playing())){active(false);return;}
        handoffPending=true;
        handler.removeCallbacks(stopUnclaimedHandoff);
        handler.postDelayed(stopUnclaimedHandoff,HANDOFF_TIMEOUT_MS);
    }
    boolean resumePendingHandoff(){
        if(!handoffPending||!sessionPlaybackAuthorized)return false;
        active(true);
        return true;
    }
    private boolean playingAllowed(){return available()&&foreground&&focused&&prefs.getBoolean("gamingMusicEnabled",true);}
    private float level(){return Math.max(0,Math.min(100,prefs.getInt("gamingMusicVolume",25)))/100f;}

    boolean loading(){return radioMode?(radioLoading||radioBuffering):(current!=null&&!currentReady);}
    boolean playing(){return radioMode?(radioPrepared&&radioPlayer!=null&&isRadioPlayingSafe()):(currentReady&&current!=null&&current.isActive());}

    private boolean isRadioPlayingSafe(){
        try{return radioPlayer!=null&&radioPlayer.isPlaying();}
        catch(IllegalStateException ignored){return false;}
    }

    private void openRadio(){
        if(!playingAllowed()||!sessionPlaybackAuthorized)return;
        if(activeStation==null&&!radioStations.isEmpty())activeStation=radioStations.get(0);
        if(activeStation==null||!RadioDirectory.isSupportedStreamUrl(activeStation.streamUrl))return;
        releaseRadioPlayer();
        radioError=null;
        radioLoading=true;
        radioPrepared=false;
        final int token=++radioSessionToken;
        final RadioDirectory.Station station=activeStation;
        final CancellationSignal resolveSig=new CancellationSignal();
        radioResolveCancel=resolveSig;
        cancelRadioResolveTimeout();
        Runnable resolveTimeout=()->{
            if(token!=radioSessionToken||radioPrepared||!radioLoading)return;
            try{resolveSig.cancel();}catch(Exception ignored){}
            scheduleRadioReconnect(token,station,"Stream resolve timed out");
        };
        radioResolveTimeout=resolveTimeout;
        handler.postDelayed(resolveTimeout,RADIO_RESOLVE_TIMEOUT_MS);
        loadRadioArtwork(station,null);
        notifyStateChanged();
        radioResolveExecutor.execute(()->{
            String resolvedUrl=RadioDirectory.resolvePlayableStreamUrl(station.streamUrl,resolveSig);
            if(token!=radioSessionToken||resolveSig.isCanceled())return;
            String playUrl=resolvedUrl;
            RadioTimeshiftBuffer createdTs=null;
            boolean tryTimeshift=resolvedUrl!=null&&!resolvedUrl.trim().isEmpty()
                    &&!station.hls&&!RadioDirectory.looksLikePlaylistUrl(resolvedUrl)
                    &&DetoxAudioSmartEngine.timeshiftEnabled(context);
            if(tryTimeshift){
                RadioTimeshiftBuffer ts=new RadioTimeshiftBuffer(context,station.bitrate);
                String localUrl=ts.startBlocking(resolvedUrl,resolveSig);
                if(token!=radioSessionToken||resolveSig.isCanceled()){
                    radioTimeshiftReleaseExecutor.execute(ts::stop);
                    return;
                }
                if(localUrl!=null){
                    createdTs=ts;
                    playUrl=localUrl;
                }
            }
            final RadioTimeshiftBuffer finalTs=createdTs;
            final String finalPlayUrl=playUrl;
            final String finalDirectUrl=resolvedUrl;
            handler.post(()->{
                if(token!=radioSessionToken||resolveSig.isCanceled()||!playingAllowed()){
                    if(finalTs!=null)radioTimeshiftReleaseExecutor.execute(finalTs::stop);
                    return;
                }
                cancelRadioResolveTimeout();
                if(finalDirectUrl==null||finalDirectUrl.trim().isEmpty()){
                    if(finalTs!=null)radioTimeshiftReleaseExecutor.execute(finalTs::stop);
                    scheduleRadioReconnect(token,station,"Stream unavailable");
                    return;
                }
                if(radioTimeshift!=null&&radioTimeshift!=finalTs){
                    RadioTimeshiftBuffer staleTs=radioTimeshift;
                    radioTimeshiftReleaseExecutor.execute(staleTs::stop);
                }
                radioTimeshift=finalTs;
                radioDirectUrl=finalDirectUrl;
                startPreparedRadioPlayer(token,station,finalPlayUrl,finalDirectUrl,true);
            });
        });
    }

    private void startPreparedRadioPlayer(int token,RadioDirectory.Station station,String streamUrl,String icyUrl,boolean recordHealth){
        if(token!=radioSessionToken||!playingAllowed())return;
        MediaPlayer mp=new MediaPlayer();
        radioPlayer=mp;
        Runnable timeout=()->{
            if(token!=radioSessionToken||mp!=radioPlayer||radioPrepared)return;
            scheduleRadioReconnect(token,station,"Stream timed out");
        };
        radioPrepareTimeout=timeout;
        radioConnectStartedMs=SystemClock.elapsedRealtime();
        handler.postDelayed(timeout,12_000L);
        try{
            mp.setAudioAttributes(attributes);
            mp.setOnPreparedListener(player->{
                if(token!=radioSessionToken||player!=radioPlayer){
                    radioReleaseExecutor.execute(()->releaseSpecificRadio(player));
                    return;
                }
                if(!playingAllowed()){
                    releaseRadioPlayer();
                    notifyStateChanged();
                    return;
                }
                if(radioPrepareTimeout!=null){
                    handler.removeCallbacks(radioPrepareTimeout);
                    radioPrepareTimeout=null;
                }
                radioLoading=false;
                radioPrepared=true;
                radioBuffering=false;
                radioError=null;
                long connectMs=radioConnectStartedMs>0L?Math.max(1L,SystemClock.elapsedRealtime()-radioConnectStartedMs):0L;
                MusicRadioWatchdog.recordRadioSuccess(context,connectMs);
                if(recordHealth)DetoxAudioSmartEngine.recordRadioSuccess(context,station.streamUrl,connectMs);
                float g=level()*launchGain*(duckedByFocus?0.25f:1f);
                try{
                    DetoxAudioSmartEngine.attachSession(context,player.getAudioSessionId());
                    cancelRadioDeadAirCheck();
                    scheduleRadioStabilityReset(token);
                    startIcyPoller(token,station,icyUrl);
                    player.setVolume(g,g);
                    player.start();
                    notifyStateChanged();
                }catch(RuntimeException err){
                    scheduleRadioReconnect(token,station,"Stream unavailable");
                }
            });
            mp.setOnErrorListener((player,what,extra)->{
                if(token!=radioSessionToken||player!=radioPlayer)return true;
                DetoxDiagnostics.recordFailure("DetoxRadio","Radio stream",station.name,new IllegalStateException("MediaPlayer error "+what+"/"+extra));
                scheduleRadioReconnect(token,station,"Stream offline ("+what+")");
                return true;
            });
            mp.setOnInfoListener((player,what,extra)->{
                if(token!=radioSessionToken||player!=radioPlayer)return false;
                if(what==MediaPlayer.MEDIA_INFO_BUFFERING_START){
                    MusicRadioWatchdog.recordRadioBufferingStart();
                    if(!radioBuffering){radioBuffering=true;notifyStateChanged();}
                    scheduleRadioDeadAirCheck(token,station);
                    return true;
                }
                if(what==MediaPlayer.MEDIA_INFO_BUFFERING_END){
                    MusicRadioWatchdog.recordRadioBufferingEnd(context);
                    cancelRadioDeadAirCheck();
                    if(radioBuffering){radioBuffering=false;notifyStateChanged();}
                    return true;
                }
                return false;
            });
            mp.setOnCompletionListener(player->{
                if(token!=radioSessionToken||player!=radioPlayer)return;
                scheduleRadioReconnect(token,station,"Stream disconnected");
            });
            mp.setDataSource(context,Uri.parse(streamUrl));
            mp.prepareAsync();
        }catch(Exception err){
            DetoxDiagnostics.recordFailure("DetoxRadio","Radio open",station.name,err);
            scheduleRadioReconnect(token,station,"Could not open stream");
        }
    }

    private void scheduleRadioStabilityReset(int token){
        if(radioStableResetTask!=null)handler.removeCallbacks(radioStableResetTask);
        Runnable reset=new Runnable(){
            @Override public void run(){
                if(radioStableResetTask!=this)return;
                radioStableResetTask=null;
                if(token==radioSessionToken&&radioPrepared&&isRadioPlayingSafe()){
                    radioReconnectAttempts=0;
                    radioAutoFailoverHops=0;
                }
            }
        };
        radioStableResetTask=reset;
        handler.postDelayed(reset,RadioReconnectPolicy.STABLE_PLAY_RESET_MS);
    }

    private void scheduleRadioReconnect(int failedToken,RadioDirectory.Station station,String message){
        if(failedToken!=radioSessionToken||station==null
                ||!RadioDirectory.sameStation(activeStation,station))return;
        if(!playingAllowed()){releaseRadioPlayer();notifyStateChanged();return;}
        if(!DetoxSmartEngine.isNetworkOnline(context)){
            radioLoading=false;
            radioError="Offline · Local Music ready";
            releaseRadioPlayer();
            notifyStateChanged();
            return;
        }
        radioError=message;
        MusicRadioWatchdog.recordRadioError(context,message);
        DetoxAudioSmartEngine.recordRadioFailure(context,station.streamUrl);
        cancelRadioDeadAirCheck();
        releaseRadioPlayer();
        int attempt=radioReconnectAttempts+1;
        int delay=RadioReconnectPolicy.delayMillisForAttempt(attempt);
        if(delay<0){
            radioLoading=false;
            if(radioAutoFailoverHops<2&&radioStations.size()>1&&!MusicRadioWatchdog.shouldThrottleFailover()){
                int currentIdx=findRadioIndex(station);
                if(currentIdx<0)currentIdx=Math.max(-1,radioIndex);
                int nextIdx=(currentIdx+1)%radioStations.size();
                RadioDirectory.Station fallback=radioStations.get(nextIdx);
                if(fallback!=null&&!RadioDirectory.sameStation(fallback,station)&&RadioDirectory.isSupportedStreamUrl(fallback.streamUrl)){
                    radioAutoFailoverHops++;
                    radioReconnectAttempts=0;
                    MusicRadioWatchdog.recordAutoRecovery(context,"Failover -> "+fallback.name);
                    playRadioStation(fallback,false);
                    return;
                }
            }
            notifyStateChanged();
            return;
        }
        radioReconnectAttempts=attempt;
        int retryToken=radioSessionToken;
        radioLoading=true;
        Runnable retry=new Runnable(){
            @Override public void run(){
                if(radioReconnectTask!=this)return;
                radioReconnectTask=null;
                if(retryToken!=radioSessionToken||!playingAllowed()
                        ||!RadioDirectory.sameStation(activeStation,station)){
                    radioLoading=false;
                    notifyStateChanged();
                    return;
                }
                radioLoading=false;
                openRadio();
            }
        };
        radioReconnectTask=retry;
        handler.postDelayed(retry,delay);
        notifyStateChanged();
    }

    private void releaseRadioMediaPlayerOnly(){
        radioSessionToken++;
        radioLoading=false;
        radioPrepared=false;
        radioBuffering=false;
        if(radioPrepareTimeout!=null){
            handler.removeCallbacks(radioPrepareTimeout);
            radioPrepareTimeout=null;
        }
        cancelRadioDeadAirCheck();
        MediaPlayer mp=radioPlayer;
        radioPlayer=null;
        if(mp!=null){
            radioReleaseExecutor.execute(()->releaseSpecificRadio(mp));
        }
    }

    private void cancelRadioResolveTimeout(){
        if(radioResolveTimeout!=null){
            handler.removeCallbacks(radioResolveTimeout);
            radioResolveTimeout=null;
        }
    }

    private void releaseRadioPlayer(){
        releaseRadioMediaPlayerOnly();
        cancelRadioResolveTimeout();
        if(radioStableResetTask!=null){
            handler.removeCallbacks(radioStableResetTask);
            radioStableResetTask=null;
        }
        stopIcyPoller();
        CancellationSignal resolveSig=radioResolveCancel;
        radioResolveCancel=null;
        if(resolveSig!=null){
            try{resolveSig.cancel();}catch(Exception ignored){}
        }
        RadioTimeshiftBuffer ts=radioTimeshift;
        radioTimeshift=null;
        radioDirectUrl=null;
        if(ts!=null){
            radioTimeshiftReleaseExecutor.execute(ts::stop);
        }
        radioNowPlaying=null;
    }

    private void scheduleRadioDeadAirCheck(int token,RadioDirectory.Station station){
        cancelRadioDeadAirCheck();
        if(!DetoxAudioSmartEngine.deadAirEnabled(context)||station==null)return;
        Runnable task=new Runnable(){
            @Override public void run(){
                if(radioDeadAirTask!=this||token!=radioSessionToken||!radioBuffering||!playingAllowed())return;
                radioDeadAirTask=null;
                scheduleRadioReconnect(token,station,"Stream stalled — switching");
            }
        };
        radioDeadAirTask=task;
        handler.postDelayed(task,DetoxAudioSmartPolicy.DEAD_AIR_MS);
    }
    private void cancelRadioDeadAirCheck(){
        if(radioDeadAirTask!=null){handler.removeCallbacks(radioDeadAirTask);radioDeadAirTask=null;}
    }

    private static void releaseSpecificRadio(MediaPlayer mp){
        if(mp==null)return;
        try{DetoxAudioSmartEngine.releaseSession(mp.getAudioSessionId());}catch(Exception ignored){}
        try{if(mp.isPlaying())mp.stop();}catch(Exception ignored){}
        try{mp.reset();}catch(Exception ignored){}
        try{mp.release();}catch(Exception ignored){}
    }

    private void openCurrent(){
        if(radioMode){openRadio();return;}
        if(!playingAllowed()||!sessionPlaybackAuthorized||tracks.isEmpty())return;
        releaseRadioPlayer();
        currentReady=false;
        PcmPlayer player=new PcmPlayer(tracks.get(currentIndex),currentIndex,resumePosition,shouldLoopCurrent());
        current=player;
        setVolume(player,level());
        player.start();
        notifyStateChanged();
    }
    void next(){
        if(radioMode){
            if(radioStations.isEmpty())return;
            int idx=(Math.max(-1,radioIndex)+1)%radioStations.size();
            playRadioStation(radioStations.get(idx));
            return;
        }
        if(tracks.isEmpty())return;
        DetoxAudioSmartEngine.recordTrackSkip(context,trackKey(currentIndex),positionMillis());
        int index=tracks.size()==1?currentIndex
                :queue.next(currentIndex,prefs.getBoolean("gamingMusicShuffle",true));
        if(tracks.size()>2&&prefs.getBoolean("gamingMusicShuffle",true)&&DetoxAudioSmartEngine.shouldAvoidTrack(context,trackKey(index))){
            int alt=queue.next(index,true);
            if(alt!=currentIndex)index=alt;
        }
        jumpToTrack(index,false);
    }

    void select(int index){
        if(radioMode){
            if(index>=0&&index<radioStations.size())playRadioStation(radioStations.get(index));
            return;
        }
        if(index<0||index>=tracks.size())return;
        sessionPlaybackAuthorized=true;
        foreground=true;
        prefs.edit().putBoolean("gamingMusicEnabled",true).apply();
        selectTrack(index,false);
    }
    private void selectTrack(int index,boolean previous){
        if(index<0||index>=tracks.size())return;
        if(!previous)queue.reset();
        jumpToTrack(index,previous);
    }

    private void jumpToTrack(int index,boolean previous){
        if(!previous)rememberCurrent(index);
        handler.removeCallbacks(stopUnclaimedHandoff);
        handler.removeCallbacks(retryFailedTrack);
        PcmPlayer old=current;
        current=null;currentReady=false;
        if(old!=null)old.release();
        currentIndex=index;
        shuffledRoundPlayed=0;
        resumePosition=0;
        lastDurationMs=0;
        failures=0;
        savePosition();
        active(foreground);
    }
    void settingsChanged(){
        if(!prefs.getBoolean("gamingMusicEnabled",true)){sessionPlaybackAuthorized=false;stop(true);return;}
        setVolume(current,level());
        if(sessionPlaybackAuthorized)active(true);
    }
    void volumeChanged(int volume){
        int clamped=Math.max(0,Math.min(100,volume));
        prefs.edit().putInt("gamingMusicVolume",clamped).apply();
        setVolume(current,level());
    }
    void shuffleChanged(){queue.reset();shuffledRoundPlayed=0;}
    void seekBy(int deltaMillis){
        if(radioMode){
            if(radioTimeshiftActive()){
                seekRadioBySeconds(deltaMillis>=0?DetoxAudioSmartPolicy.TIMESHIFT_STEP_SEC:-DetoxAudioSmartPolicy.TIMESHIFT_STEP_SEC);
            }
            return;
        }
        if(tracks.isEmpty())return;
        if(!currentReady||current==null){
            int dur=lastDurationMs;
            int target;
            if(dur>500){
                target=Math.max(0,Math.min(dur-500,resumePosition+deltaMillis));
            }else{
                if(deltaMillis>0)return;
                target=Math.max(0,resumePosition+deltaMillis);
            }
            resumePosition=target;
            if(current!=null)current.seekTo(target);
            savePosition();
            return;
        }
        int dur=current.durationMs>0?current.durationMs:lastDurationMs;
        int pos=current.positionMs;
        int target=dur>250?Math.max(0,Math.min(dur-250,pos+deltaMillis)):Math.max(0,pos+deltaMillis);
        current.seekTo(target);
        resumePosition=target;
        savePosition();
    }
    void seekToFraction(float fraction){
        float clamped=Math.max(0f,Math.min(1f,fraction));
        if(radioMode){
            RadioTimeshiftBuffer ts=radioTimeshift;
            if(ts!=null&&ts.isActive()){
                int bufSec=ts.bufferedSeconds();
                float bufFrac=ts.bufferFillFraction();
                float posInBuf=bufFrac>0.01f?Math.max(0f,Math.min(1f,clamped/bufFrac)):1f;
                int targetLag=Math.round((1f-posInBuf)*bufSec);
                int curLag=ts.lagSeconds();
                int delta=curLag-targetLag;
                if(Math.abs(delta)>=3)seekRadioBySeconds(delta);
            }
            return;
        }
        int dur=durationMillis();
        if(dur<=500||tracks.isEmpty())return;
        int target=Math.max(0,Math.min(dur-250,Math.round(dur*clamped)));
        resumePosition=target;
        if(current!=null)current.seekTo(target);
        savePosition();
        notifyStateChanged();
    }

    private void onTrackPrepared(PcmPlayer player){
        if(player!=current)return;
        failures=0;
        currentReady=true;
        if(player.durationMs>0)lastDurationMs=player.durationMs;
        resumePosition=Math.max(0,player.positionMs);
        DetoxAudioSmartEngine.recordTrackPlayed(context,trackKey(player.index));
        setVolume(player,level());
        notifyStateChanged();
    }
    private void onTrackEnded(PcmPlayer player){
        if(player!=current)return;
        if(!tracks.isEmpty())DetoxAudioSmartEngine.recordTrackCompleted(context,trackKey(currentIndex));
        int mode=repeatMode();
        if(mode==REPEAT_ONE){
            PcmPlayer old=current;current=null;currentReady=false;
            if(old!=null)old.release();
            resumePosition=0;savePosition();
            if(playingAllowed()&&sessionPlaybackAuthorized)openCurrent();
            return;
        }
        boolean shuffle=prefs.getBoolean("gamingMusicShuffle",true);
        boolean endOfQueue=tracks.isEmpty()
                ||(mode==REPEAT_OFF&&(tracks.size()<=1
                    ||(shuffle?(++shuffledRoundPlayed>=tracks.size()):currentIndex>=tracks.size()-1)));
        if(endOfQueue){
            shuffledRoundPlayed=0;
            resumePosition=0;
            currentIndex=0;
            lastDurationMs=0;
            stop(true);
            return;
        }
        int nextTrack=queue.next(currentIndex,shuffle);
        rememberCurrent(nextTrack);
        PcmPlayer old=current;
        current=null;currentReady=false;
        if(old!=null)old.release();
        currentIndex=nextTrack;
        resumePosition=0;
        lastDurationMs=0;
        savePosition();
        if(playingAllowed()&&sessionPlaybackAuthorized)openCurrent();
    }
    private void onTrackFailed(PcmPlayer player,Exception error){
        if(player!=current)return;
        DetoxDiagnostics.recordFailure("DetoxGamingMusic","Music track",titleAt(player.index),error);
        PcmPlayer old=current;
        current=null;currentReady=false;
        if(old!=null)old.release();
        if(tracks.size()>1)currentIndex=queue.next(currentIndex,prefs.getBoolean("gamingMusicShuffle",true));
        resumePosition=0;
        if(++failures>=Math.max(1,tracks.size())){sessionPlaybackAuthorized=false;stop(true);return;}
        notifyStateChanged();
        handler.removeCallbacks(retryFailedTrack);
        handler.postDelayed(retryFailedTrack,250);
    }

    private void setVolume(PcmPlayer player,float volume){
        float effective=Math.max(0f,Math.min(1f,volume*launchGain*(duckedByFocus?0.25f:1f)));
        if(player!=null)player.setVolume(effective);
        if(radioPlayer!=null&&radioPrepared){
            try{radioPlayer.setVolume(effective,effective);}catch(IllegalStateException ignored){}
        }
    }
    void fadeForLaunch(long duration){
        cancelLaunchFade();
        if(bedtimeFadeTask!=null){handler.removeCallbacks(bedtimeFadeTask);bedtimeFadeTask=null;}
        if(focusRampTask!=null){handler.removeCallbacks(focusRampTask);focusRampTask=null;}
        if(duration<=0){active(false);return;}
        long started=SystemClock.uptimeMillis();
        launchFade=new Runnable(){public void run(){
            float progress=Math.min(1,(SystemClock.uptimeMillis()-started)/(float)duration);
            launchGain=1-progress;setVolume(current,level());
            if(progress>=1){active(false);return;}
            handler.postDelayed(this,25);
        }};handler.post(launchFade);
    }
    void cancelLaunchFade(){
        if(launchFade!=null){handler.removeCallbacks(launchFade);launchFade=null;}
        launchGain=1;
        setVolume(current,level());
    }
    private void rememberCurrent(int destination){
        if(currentIndex==destination)return;
        if(history.size()==30)history.removeFirst();
        history.addLast(currentIndex);
    }
    private void savePosition(){
        if(radioMode||tracks.isEmpty())return;
        prefs.edit().putInt("gamingMusicTrack",currentIndex).putInt("gamingMusicPosition",resumePosition)
                .putString("gamingMusicAsset",trackKey(currentIndex)).apply();
    }
    private void stop(boolean abandon){
        handler.removeCallbacks(stopUnclaimedHandoff);
        handler.removeCallbacks(retryFailedTrack);
        if(launchFade!=null){handler.removeCallbacks(launchFade);launchFade=null;}
        if(bedtimeFadeTask!=null){handler.removeCallbacks(bedtimeFadeTask);bedtimeFadeTask=null;}
        if(focusRampTask!=null){handler.removeCallbacks(focusRampTask);focusRampTask=null;}
        cancelRadioResolveTimeout();
        if(radioPrepareTimeout!=null){handler.removeCallbacks(radioPrepareTimeout);radioPrepareTimeout=null;}
        if(radioReconnectTask!=null){handler.removeCallbacks(radioReconnectTask);radioReconnectTask=null;}
        radioReconnectAttempts=0;
        handoffPending=false;
        pausedByTransientFocus=false;
        launchGain=1;
        if(current!=null&&currentReady){
            resumePosition=current.positionMs;
            if(current.durationMs>0)lastDurationMs=current.durationMs;
        }
        savePosition();
        PcmPlayer old=current;current=null;if(old!=null)old.release();
        releaseRadioPlayer();
        currentReady=false;
        if(abandon){
            pendingActivateAfterLoad=false;
            duckedByFocus=false;
            if(audio!=null){if(Build.VERSION.SDK_INT>=26&&focusRequest!=null)audio.abandonAudioFocusRequest(focusRequest);else audio.abandonAudioFocus(this);focusRequest=null;focused=false;}
        }
        notifyStateChanged();
    }
    @Override public void onAudioFocusChange(int change){
        if(change==AudioManager.AUDIOFOCUS_GAIN){
            boolean shouldResume=pausedByTransientFocus;
            focused=true;
            duckedByFocus=false;
            if(playingAllowed()&&sessionPlaybackAuthorized){
                pausedByTransientFocus=false;
                if(shouldResume&&(radioMode?radioPlayer==null&&!radioLoading&&radioReconnectTask==null:current==null)){
                    launchGain=0f;
                    openCurrent();
                    startFocusRampIn();
                }else{
                    startFocusRampIn();
                }
                notifyStateChanged();
            }else if(!sessionPlaybackAuthorized){
                pausedByTransientFocus=false;
            }
        }else if(change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK){
            duckedByFocus=true;
            setVolume(current,level());
        }else if(change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT){
            boolean wasActive=playing()||loading();
            focused=false;
            duckedByFocus=false;
            stop(false);
            pausedByTransientFocus=wasActive&&sessionPlaybackAuthorized;
        }else if(change<0){
            focused=false;
            pausedByTransientFocus=false;
            duckedByFocus=false;
            if(change==AudioManager.AUDIOFOCUS_LOSS){
                sessionPlaybackAuthorized=false;
                MusicRadioWatchdog.recordAudioFocusLoss(context);
            }
            stop(change==AudioManager.AUDIOFOCUS_LOSS);
        }
    }
    private void startIcyPoller(int token,RadioDirectory.Station station,String streamUrl){
        stopIcyPoller();
        if(station==null||station.hls||RadioDirectory.looksLikePlaylistUrl(streamUrl))return;
        radioIcyEmptyStreak=0;
        Runnable poller=new Runnable(){
            @Override public void run(){
                if(radioIcyPoller!=this||token!=radioSessionToken||!playingAllowed()
                        ||!RadioDirectory.sameStation(activeStation,station))return;
                final CancellationSignal sig=new CancellationSignal();
                radioIcyCancel=sig;
                final Runnable self=this;
                radioIcyExecutor.execute(()->{
                    String icyTitle=RadioDirectory.fetchIcyStreamTitle(streamUrl,sig);
                    handler.post(()->{
                        if(sig.isCanceled()||token!=radioSessionToken||radioIcyPoller!=self)return;
                        String nextTitle=(icyTitle!=null&&!icyTitle.trim().isEmpty())?icyTitle:null;
                        if(nextTitle!=null)radioIcyEmptyStreak=0;
                        else radioIcyEmptyStreak=Math.min(radioIcyEmptyStreak+1,6);
                        boolean changed=nextTitle==null?radioNowPlaying!=null:!nextTitle.equals(radioNowPlaying);
                        if(changed){
                            radioNowPlaying=nextTitle;
                            if(nextTitle!=null)DetoxAudioSmartEngine.recordRadioSongLog(context,nextTitle,station.name);
                            notifyStateChanged();
                        }
                        if(radioIcyPoller==self&&token==radioSessionToken&&playingAllowed()){
                            long delayMs=radioIcyEmptyStreak>=4?120_000L:(radioIcyEmptyStreak>=2?60_000L:25_000L);
                            handler.postDelayed(self,delayMs);
                        }
                    });
                });
            }
        };
        radioIcyPoller=poller;
        handler.postDelayed(poller,2_500L);
    }

    private void stopIcyPoller(){
        if(radioIcyPoller!=null){
            handler.removeCallbacks(radioIcyPoller);
            radioIcyPoller=null;
        }
        CancellationSignal sig=radioIcyCancel;
        radioIcyCancel=null;
        if(sig!=null){
            try{sig.cancel();}catch(Exception ignored){}
        }
    }

    private String titleAt(int index){return index<0||index>=tracks.size()?"Unknown track":tracks.get(index).title;}

    /** Smoothly raises playback gain after transient audio focus loss. */
    private void startFocusRampIn(){
        if(focusRampTask!=null){handler.removeCallbacks(focusRampTask);focusRampTask=null;}
        final long startAt=SystemClock.uptimeMillis();
        Runnable step=new Runnable(){
            @Override public void run(){
                if(focusRampTask!=this)return;
                long elapsed=SystemClock.uptimeMillis()-startAt;
                launchGain=DetoxAudioSmartPolicy.focusRampGain(elapsed,DetoxAudioSmartPolicy.FOCUS_RAMP_MS);
                setVolume(current,level());
                if(elapsed<DetoxAudioSmartPolicy.FOCUS_RAMP_MS){handler.postDelayed(this,60L);return;}
                focusRampTask=null;
                launchGain=1f;
                setVolume(current,level());
            }
        };
        focusRampTask=step;
        handler.post(step);
    }

    /** Smoothly lowers playback gain to 0 and pauses without altering the user's saved volume. */
    void fadeOutAndPause(long durationMs){
        if(!playing()&&!loading())return;
        if(launchFade!=null){handler.removeCallbacks(launchFade);launchFade=null;}
        if(focusRampTask!=null){handler.removeCallbacks(focusRampTask);focusRampTask=null;}
        if(bedtimeFadeTask!=null){handler.removeCallbacks(bedtimeFadeTask);bedtimeFadeTask=null;}
        final long span=Math.max(500L,durationMs);
        final long startAt=SystemClock.uptimeMillis();
        final float startGain=launchGain;
        Runnable step=new Runnable(){
            @Override public void run(){
                if(bedtimeFadeTask!=this)return;
                float t=Math.min(1f,(SystemClock.uptimeMillis()-startAt)/(float)span);
                launchGain=startGain*(1f-t);
                setVolume(current,level());
                if(t<1f){handler.postDelayed(this,100L);return;}
                bedtimeFadeTask=null;
                launchGain=1f;
                sessionPlaybackAuthorized=false;
                prefs.edit().putBoolean("gamingMusicEnabled",false).apply();
                stop(true);
            }
        };
        bedtimeFadeTask=step;
        handler.post(step);
    }

    /** Decodes audio on a single background thread directly into a 16-bit PCM AudioTrack. */
    private final class PcmPlayer implements Runnable {
        final Track track;
        final int index;
        volatile boolean loop;
        volatile boolean stopped;
        volatile int positionMs;
        volatile int durationMs;
        volatile float gain=0.25f;
        private float smartGain=1f;
        private int pendingSeekMs=-1;
        private final Object seekLock=new Object();
        private volatile AudioTrack audioTrack;
        private int trackBufSizeBytes=32768;
        private Thread thread;

        PcmPlayer(Track track,int index,int startPosMs,boolean loop){
            this.track=track;this.index=index;this.positionMs=Math.max(0,startPosMs);this.loop=loop;
            if(startPosMs>0)this.pendingSeekMs=startPosMs;
        }
        void setLoop(boolean v){loop=v;}
        boolean isActive(){return !stopped&&thread!=null&&thread.isAlive();}
        void setVolume(float v){
            gain=Math.max(0f,Math.min(1f,v));
            AudioTrack at=audioTrack;
            if(at!=null&&!stopped)try{at.setVolume(gain);}catch(IllegalStateException ignored){}
        }
        void seekTo(int ms){
            int clamped=Math.max(0,ms);
            synchronized(seekLock){
                pendingSeekMs=clamped;
                positionMs=clamped;
            }
        }
        void start(){thread=new Thread(this,"DetoxMusicPCM");thread.setPriority(Thread.NORM_PRIORITY+1);thread.start();}
        void release(){
            stopped=true;
            if(thread!=null)thread.interrupt();
            AudioTrack at=audioTrack;
            if(at!=null){
                try{
                    if(at.getState()==AudioTrack.STATE_INITIALIZED){
                        at.pause();
                        at.flush();
                    }
                }catch(IllegalStateException|NullPointerException ignored){}
            }
        }

        private int writeShorts(AudioTrack at,short[] buf,int count) throws InterruptedException {
            int offset=0;
            int zeroRetries=0;
            while(offset<count&&!stopped){
                int n=at.write(buf,offset,count-offset);
                if(n<0)throw new IllegalStateException("AudioTrack write error: "+n);
                if(n==0){
                    if(++zeroRetries>200)throw new IllegalStateException("AudioTrack write stalled");
                    Thread.sleep(5);
                    continue;
                }
                zeroRetries=0;
                offset+=n;
            }
            return offset;
        }

        private int writeBytes(AudioTrack at,byte[] buf,int count) throws InterruptedException {
            int offset=0;
            int zeroRetries=0;
            while(offset<count&&!stopped){
                int n=at.write(buf,offset,count-offset);
                if(n<0)throw new IllegalStateException("AudioTrack write error: "+n);
                if(n==0){
                    if(++zeroRetries>200)throw new IllegalStateException("AudioTrack write stalled");
                    Thread.sleep(5);
                    continue;
                }
                zeroRetries=0;
                offset+=n;
            }
            return offset;
        }

        @Override public void run(){
            synchronized(pcmDecoderLock){
                if(stopped)return;
                runDecoded();
            }
        }

        private void runDecoded(){
            MediaExtractor extractor=new MediaExtractor();
            MediaCodec codec=null;
            AudioTrack trackOut=null;
            boolean outputDone=false;
            int sampleRate=48000;
            int channels=2;
            try{
                if(track.uri==null)throw new IllegalStateException("Missing track URI");
                if(track.uri.startsWith("asset:")){
                    android.content.res.AssetFileDescriptor afd=context.getAssets().openFd(track.uri.substring(6));
                    try{extractor.setDataSource(afd.getFileDescriptor(),afd.getStartOffset(),afd.getLength());}
                    finally{try{afd.close();}catch(Exception ignored){}}
                }else{
                    extractor.setDataSource(context,Uri.parse(track.uri),null);
                }
                int audioIndex=-1;
                MediaFormat format=null;
                for(int i=0;i<extractor.getTrackCount();i++){
                    MediaFormat f=extractor.getTrackFormat(i);
                    String mime=f.getString(MediaFormat.KEY_MIME);
                    if(mime!=null&&mime.startsWith("audio/")){audioIndex=i;format=f;break;}
                }
                if(audioIndex<0||format==null)throw new IllegalStateException("No audio track");
                extractor.selectTrack(audioIndex);
                long durUs=format.containsKey(MediaFormat.KEY_DURATION)?format.getLong(MediaFormat.KEY_DURATION):0L;
                durationMs=(int)Math.max(0L,durUs/1000L);
                String mime=format.getString(MediaFormat.KEY_MIME);
                if(Build.VERSION.SDK_INT>=24)format.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT);
                codec=MediaCodec.createDecoderByType(mime);
                codec.configure(format,null,null,0);
                codec.start();

                sampleRate=format.containsKey(MediaFormat.KEY_SAMPLE_RATE)?format.getInteger(MediaFormat.KEY_SAMPLE_RATE):48000;
                channels=format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)?format.getInteger(MediaFormat.KEY_CHANNEL_COUNT):2;
                int pcmEncoding=AudioFormat.ENCODING_PCM_16BIT;
                trackOut=createAudioTrack(sampleRate,channels);
                audioTrack=trackOut;
                DetoxAudioSmartEngine.attachSession(context,trackOut.getAudioSessionId());
                trackOut.setVolume(gain);
                trackOut.play();

                int initialSeek;
                synchronized(seekLock){
                    initialSeek=pendingSeekMs;
                    pendingSeekMs=-1;
                }
                if(initialSeek>0&&durationMs>500&&initialSeek<durationMs-500){
                    extractor.seekTo((long)initialSeek*1000L,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                }else if(initialSeek>0){
                    positionMs=0;
                }

                handler.post(()->onTrackPrepared(this));

                MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
                boolean inputDone=false;
                boolean decodedSamplesThisPass=false;
                long writtenFrames=0L;
                byte[] pcmBytes=new byte[0];
                short[] pcmShorts=new short[0];
                long lastFlagCheckMs=0L;
                boolean doLevel=DetoxAudioSmartEngine.levelerEnabled(context);
                boolean doFade=DetoxAudioSmartEngine.crossfadeEnabled(context);

                while(!stopped&&!outputDone){
                    int seekTarget;
                    synchronized(seekLock){
                        seekTarget=pendingSeekMs;
                        if(seekTarget>=0)pendingSeekMs=-1;
                    }
                    if(seekTarget>=0){
                        extractor.seekTo((long)seekTarget*1000L,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                        codec.flush();
                        trackOut.pause();
                        trackOut.flush();
                        writtenFrames=trackOut.getPlaybackHeadPosition()&0xFFFFFFFFL;
                        trackOut.play();
                        inputDone=false;
                        decodedSamplesThisPass=false;
                    }
                    if(!inputDone){
                        int inIdx=codec.dequeueInputBuffer(10000);
                        if(inIdx>=0){
                            ByteBuffer inBuf=codec.getInputBuffer(inIdx);
                            int sampleSize=inBuf==null?-1:extractor.readSampleData(inBuf,0);
                            if(sampleSize<0){
                                codec.queueInputBuffer(inIdx,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone=true;
                            }else{
                                codec.queueInputBuffer(inIdx,0,sampleSize,extractor.getSampleTime(),0);
                                extractor.advance();
                            }
                        }
                    }
                    int outIdx=codec.dequeueOutputBuffer(info,10000);
                    if(outIdx==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                        MediaFormat outFmt=codec.getOutputFormat();
                        int newRate=outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)?outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE):sampleRate;
                        int newCh=outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)?outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT):channels;
                        if(outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING))pcmEncoding=outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING);
                        if(newRate!=sampleRate||newCh!=channels){
                            sampleRate=newRate;channels=newCh;
                            AudioTrack nextAt=createAudioTrack(sampleRate,channels);
                            if(stopped){try{nextAt.release();}catch(IllegalStateException ignored){}break;}
                            try{DetoxAudioSmartEngine.releaseSession(trackOut.getAudioSessionId());}catch(Exception ignored){}
                            try{trackOut.pause();trackOut.flush();trackOut.release();}catch(IllegalStateException ignored){}
                            trackOut=nextAt;
                            audioTrack=nextAt;
                            DetoxAudioSmartEngine.attachSession(context,nextAt.getAudioSessionId());
                            nextAt.setVolume(gain);nextAt.play();
                            writtenFrames=0L;
                        }
                    }else if(outIdx>=0){
                        if(info.size>0){
                            ByteBuffer outBuf=codec.getOutputBuffer(outIdx);
                            if(outBuf!=null){
                                decodedSamplesThisPass=true;
                                outBuf.position(info.offset);
                                outBuf.limit(info.offset+info.size);
                                int safeCh=Math.max(1,channels);
                                positionMs=(int)Math.max(0L,info.presentationTimeUs/1000L);
                                if(pcmEncoding==AudioFormat.ENCODING_PCM_FLOAT){
                                    int floats=info.size/4;
                                    if(pcmShorts.length<floats)pcmShorts=new short[floats];
                                    outBuf.order(ByteOrder.nativeOrder());
                                    for(int s=0;s<floats;s++){
                                        float f=outBuf.getFloat();
                                        pcmShorts[s]=(short)Math.max(-32767,Math.min(32767,Math.round(f*32767f)));
                                    }
                                    int wrote=writeShorts(trackOut,pcmShorts,floats);
                                    writtenFrames+=wrote/safeCh;
                                }else if(pcmEncoding==AudioFormat.ENCODING_PCM_8BIT){
                                    int samples=info.size;
                                    if(pcmShorts.length<samples)pcmShorts=new short[samples];
                                    for(int s=0;s<samples;s++){
                                        pcmShorts[s]=(short)(((outBuf.get()&0xFF)-128)<<8);
                                    }
                                    int wrote=writeShorts(trackOut,pcmShorts,samples);
                                    writtenFrames+=wrote/safeCh;
                                }else if(pcmEncoding==AudioFormat.ENCODING_PCM_24BIT_PACKED){
                                    int samples=info.size/3;
                                    if(pcmShorts.length<samples)pcmShorts=new short[samples];
                                    outBuf.order(ByteOrder.LITTLE_ENDIAN);
                                    for(int s=0;s<samples;s++){
                                        outBuf.get();
                                        int mid=outBuf.get()&0xFF;
                                        int hi=outBuf.get();
                                        pcmShorts[s]=(short)((hi<<8)|mid);
                                    }
                                    int wrote=writeShorts(trackOut,pcmShorts,samples);
                                    writtenFrames+=wrote/safeCh;
                                }else if(pcmEncoding==AudioFormat.ENCODING_PCM_32BIT){
                                    int samples=info.size/4;
                                    if(pcmShorts.length<samples)pcmShorts=new short[samples];
                                    outBuf.order(ByteOrder.LITTLE_ENDIAN);
                                    for(int s=0;s<samples;s++){
                                        pcmShorts[s]=(short)(outBuf.getInt()>>16);
                                    }
                                    int wrote=writeShorts(trackOut,pcmShorts,samples);
                                    writtenFrames+=wrote/safeCh;
                                }else{
                                    if(pcmBytes.length<info.size)pcmBytes=new byte[info.size];
                                    outBuf.get(pcmBytes,0,info.size);
                                    long nowFlagMs=SystemClock.elapsedRealtime();
                                    if(nowFlagMs-lastFlagCheckMs>=250L){
                                        lastFlagCheckMs=nowFlagMs;
                                        doLevel=DetoxAudioSmartEngine.levelerEnabled(context);
                                        doFade=DetoxAudioSmartEngine.crossfadeEnabled(context);
                                    }
                                    if(doLevel||doFade){
                                        float env=DetoxAudioSmartPolicy.transitionGain(positionMs,durationMs,doFade);
                                        double sumSq=0.0;
                                        int sampleCount=info.size/2;
                                        if(doLevel&&sampleCount>0){
                                            for(int idx=0;idx<info.size-1;idx+=2){
                                                short sv=(short)((pcmBytes[idx]&0xFF)|(pcmBytes[idx+1]<<8));
                                                double norm=sv/32768.0;
                                                sumSq+=norm*norm;
                                            }
                                            float rms=(float)Math.sqrt(sumSq/sampleCount);
                                            smartGain=DetoxAudioSmartPolicy.nextLevelerGain(rms,smartGain);
                                        }else smartGain=1f;
                                        float totalGain=smartGain*env;
                                        if(Math.abs(totalGain-1f)>0.02f){
                                            for(int idx=0;idx<info.size-1;idx+=2){
                                                short sv=(short)((pcmBytes[idx]&0xFF)|(pcmBytes[idx+1]<<8));
                                                int scaled=Math.round(sv*totalGain);
                                                if(scaled>32767)scaled=32767;
                                                else if(scaled<-32768)scaled=-32768;
                                                pcmBytes[idx]=(byte)(scaled&0xFF);
                                                pcmBytes[idx+1]=(byte)((scaled>>8)&0xFF);
                                            }
                                        }
                                    }
                                    int wrote=writeBytes(trackOut,pcmBytes,info.size);
                                    writtenFrames+=wrote/(2*safeCh);
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx,false);
                        if((info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0){
                            if(loop&&!stopped&&decodedSamplesThisPass){
                                decodedSamplesThisPass=false;
                                extractor.seekTo(0,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
                                codec.flush();
                                inputDone=false;
                            }else outputDone=true;
                        }
                    }
                }
                if(!stopped&&outputDone){
                    try{trackOut.stop();}catch(IllegalStateException ignored){}
                    long bytesPerSec=Math.max(1L,(long)sampleRate*Math.max(1,channels)*2L);
                    long drainWindowMs=Math.max(1500L,Math.min(4000L,(trackBufSizeBytes*1000L)/bytesPerSec+500L));
                    long drainDeadline=SystemClock.elapsedRealtime()+drainWindowMs;
                    while(!stopped&&SystemClock.elapsedRealtime()<drainDeadline){
                        try{
                            long played=trackOut.getPlaybackHeadPosition()&0xFFFFFFFFL;
                            if(played>=writtenFrames)break;
                            Thread.sleep(20);
                        }catch(InterruptedException|IllegalStateException ignored){
                            break;
                        }
                    }
                    if(!stopped)handler.post(()->onTrackEnded(this));
                }
            }catch(Exception failure){
                if(!stopped)handler.post(()->onTrackFailed(this,failure));
            }finally{
                audioTrack=null;
                if(trackOut!=null){
                    try{DetoxAudioSmartEngine.releaseSession(trackOut.getAudioSessionId());}catch(Exception ignored){}
                    try{
                        if(stopped||!outputDone){trackOut.pause();trackOut.flush();}
                        else{trackOut.stop();}
                    }catch(IllegalStateException ignored){}
                    try{trackOut.release();}catch(IllegalStateException ignored){}
                }
                if(codec!=null){
                    try{codec.stop();}catch(IllegalStateException ignored){}
                    try{codec.release();}catch(IllegalStateException ignored){}
                }
                try{extractor.release();}catch(RuntimeException ignored){}
            }
        }

        private int channelMaskForCount(int channels){
            switch(channels){
                case 1: return AudioFormat.CHANNEL_OUT_MONO;
                case 2: return AudioFormat.CHANNEL_OUT_STEREO;
                case 3: return AudioFormat.CHANNEL_OUT_STEREO|AudioFormat.CHANNEL_OUT_FRONT_CENTER;
                case 4: return AudioFormat.CHANNEL_OUT_QUAD;
                case 5: return AudioFormat.CHANNEL_OUT_QUAD|AudioFormat.CHANNEL_OUT_FRONT_CENTER;
                case 6: return AudioFormat.CHANNEL_OUT_5POINT1;
                case 7: return AudioFormat.CHANNEL_OUT_5POINT1|AudioFormat.CHANNEL_OUT_BACK_CENTER;
                case 8: return AudioFormat.CHANNEL_OUT_7POINT1_SURROUND;
                default: throw new IllegalStateException("Unsupported channel count: "+channels);
            }
        }

        private AudioTrack createAudioTrack(int sampleRate,int channels){
            int mask=channelMaskForCount(channels);
            int minBuf=AudioTrack.getMinBufferSize(sampleRate,mask,AudioFormat.ENCODING_PCM_16BIT);
            if(minBuf<=0)throw new IllegalStateException("Unsupported audio format: "+sampleRate+"Hz/"+channels+"ch");
            int bufSize=Math.max(minBuf*4,32768);
            trackBufSizeBytes=bufSize;
            AudioFormat af=new AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(mask)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build();
            AudioTrack at=new AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(af)
                    .setBufferSizeInBytes(bufSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            if(at.getState()!=AudioTrack.STATE_INITIALIZED){
                at.release();
                throw new IllegalStateException("AudioTrack failed to initialize");
            }
            return at;
        }
    }

    static final class TrackMeta {
        final String artist, album;
        final Bitmap artwork;
        final int accentColor;
        TrackMeta(String artist, String album, Bitmap artwork, int accentColor) {
            this.artist = artist; this.album = album;
            this.artwork = artwork; this.accentColor = accentColor;
        }
    }

    private static final class Track {
        final String title,uri;
        Track(String title,String uri){this.title=title;this.uri=uri;}
        String key(){return "uri:"+uri;}
        boolean matches(String saved){return saved!=null&&saved.equals(key());}
    }
}
