package com.rudra.radio.ui

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.rudra.radio.data.AudioItem
import com.rudra.radio.data.DEFAULT_RADIO_PRESETS
import com.rudra.radio.data.EqPreset
import com.rudra.radio.data.LocalMusicRepository
import com.rudra.radio.data.PlayerMode
import com.rudra.radio.data.RadioPreset
import com.rudra.radio.data.RadioRepository
import com.rudra.radio.data.RepeatMode
import com.rudra.radio.player.PlaybackService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlayerUiState(
    val mode: PlayerMode = PlayerMode.RADIO,
    val presets: List<RadioPreset> = DEFAULT_RADIO_PRESETS,
    val activePreset: String = "india",
    val items: List<AudioItem> = emptyList(),
    val queue: List<AudioItem> = emptyList(),
    val currentItem: AudioItem? = null,
    val liveTrackTitle: String? = null,
    val favoriteIds: Set<String> = emptySet(),
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isLoadingList: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val eqPreset: EqPreset = EqPreset.FLAT,
    val sleepPresetMinutes: Int = 0,
    val sleepMinutesLeft: Int = 0,
    val searchQuery: String = "",
    val hasAudioPermission: Boolean = false,
    val hasCustomFolder: Boolean = false,
    val errorMessage: String? = null,
    val lowRamMode: Boolean = false,
    val showQueueDrawer: Boolean = false,
    val showSearchDialog: Boolean = false,
    val showSettingsDialog: Boolean = false,
    val screenOffActive: Boolean = false,
)

class PlayerViewModel(application: Application) : AndroidViewModel(application) {
    private val radioRepo = RadioRepository(application)
    private val localRepo = LocalMusicRepository(application)

    private val _state = MutableStateFlow(
        PlayerUiState(
            hasAudioPermission = localRepo.hasAudioPermission(),
            hasCustomFolder = localRepo.savedFolderUri() != null,
            lowRamMode = detectLowRam(application),
        )
    )
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private var progressJob: Job? = null
    private var presetJob: Job? = null
    private var searchJob: Job? = null
    private var sleepDeadlineMs: Long = 0L

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _state.update { it.copy(isPlaying = isPlaying) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _state.update {
                it.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    durationMs = controller?.duration?.takeIf { d -> d > 0L } ?: it.durationMs,
                )
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val id = mediaItem?.mediaId ?: return
            val matched = _state.value.queue.firstOrNull { it.id == id }
                ?: _state.value.items.firstOrNull { it.id == id }
            if (matched != null) {
                _state.update {
                    it.copy(
                        currentItem = matched,
                        liveTrackTitle = null,
                        positionMs = 0L,
                        durationMs = matched.durationMs,
                        errorMessage = null,
                    )
                }
                if (matched.isLiveRadio) {
                    viewModelScope.launch { radioRepo.recordRecent(matched) }
                }
            }
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            val current = _state.value.currentItem ?: return
            if (!current.isLiveRadio) return
            val live = mediaMetadata.title?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != current.title }
            val artist = mediaMetadata.artist?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val combined = when {
                artist != null && live != null -> "$artist — $live"
                else -> live
            }
            if (combined != null) {
                _state.update { it.copy(liveTrackTitle = combined) }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            _state.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    errorMessage = "Playback interrupted · Try again or switch station",
                )
            }
        }
    }

    init {
        connectController()
        loadInitialData()
        startProgressTicker()
    }

    private fun connectController() {
        viewModelScope.launch {
            runCatching {
                val token = SessionToken(
                    getApplication(),
                    ComponentName(getApplication(), PlaybackService::class.java),
                )
                val mc = MediaController.Builder(getApplication(), token).buildAsync().await()
                controller = mc
                mc.addListener(playerListener)
                _state.update {
                    it.copy(
                        isPlaying = mc.isPlaying,
                        isBuffering = mc.playbackState == Player.STATE_BUFFERING,
                    )
                }
            }
        }
    }

    private fun loadInitialData() {
        viewModelScope.launch {
            val favs = radioRepo.loadFavorites()
            _state.update { it.copy(favoriteIds = favs.mapTo(HashSet()) { f -> f.id }) }
            selectRadioPreset("india")
        }
    }

    private fun startProgressTicker() {
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            while (isActive) {
                val mc = controller
                if (mc != null && _state.value.isPlaying) {
                    val pos = mc.currentPosition.coerceAtLeast(0L)
                    val dur = mc.duration.takeIf { it > 0L } ?: 0L
                    _state.update { it.copy(positionMs = pos, durationMs = dur) }
                }
                if (sleepDeadlineMs > 0L) {
                    val remMs = sleepDeadlineMs - System.currentTimeMillis()
                    if (remMs <= 0L) {
                        sleepDeadlineMs = 0L
                        controller?.pause()
                        _state.update { it.copy(sleepPresetMinutes = 0, sleepMinutesLeft = 0, isPlaying = false) }
                    } else {
                        val mins = ((remMs + 59_999L) / 60_000L).toInt()
                        if (mins != _state.value.sleepMinutesLeft) {
                            _state.update { it.copy(sleepMinutesLeft = mins) }
                        }
                    }
                }
                delay(if (_state.value.lowRamMode) 1000L else 500L)
            }
        }
    }

    fun switchMode(mode: PlayerMode) {
        if (_state.value.mode == mode) return
        presetJob?.cancel()
        searchJob?.cancel()
        _state.update { it.copy(mode = mode, errorMessage = null, searchQuery = "") }
        if (mode == PlayerMode.RADIO) {
            selectRadioPreset(_state.value.activePreset)
        } else {
            refreshLocalMusic()
        }
    }

    fun selectRadioPreset(presetId: String) {
        presetJob?.cancel()
        searchJob?.cancel()
        _state.update {
            it.copy(
                mode = PlayerMode.RADIO,
                activePreset = presetId,
                isLoadingList = true,
                errorMessage = null,
                searchQuery = "",
            )
        }
        presetJob = viewModelScope.launch {
            runCatching { radioRepo.fetchPreset(presetId) }
                .onSuccess { list ->
                    if (_state.value.mode != PlayerMode.RADIO || _state.value.activePreset != presetId) return@onSuccess
                    _state.update {
                        it.copy(
                            items = list,
                            isLoadingList = false,
                            errorMessage = if (list.isEmpty() && presetId !in setOf("saved", "recent")) {
                                "No stations returned right now"
                            } else null,
                        )
                    }
                }
                .onFailure {
                    if (_state.value.mode != PlayerMode.RADIO || _state.value.activePreset != presetId) return@onFailure
                    _state.update {
                        it.copy(
                            isLoadingList = false,
                            errorMessage = "Could not reach radio directory · Check internet",
                        )
                    }
                }
        }
    }

    fun refreshLocalMusic() {
        _state.update {
            it.copy(
                isLoadingList = true,
                hasAudioPermission = localRepo.hasAudioPermission(),
                hasCustomFolder = localRepo.savedFolderUri() != null,
                errorMessage = null,
            )
        }
        viewModelScope.launch {
            val tracks = localRepo.scanAll()
            _state.update { it.copy(items = tracks, isLoadingList = false) }
        }
    }

    fun audioPermissionName(): String = localRepo.audioPermission()

    fun onHostResumed() {
        val granted = localRepo.hasAudioPermission()
        val prev = _state.value.hasAudioPermission
        if (granted != prev) {
            _state.update { it.copy(hasAudioPermission = granted) }
            if (granted && _state.value.mode == PlayerMode.LOCAL) refreshLocalMusic()
        }
    }

    fun onPermissionResult(granted: Boolean) {
        _state.update { it.copy(hasAudioPermission = granted) }
        if (granted) refreshLocalMusic()
    }

    fun onMusicFolderPicked(uri: Uri?) {
        if (uri == null) return
        localRepo.saveFolderUri(uri)
        _state.update { it.copy(hasCustomFolder = true, mode = PlayerMode.LOCAL) }
        refreshLocalMusic()
    }

    fun updateSearchQuery(query: String) {
        _state.update { it.copy(searchQuery = query) }
        searchJob?.cancel()
        if (_state.value.mode == PlayerMode.LOCAL) return
        if (query.trim().length < 2) return
        searchJob = viewModelScope.launch {
            delay(380L)
            _state.update { it.copy(isLoadingList = true, errorMessage = null) }
            runCatching { radioRepo.search(query) }
                .onSuccess { found ->
                    _state.update { it.copy(items = found, isLoadingList = false) }
                }
                .onFailure {
                    _state.update { it.copy(isLoadingList = false, errorMessage = "Search failed · Retry") }
                }
        }
    }

    fun playItem(item: AudioItem, listContext: List<AudioItem> = _state.value.items) {
        if (item.isLiveRadio && !RadioRepository.isSafePublicHttpUrl(item.streamUrl)) {
            _state.update { it.copy(errorMessage = "Blocked unsafe or private stream URL") }
            return
        }
        val safeQueue = (if (listContext.isNotEmpty()) listContext else listOf(item))
            .filter { !it.isLiveRadio || RadioRepository.isSafePublicHttpUrl(it.streamUrl) }
        if (safeQueue.isEmpty()) return
        val startIndex = safeQueue.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
        val mc = controller
        _state.update {
            it.copy(
                currentItem = safeQueue[startIndex],
                queue = safeQueue,
                liveTrackTitle = null,
                isBuffering = true,
                errorMessage = null,
                positionMs = 0L,
                durationMs = safeQueue[startIndex].durationMs,
            )
        }
        if (safeQueue[startIndex].isLiveRadio) {
            viewModelScope.launch { radioRepo.recordRecent(safeQueue[startIndex]) }
        }
        if (mc == null) {
            _state.update { it.copy(isBuffering = false, errorMessage = "Audio engine starting… try again") }
            return
        }
        val mediaItems = safeQueue.map(::toMediaItem)
        mc.setMediaItems(mediaItems, startIndex, 0L)
        mc.shuffleModeEnabled = _state.value.shuffleEnabled
        mc.repeatMode = toMedia3Repeat(_state.value.repeatMode)
        mc.prepare()
        mc.play()
    }

    fun togglePlayPause() {
        val mc = controller ?: return
        if (mc.isPlaying) {
            mc.pause()
        } else {
            if (mc.currentMediaItem == null && _state.value.items.isNotEmpty()) {
                playItem(_state.value.items.first())
                return
            }
            if (mc.playbackState == Player.STATE_ENDED) {
                mc.seekTo(0L)
            }
            if (mc.playbackState == Player.STATE_IDLE) {
                mc.prepare()
            }
            mc.play()
        }
    }

    fun skipNext() {
        val mc = controller ?: return
        if (mc.hasNextMediaItem()) mc.seekToNextMediaItem()
    }

    fun skipPrevious() {
        val mc = controller ?: return
        if (mc.currentPosition > 4000L && _state.value.currentItem?.isLiveRadio != true) {
            mc.seekTo(0L)
        } else if (mc.hasPreviousMediaItem()) {
            mc.seekToPreviousMediaItem()
        }
    }

    fun seekBy(deltaMs: Long) {
        val mc = controller ?: return
        val dur = mc.duration.takeIf { it > 0L } ?: return
        val target = (mc.currentPosition + deltaMs).coerceIn(0L, dur)
        mc.seekTo(target)
        _state.update { it.copy(positionMs = target) }
    }

    fun seekTo(positionMs: Long) {
        val mc = controller ?: return
        val dur = mc.duration.takeIf { it > 0L } ?: return
        val target = positionMs.coerceIn(0L, dur)
        mc.seekTo(target)
        _state.update { it.copy(positionMs = target) }
    }

    fun toggleFavorite(item: AudioItem? = _state.value.currentItem) {
        if (item == null || !item.isLiveRadio) return
        viewModelScope.launch {
            val updated = radioRepo.toggleFavorite(item)
            _state.update { st ->
                val newIds = updated.mapTo(HashSet()) { it.id }
                val newItems = if (st.mode == PlayerMode.RADIO && st.activePreset == "saved") updated else st.items
                st.copy(favoriteIds = newIds, items = newItems)
            }
        }
    }

    fun toggleShuffle() {
        val next = !_state.value.shuffleEnabled
        controller?.shuffleModeEnabled = next
        _state.update { it.copy(shuffleEnabled = next) }
    }

    fun cycleRepeat() {
        val next = when (_state.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        controller?.repeatMode = toMedia3Repeat(next)
        _state.update { it.copy(repeatMode = next) }
    }

    fun selectEqPreset(preset: EqPreset) {
        PlaybackService.applyEqPreset(preset)
        _state.update { it.copy(eqPreset = preset) }
    }

    fun setSleepTimer(minutes: Int) {
        if (minutes <= 0) {
            sleepDeadlineMs = 0L
            _state.update { it.copy(sleepPresetMinutes = 0, sleepMinutesLeft = 0) }
            return
        }
        sleepDeadlineMs = System.currentTimeMillis() + minutes * 60_000L
        _state.update { it.copy(sleepPresetMinutes = minutes, sleepMinutesLeft = minutes) }
    }

    fun removeFromQueue(index: Int) {
        val mc = controller ?: return
        val currentQueue = _state.value.queue.toMutableList()
        if (index !in currentQueue.indices || index >= mc.mediaItemCount) return
        val removed = currentQueue.removeAt(index)
        val wasCurrent = removed.id == _state.value.currentItem?.id
        mc.removeMediaItem(index)
        _state.update { st ->
            val nextCurrent = if (wasCurrent) {
                currentQueue.getOrNull(mc.currentMediaItemIndex)
            } else st.currentItem
            st.copy(
                queue = currentQueue,
                currentItem = nextCurrent,
                positionMs = if (wasCurrent) 0L else st.positionMs,
            )
        }
    }

    fun setQueueDrawerVisible(visible: Boolean) = _state.update { it.copy(showQueueDrawer = visible) }
    fun setSearchVisible(visible: Boolean) = _state.update { it.copy(showSearchDialog = visible) }
    fun setSettingsVisible(visible: Boolean) = _state.update { it.copy(showSettingsDialog = visible) }
    fun setScreenOff(active: Boolean) = _state.update { it.copy(screenOffActive = active) }
    fun clearError() = _state.update { it.copy(errorMessage = null) }

    override fun onCleared() {
        progressJob?.cancel()
        presetJob?.cancel()
        searchJob?.cancel()
        controller?.removeListener(playerListener)
        controller?.release()
        controller = null
        super.onCleared()
    }

    private fun toMediaItem(item: AudioItem): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(item.title)
            .setArtist(item.subtitle)
            .setAlbumTitle(item.album.ifEmpty { if (item.isLiveRadio) "Rudra Radio" else "Local Music" })
            .setArtworkUri(item.artworkUrl?.let { runCatching { Uri.parse(it) }.getOrNull() })
            .build()
        return MediaItem.Builder()
            .setMediaId(item.id)
            .setUri(item.streamUrl)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun toMedia3Repeat(mode: RepeatMode): Int = when (mode) {
        RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        RepeatMode.ONE -> Player.REPEAT_MODE_ONE
    }

    private fun detectLowRam(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
        if (Build.VERSION.SDK_INT >= 19 && am.isLowRamDevice) return true
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.totalMem > 0L && mi.totalMem <= 1700L * 1024L * 1024L
    }
}
