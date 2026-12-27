package com.rudra.radio.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import com.rudra.radio.ui.PlayerUiState
import com.rudra.radio.ui.theme.JakartaFamily
import com.rudra.radio.ui.theme.JetBrainsMonoFamily
import com.rudra.radio.ui.theme.OutfitFamily
import com.rudra.radio.ui.theme.RudraColors

@Composable
fun DiscoveryShelf(
    state: PlayerUiState,
    onSelectPreset: (String) -> Unit,
    onPlayItem: (AudioItem) -> Unit,
    onScanLocal: () -> Unit,
    onAddFolder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visibleItems = if (state.mode == PlayerMode.LOCAL && state.searchQuery.isNotBlank()) {
        val q = state.searchQuery.trim()
        state.items.filter { it.title.contains(q, true) || it.subtitle.contains(q, true) }
    } else {
        state.items
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.mode == PlayerMode.RADIO) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(horizontal = 2.dp),
            ) {
                items(state.presets, key = { it.id }) { preset ->
                    GlassPillButton(
                        label = preset.label,
                        selected = preset.id == state.activePreset && state.searchQuery.isBlank(),
                        onClick = { onSelectPreset(preset.id) },
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "${visibleItems.size} Tracks",
                    fontFamily = JetBrainsMonoFamily,
                    fontSize = 12.sp,
                    color = RudraColors.InkMuted,
                )
                Spacer(Modifier.weight(1f))
                GlassPillButton(
                    label = "Rescan Device",
                    icon = Icons.Rounded.LibraryMusic,
                    onClick = onScanLocal,
                )
                GlassPillButton(
                    label = "Add Music Folder",
                    icon = Icons.Rounded.CreateNewFolder,
                    selected = state.hasCustomFolder,
                    onClick = onAddFolder,
                )
            }
        }

        if (state.isLoadingList) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(172.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = if (state.mode == PlayerMode.RADIO) "Tuning stations…" else "Scanning local audio…",
                    fontFamily = OutfitFamily,
                    fontSize = 15.sp,
                    color = RudraColors.InkMuted,
                )
            }
        } else if (visibleItems.isEmpty()) {
            EmptyShelfCard(
                mode = state.mode,
                preset = state.activePreset,
                onScanLocal = onScanLocal,
                onAddFolder = onAddFolder,
                onBrowseIndia = { onSelectPreset("india") },
            )
        } else {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
            ) {
                items(visibleItems, key = { it.id }) { item ->
                    val isCurrent = state.currentItem?.id == item.id
                    val isFav = item.id in state.favoriteIds
                    MediaTileCard(
                        item = item,
                        isCurrent = isCurrent,
                        isPlaying = isCurrent && state.isPlaying,
                        isFavorite = isFav,
                        lowRamMode = state.lowRamMode,
                        onClick = { onPlayItem(item) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun MediaTileCard(
    item: AudioItem,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    lowRamMode: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Surface(
        onClick = onClick,
        modifier = Modifier.width(156.dp),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (isCurrent) RudraColors.CyanMintSoft else RudraColors.GlassSurface.copy(alpha = 0.70f),
            contentColor = RudraColors.Ink,
            focusedContainerColor = RudraColors.GlassFocusFill,
            focusedContentColor = Color.White,
        ),
        border = ClickableSurfaceDefaults.border(
            border = Border(
                BorderStroke(
                    width = if (isCurrent) 1.5.dp else 1.dp,
                    color = if (isCurrent) RudraColors.CyanMint else RudraColors.GlassHairline,
                ),
                shape = shape,
            ),
            focusedBorder = Border(BorderStroke(2.dp, RudraColors.CyanMint), shape = shape),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.045f, pressedScale = 0.97f),
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp)
                    .clip(RoundedCornerShape(12.dp)),
            ) {
                if (item.artworkUrl.isNullOrBlank()) {
                    FallbackArtworkImage(isLiveRadio = item.isLiveRadio, modifier = Modifier.fillMaxSize())
                } else {
                    SubcomposeAsyncImage(
                        model = item.artworkUrl,
                        contentDescription = item.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                        loading = { FallbackArtworkImage(isLiveRadio = item.isLiveRadio, modifier = Modifier.fillMaxSize()) },
                        error = { FallbackArtworkImage(isLiveRadio = item.isLiveRadio, modifier = Modifier.fillMaxSize()) },
                    )
                }

                if (isPlaying) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp)
                            .background(Color(0xB8040812), RoundedCornerShape(8.dp))
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        LiveEqBars(active = true, lowRamMode = lowRamMode, barHeight = 12.dp)
                    }
                }
                if (isFavorite) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = "Saved",
                        tint = RudraColors.AmberLive,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(15.dp),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.title,
                    fontFamily = JakartaFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = if (isCurrent) RudraColors.CyanMint else RudraColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (item.isLiveRadio && item.bitrateKbps > 0) "${item.country.ifBlank { item.codec }} · ${item.bitrateKbps}k"
                    else item.subtitle,
                    fontFamily = OutfitFamily,
                    fontSize = 11.sp,
                    color = RudraColors.InkDim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun EmptyShelfCard(
    mode: PlayerMode,
    preset: String,
    onScanLocal: () -> Unit,
    onAddFolder: () -> Unit,
    onBrowseIndia: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(140.dp)
            .background(RudraColors.GlassSurface.copy(alpha = 0.72f), RoundedCornerShape(20.dp))
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
            Text(
                text = when {
                    mode == PlayerMode.LOCAL -> "No local music loaded yet"
                    preset == "saved" -> "No saved stations yet"
                    preset == "recent" -> "No recently played stations"
                    else -> "No matching stations"
                },
                fontFamily = JakartaFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                color = RudraColors.Ink,
            )
            Text(
                text = if (mode == PlayerMode.LOCAL) {
                    "Grant audio permission to auto-scan, or choose any custom music folder."
                } else {
                    "Switch to India or try a live search to start listening."
                },
                fontFamily = OutfitFamily,
                fontSize = 13.sp,
                color = RudraColors.InkMuted,
            )
        }
        Spacer(Modifier.width(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (mode == PlayerMode.LOCAL) {
                GlassPillButton(label = "Scan Music", icon = Icons.Rounded.LibraryMusic, selected = true, onClick = onScanLocal)
                GlassPillButton(label = "Add Folder", icon = Icons.Rounded.CreateNewFolder, onClick = onAddFolder)
            } else {
                GlassPillButton(label = "Browse India", selected = true, onClick = onBrowseIndia)
            }
        }
    }
}
