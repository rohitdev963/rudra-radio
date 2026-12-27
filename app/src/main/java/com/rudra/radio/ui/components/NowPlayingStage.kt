package com.rudra.radio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil.compose.SubcomposeAsyncImage
import com.rudra.radio.data.AudioItem
import com.rudra.radio.data.PlayerMode
import com.rudra.radio.data.RepeatMode
import com.rudra.radio.ui.PlayerUiState
import com.rudra.radio.ui.theme.JakartaFamily
import com.rudra.radio.ui.theme.JetBrainsMonoFamily
import com.rudra.radio.ui.theme.OutfitFamily
import com.rudra.radio.ui.theme.RudraColors

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun NowPlayingStage(
    state: PlayerUiState,
    onPlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val item: AudioItem? = state.currentItem
    val isLive = item?.isLiveRadio ?: (state.mode == PlayerMode.RADIO)
    val isFav = item != null && item.id in state.favoriteIds
    val title = item?.title ?: if (state.mode == PlayerMode.RADIO) "Pick a live station" else "Your Hi-Fi library"
    val subtitle = when {
        state.isBuffering -> "Buffering stream…"
        !state.liveTrackTitle.isNullOrBlank() -> state.liveTrackTitle
        item != null -> item.subtitle
        state.mode == PlayerMode.RADIO -> "Stream world radio in crisp clarity"
        else -> "Scan local audio or add a music folder below"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        RudraColors.GlassSurface.copy(alpha = 0.72f),
                        Color(0x99080E1A),
                    )
                ),
                RoundedCornerShape(26.dp),
            )
            .border(1.dp, RudraColors.GlassHairline, RoundedCornerShape(26.dp))
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        // Large hero artwork card
        Box(
            modifier = Modifier
                .size(196.dp)
                .clip(RoundedCornerShape(22.dp))
                .border(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            Color.White.copy(alpha = 0.24f),
                            if (isLive) RudraColors.CyanMint.copy(alpha = 0.40f) else RudraColors.SkyAccent.copy(alpha = 0.40f),
                        )
                    ),
                    shape = RoundedCornerShape(22.dp),
                ),
        ) {
            if (item?.artworkUrl.isNullOrBlank()) {
                FallbackArtworkImage(isLiveRadio = isLive, modifier = Modifier.fillMaxSize())
            } else {
                SubcomposeAsyncImage(
                    model = item?.artworkUrl,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    loading = { FallbackArtworkImage(isLiveRadio = isLive, modifier = Modifier.fillMaxSize()) },
                    error = { FallbackArtworkImage(isLiveRadio = isLive, modifier = Modifier.fillMaxSize()) },
                )
            }
        }

        // Metadata + EQ + Progress + Controls
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Status pills row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isLive) {
                    Row(
                        modifier = Modifier
                            .background(RudraColors.AmberSoft, RoundedCornerShape(999.dp))
                            .border(1.dp, RudraColors.AmberLive.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .background(RudraColors.AmberLive, CircleShape),
                        )
                        Text(
                            text = "LIVE",
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 11.sp,
                            color = RudraColors.AmberLive,
                        )
                    }
                }

                val specText = buildString {
                    if (item != null && item.codec.isNotBlank()) append(item.codec)
                    if (item != null && item.bitrateKbps > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("${item.bitrateKbps}k")
                    }
                }
                if (specText.isNotEmpty()) {
                    Text(
                        text = specText,
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        color = RudraColors.InkMuted,
                        modifier = Modifier
                            .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }

                if (state.sleepMinutesLeft > 0) {
                    Row(
                        modifier = Modifier
                            .background(RudraColors.CyanMintSoft, RoundedCornerShape(999.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bedtime,
                            contentDescription = null,
                            tint = RudraColors.CyanMint,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = "${state.sleepMinutesLeft}m",
                            fontFamily = JetBrainsMonoFamily,
                            fontSize = 11.sp,
                            color = RudraColors.CyanMint,
                        )
                    }
                }

                Spacer(Modifier.weight(1f))

                LiveEqBars(
                    active = state.isPlaying && !state.isBuffering,
                    lowRamMode = state.lowRamMode,
                    color = if (isLive) RudraColors.CyanMint else RudraColors.SkyAccent,
                    barHeight = 18.dp,
                )
            }

            // Title & subtitle
            Text(
                text = title,
                fontFamily = JakartaFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 30.sp,
                lineHeight = 35.sp,
                letterSpacing = (-0.025).em,
                color = RudraColors.Ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                fontFamily = OutfitFamily,
                fontSize = 15.sp,
                color = if (!state.liveTrackTitle.isNullOrBlank()) RudraColors.CyanMint else RudraColors.InkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            // Progress rail (clean live bar for radio, elapsed/total for local audio)
            Spacer(Modifier.height(2.dp))
            val fraction = if (!isLive && state.durationMs > 0L) {
                (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
            } else if (state.isPlaying && isLive) {
                1f
            } else {
                0f
            }
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(14.dp)
                        .pointerInput(isLive, state.durationMs) {
                            if (!isLive && state.durationMs > 0L) {
                                detectTapGestures { offset ->
                                    val ratio = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    onSeekTo((ratio * state.durationMs).toLong())
                                }
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.14f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(5.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        if (isLive) listOf(RudraColors.CyanMint, RudraColors.AmberLive)
                                        else listOf(RudraColors.SkyAccent, RudraColors.CyanMint)
                                    )
                                ),
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (isLive) (if (state.isPlaying) "ON AIR" else "READY") else formatDuration(state.positionMs),
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        color = RudraColors.InkDim,
                    )
                    Text(
                        text = if (isLive) "LIVE STREAM" else formatDuration(state.durationMs),
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 11.sp,
                        color = RudraColors.InkDim,
                    )
                }
            }

            // Glass transport controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                GlassPillButton(label = "Previous", icon = Icons.Rounded.SkipPrevious, onClick = onPrev, iconOnly = true)
                if (!isLive) {
                    GlassPillButton(
                        label = "Back 10s",
                        icon = Icons.Rounded.Replay10,
                        onClick = { onSeekBy(-10_000L) },
                        iconOnly = true,
                    )
                }

                // Hero Play/Pause capsule
                val playShape = RoundedCornerShape(999.dp)
                Surface(
                    onClick = onPlayPause,
                    shape = ClickableSurfaceDefaults.shape(playShape),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = RudraColors.CyanMint,
                        contentColor = Color(0xFF04151C),
                        focusedContainerColor = Color.White,
                        focusedContentColor = Color(0xFF04151C),
                    ),
                    border = ClickableSurfaceDefaults.border(
                        focusedBorder = Border(BorderStroke(2.dp, RudraColors.CyanMint), shape = playShape),
                    ),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f, pressedScale = 0.96f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "Pause" else "Play",
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = if (state.isPlaying) "Pause" else "Play",
                            fontFamily = JakartaFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                    }
                }

                if (!isLive) {
                    GlassPillButton(
                        label = "Forward 10s",
                        icon = Icons.Rounded.Forward10,
                        onClick = { onSeekBy(10_000L) },
                        iconOnly = true,
                    )
                }
                GlassPillButton(label = "Next", icon = Icons.Rounded.SkipNext, onClick = onNext, iconOnly = true)

                Spacer(Modifier.width(4.dp))

                if (isLive && item != null) {
                    GlassPillButton(
                        label = if (isFav) "Saved" else "Save",
                        icon = if (isFav) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        selected = isFav,
                        accent = RudraColors.AmberLive,
                        onClick = onToggleFavorite,
                        iconOnly = true,
                    )
                }
                GlassPillButton(
                    label = "Shuffle",
                    icon = Icons.Rounded.Shuffle,
                    selected = state.shuffleEnabled,
                    onClick = onToggleShuffle,
                    iconOnly = true,
                )
                GlassPillButton(
                    label = "Repeat",
                    icon = if (state.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    selected = state.repeatMode != RepeatMode.OFF,
                    onClick = onCycleRepeat,
                    iconOnly = true,
                )

                Spacer(Modifier.weight(1f))

                GlassPillButton(
                    label = if (state.eqPreset.label == "Flat") "EQ" else state.eqPreset.label,
                    icon = Icons.Rounded.GraphicEq,
                    selected = state.eqPreset.label != "Flat" || state.sleepMinutesLeft > 0,
                    onClick = onOpenSettings,
                )
                GlassPillButton(
                    label = "Queue · ${state.queue.size}",
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    onClick = onOpenQueue,
                )
            }
        }
    }
}
