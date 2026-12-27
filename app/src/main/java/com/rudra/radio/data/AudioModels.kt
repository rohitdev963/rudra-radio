package com.rudra.radio.data

import androidx.compose.runtime.Immutable

enum class PlayerMode {
    RADIO,
    LOCAL,
}

enum class RepeatMode {
    OFF,
    ALL,
    ONE,
}

enum class EqPreset(val label: String, val gainsDb: IntArray) {
    FLAT("Flat", intArrayOf(0, 0, 0, 0, 0)),
    WARM_BASS("Warm Bass", intArrayOf(5, 3, 0, 1, 2)),
    VOCAL("Vocal", intArrayOf(-2, 1, 4, 3, 0)),
    STUDIO("Studio", intArrayOf(2, 1, 0, 2, 3)),
    NIGHT("Night", intArrayOf(-1, 2, 2, 0, -2)),
    BRIGHT("Bright", intArrayOf(-1, 0, 1, 3, 5)),
}

@Immutable
data class AudioItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val streamUrl: String,
    val artworkUrl: String? = null,
    val isLiveRadio: Boolean = false,
    val country: String = "",
    val tags: String = "",
    val codec: String = "",
    val bitrateKbps: Int = 0,
    val durationMs: Long = 0L,
    val album: String = "",
)

@Immutable
data class RadioPreset(
    val id: String,
    val label: String,
)

val DEFAULT_RADIO_PRESETS = listOf(
    RadioPreset("india", "India"),
    RadioPreset("saved", "Saved ★"),
    RadioPreset("recent", "Recent"),
    RadioPreset("lofi", "Lo-Fi"),
    RadioPreset("hindi", "Hindi"),
    RadioPreset("chill", "Chill"),
    RadioPreset("synthwave", "Synth"),
    RadioPreset("jazz", "Jazz"),
    RadioPreset("news", "News"),
)
