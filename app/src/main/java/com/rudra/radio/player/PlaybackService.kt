package com.rudra.radio.player

import android.media.audiofx.Equalizer
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.rudra.radio.data.EqPreset

/**
 * Background audio playback service powered by Media3 ExoPlayer + MediaSession.
 * Supports HLS/ICY live radio streams, local audio files, remote media keys,
 * and hardware 5-band Equalizer presets when supported by the TV audio HAL.
 */
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private var player: ExoPlayer? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        val exoPlayer = ExoPlayer.Builder(this)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        exoPlayer.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                attachEqualizer(audioSessionId)
            }
        })

        player = exoPlayer
        mediaSession = MediaSession.Builder(this, exoPlayer).build()
        attachEqualizer(exoPlayer.audioSessionId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        val activePlayer = player
        if (activePlayer == null || !activePlayer.playWhenReady || activePlayer.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        releaseEqualizer()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        player = null
        super.onDestroy()
    }

    companion object {
        private val eqLock = Any()
        private var equalizer: Equalizer? = null
        private var attachedSessionId: Int = C.AUDIO_SESSION_ID_UNSET
        private var currentPreset: EqPreset = EqPreset.FLAT

        fun applyEqPreset(preset: EqPreset) {
            synchronized(eqLock) {
                currentPreset = preset
                val eq = equalizer ?: return
                runCatching {
                    val bands = eq.numberOfBands.toInt()
                    if (bands <= 0) return
                    val range = eq.bandLevelRange
                    val minMb = range.getOrNull(0)?.toInt() ?: -1500
                    val maxMb = range.getOrNull(1)?.toInt() ?: 1500
                    eq.enabled = preset != EqPreset.FLAT
                    for (band in 0 until bands) {
                        val srcIdx = ((band.toFloat() / bands) * preset.gainsDb.size)
                            .toInt()
                            .coerceIn(0, preset.gainsDb.lastIndex)
                        val targetMb = (preset.gainsDb[srcIdx] * 100).coerceIn(minMb, maxMb)
                        eq.setBandLevel(band.toShort(), targetMb.toShort())
                    }
                }
            }
        }

        private fun attachEqualizer(sessionId: Int) {
            synchronized(eqLock) {
                if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == attachedSessionId) return
                releaseEqualizer()
                runCatching {
                    equalizer = Equalizer(0, sessionId).also {
                        attachedSessionId = sessionId
                        it.enabled = currentPreset != EqPreset.FLAT
                    }
                    applyEqPreset(currentPreset)
                }
            }
        }

        private fun releaseEqualizer() {
            synchronized(eqLock) {
                runCatching { equalizer?.release() }
                equalizer = null
                attachedSessionId = C.AUDIO_SESSION_ID_UNSET
            }
        }
    }
}
