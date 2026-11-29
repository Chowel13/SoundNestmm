/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.feature.parental.ui

import androidx.compose.ui.res.stringResource

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import io.github.thake.soundnest.R
import io.github.thake.soundnest.core.catalog.Api
import io.github.thake.soundnest.core.model.HomeItem
import io.github.thake.soundnest.core.model.LibraryEntry
import io.github.thake.soundnest.core.model.SearchResults
import io.github.thake.soundnest.core.model.SongsModel
import io.github.thake.soundnest.core.playback.SongPlayer
import io.github.thake.soundnest.core.ui.classic.AppMuted
import io.github.thake.soundnest.core.ui.classic.AppText
import io.github.thake.soundnest.core.ui.classic.tone
import io.github.thake.soundnest.core.ui.immersive.sheets.ImmersiveSheet
import io.github.thake.soundnest.core.ui.immersive.sheets.ImmersiveSheetDivider
import io.github.thake.soundnest.core.ui.immersive.sheets.ImmersiveSheetHeader
import io.github.thake.soundnest.core.ui.immersive.sheets.ImmersiveSheetRow
import io.github.thake.soundnest.core.ui.look.LookSheet
import io.github.thake.soundnest.core.ui.navigation.isImmersive
import io.github.thake.soundnest.feature.parental.filter.ParentalFilterEngine
import io.github.thake.soundnest.feature.parental.security.ParentSecurityManager
import io.github.thake.soundnest.feature.parental.settings.ParentalPolicy
import io.github.thake.soundnest.feature.parental.settings.ParentalPolicyStore
import io.github.thake.soundnest.feature.parental.settings.rememberParentalPolicy
import io.github.thake.soundnest.feature.radio.settings.RadioSettings
import io.github.thake.soundnest.feature.recap.settings.RecentItem
import io.github.thake.soundnest.feature.recap.settings.toSong

enum class ParentRuleKind {
    TRACK,
    EPISODE,
    ARTIST,
    PLAYLIST,
    ALBUM,
    SHOW,
}

data class ParentBlockTarget(
    val kind: ParentRuleKind,
    val id: String,
    val title: String,
    val subtitle: String = "",
    val coverUri: String = "",
) {
    val normalizedId: String
        get() = ParentalPolicyStore.normalizeSpotifyId(id.removePrefix(Api.SHOW_PREFIX).removePrefix("episode:"))
}

val ParentBlockRed = Color(0xFFFF6B6B)
private val ParentBlockSoftText = Color(0xFFFF8A8A)
private val ParentBlockFill = Color(0x24FF6B6B)
private val ParentBlockBorder = Color(0x66FF6B6B)

val ParentPickGreen = Color(0xFF1ED760)
private val ParentPickSoftText = Color(0xFF5CE68A)
private val ParentPickFill = Color(0x241ED760)
private val ParentPickBorder = Color(0x661ED760)

/**
 * Reactive Composable helper that updates immediately whenever Parent Mode unlocks, extends, or locks.
 */
@Composable
fun rememberAdminUnlocked(): Boolean {
    val context = LocalContext.current
    val tick by ParentSecurityManager.sessionTick.collectAsState()
    return remember(tick, context) { ParentSecurityManager.isAdminUnlocked(context) }
}

object ParentBlockActions {

    fun kindNoun(context: Context, kind: ParentRuleKind): String = when (kind) {
        ParentRuleKind.TRACK -> context.getString(R.string.parent_noun_song)
        ParentRuleKind.EPISODE -> context.getString(R.string.parent_noun_episode)
        ParentRuleKind.ARTIST -> context.getString(R.string.parent_noun_artist)
        ParentRuleKind.PLAYLIST -> context.getString(R.string.parent_noun_playlist)
        ParentRuleKind.ALBUM -> context.getString(R.string.parent_noun_album)
        ParentRuleKind.SHOW -> context.getString(R.string.parent_noun_podcast_show)
    }

    fun kindNoun(kind: ParentRuleKind): String =
        io.github.thake.soundnest.feature.parental.filter.ParentalRuleActions.kindNoun(kind)

    fun isBlocked(target: ParentBlockTarget, policy: ParentalPolicy): Boolean =
        io.github.thake.soundnest.feature.parental.filter.ParentalRuleActions.isBlocked(target, policy)

    fun isPicked(target: ParentBlockTarget, policy: ParentalPolicy): Boolean =
        io.github.thake.soundnest.feature.parental.filter.ParentalRuleActions.isPicked(target, policy)

    fun actionLabel(context: Context, target: ParentBlockTarget, blocked: Boolean, includeTitle: Boolean = false): String {
        val noun = kindNoun(context, target.kind)
        val suffix = if (includeTitle && target.title.isNotBlank()) " (${target.title})" else ""
        return if (blocked) context.getString(R.string.parent_action_unblock_item, "$noun$suffix")
        else context.getString(R.string.parent_action_block_item, "$noun$suffix")
    }

    fun actionLabel(target: ParentBlockTarget, blocked: Boolean, includeTitle: Boolean = false): String {
        val noun = kindNoun(target.kind)
        val suffix = if (includeTitle && target.title.isNotBlank()) " (${target.title})" else ""
        return if (blocked) "Unblock $noun$suffix" else "Block $noun$suffix"
    }

    fun pickActionLabel(context: Context, target: ParentBlockTarget, picked: Boolean, includeTitle: Boolean = false): String {
        val noun = kindNoun(context, target.kind)
        val suffix = if (includeTitle && target.title.isNotBlank()) " (${target.title})" else ""
        return if (picked) context.getString(R.string.parent_action_unpick_item, "$noun$suffix")
        else context.getString(R.string.parent_action_pick_item, "$noun$suffix")
    }

    fun pickActionLabel(target: ParentBlockTarget, picked: Boolean, includeTitle: Boolean = false): String {
        val noun = kindNoun(target.kind)
        val suffix = if (includeTitle && target.title.isNotBlank()) " (${target.title})" else ""
        return if (picked) "Unpick $noun$suffix" else "Pick $noun$suffix"
    }

    fun togglePick(context: Context, target: ParentBlockTarget, showToast: Boolean = true): Boolean {
        val policy = ParentalPolicyStore.current(context)
        val currentlyPicked = isPicked(target, policy)
        return if (currentlyPicked) {
            unpick(context, target, showToast)
            false
        } else {
            pick(context, target, showToast)
            true
        }
    }

    fun pick(context: Context, target: ParentBlockTarget, showToast: Boolean = true) {
        val norm = target.normalizedId
        if (norm.isEmpty()) return
        val title = target.title.takeIf { it.isNotBlank() }
        val subtitle = target.subtitle.takeIf { it.isNotBlank() }
        when (target.kind) {
            ParentRuleKind.TRACK, ParentRuleKind.EPISODE ->
                ParentalPolicyStore.allowTrack(context, norm, title = title, subtitle = subtitle)
            ParentRuleKind.ARTIST ->
                ParentalPolicyStore.allowArtist(context, norm, title = title, subtitle = subtitle)
            ParentRuleKind.PLAYLIST ->
                ParentalPolicyStore.allowPlaylist(context, norm, title = title, subtitle = subtitle)
            ParentRuleKind.ALBUM ->
                ParentalPolicyStore.allowAlbum(context, norm, title = title, subtitle = subtitle)
            ParentRuleKind.SHOW ->
                ParentalPolicyStore.allowShow(context, norm, title = title, subtitle = subtitle)
        }
        runCatching { SongPlayer.enforceParentalPolicyNow() }
        if (showToast) {
            val label = target.title.ifBlank { kindNoun(context, target.kind) }
            Toast.makeText(context, context.getString(R.string.parent_toast_picked, kindNoun(context, target.kind).lowercase(), label), Toast.LENGTH_SHORT).show()
        }
    }

    fun unpick(context: Context, target: ParentBlockTarget, showToast: Boolean = true) {
        val norm = target.normalizedId
        if (norm.isEmpty()) return
        when (target.kind) {
            ParentRuleKind.TRACK, ParentRuleKind.EPISODE -> ParentalPolicyStore.clearTrackRule(context, norm)
            ParentRuleKind.ARTIST -> ParentalPolicyStore.clearArtistRule(context, norm)
            ParentRuleKind.PLAYLIST -> ParentalPolicyStore.clearPlaylistRule(context, norm)
            ParentRuleKind.ALBUM -> ParentalPolicyStore.clearAlbumRule(context, norm)
            ParentRuleKind.SHOW -> ParentalPolicyStore.clearShowRule(context, norm)
        }
        runCatching { SongPlayer.enforceParentalPolicyNow() }
        if (showToast) {
            val label = target.title.ifBlank { kindNoun(context, target.kind) }
            Toast.makeText(context, context.getString(R.string.parent_toast_unpicked, kindNoun(context, target.kind).lowercase(), label), Toast.LENGTH_SHORT).show()
        }
    }

    fun toggleBlock(context: Context, target: ParentBlockTarget, showToast: Boolean = true): Boolean {
        val policy = ParentalPolicyStore.current(context)
        val currentlyBlocked = isBlocked(target, policy)
        return if (currentlyBlocked) {
            unblock(context, target, showToast)
            false
        } else {
            block(context, target, showToast)
            true
        }
    }

    fun block(context: Context, target: ParentBlockTarget, showToast: Boolean = true) {
        val norm = target.normalizedId
        if (norm.isEmpty()) return
        val title = target.title.takeIf { it.isNotBlank() }
        val subtitle = target.subtitle.takeIf { it.isNotBlank() }
        when (target.kind) {
            ParentRuleKind.TRACK, ParentRuleKind.EPISODE ->
                ParentalPolicyStore.blockTrack(context, norm, title = title, subtitle = subtitle)
            ParentRuleKind.ARTIST ->
                ParentalPolicyStore.blockArtist(context, norm, title = title, subtitle = subtitle)
            ParentRuleKind.PLAYLIST ->
                ParentalPolicyStore.blockPlaylist(context, norm, title = title, subtitle = subtitle)
            ParentRuleKind.ALBUM ->
                ParentalPolicyStore.blockAlbum(context, norm, title = title, subtitle = subtitle)
            ParentRuleKind.SHOW ->
                ParentalPolicyStore.blockShow(context, norm, title = title, subtitle = subtitle)
        }
        runCatching { SongPlayer.enforceParentalPolicyNow() }
        if (showToast) {
            val label = target.title.ifBlank { kindNoun(context, target.kind) }
            Toast.makeText(context, context.getString(R.string.parent_toast_blocked, kindNoun(context, target.kind).lowercase(), label), Toast.LENGTH_SHORT).show()
        }
    }

    fun unblock(context: Context, target: ParentBlockTarget, showToast: Boolean = true) {
        val norm = target.normalizedId
        if (norm.isEmpty()) return
        when (target.kind) {
            ParentRuleKind.TRACK, ParentRuleKind.EPISODE -> ParentalPolicyStore.clearTrackRule(context, norm)
            ParentRuleKind.ARTIST -> ParentalPolicyStore.clearArtistRule(context, norm)
            ParentRuleKind.PLAYLIST -> ParentalPolicyStore.clearPlaylistRule(context, norm)
            ParentRuleKind.ALBUM -> ParentalPolicyStore.clearAlbumRule(context, norm)
            ParentRuleKind.SHOW -> ParentalPolicyStore.clearShowRule(context, norm)
        }
        runCatching { SongPlayer.enforceParentalPolicyNow() }
        if (showToast) {
            val label = target.title.ifBlank { kindNoun(context, target.kind) }
            Toast.makeText(context, context.getString(R.string.parent_toast_unblocked, kindNoun(context, target.kind).lowercase(), label), Toast.LENGTH_SHORT).show()
        }
    }

    /** Extracts one [ParentBlockTarget] per artist ID on [song], pairing names from `song.singer` when possible. */
    fun artistTargetsForSong(song: SongsModel): List<ParentBlockTarget> =
        io.github.thake.soundnest.feature.parental.filter.ParentalRuleActions.artistTargetsForSong(song)

    /**
     * Builds the ordered list of blockable targets for a song or episode options sheet:
     * - Episodes: `[Block Episode, Block Podcast Show]`
     * - Music tracks: `[Block Song, Block Artist (<Name>)..., Block Album (<Title>)]`
     */
    fun targetsForSong(song: SongsModel): List<ParentBlockTarget> =
        io.github.thake.soundnest.feature.parental.filter.ParentalRuleActions.targetsForSong(song)

    fun targetForHomeItem(item: HomeItem): ParentBlockTarget? =
        io.github.thake.soundnest.feature.parental.filter.ParentalRuleActions.targetForHomeItem(item)

    fun targetForLibraryEntry(entry: LibraryEntry): ParentBlockTarget? =
        io.github.thake.soundnest.feature.parental.filter.ParentalRuleActions.targetForLibraryEntry(entry)

    /** Re-filters cached [SearchResults] against the latest [policy] so newly blocked items vanish immediately. */
    fun filterSearchResults(results: SearchResults, policy: ParentalPolicy): SearchResults =
        io.github.thake.soundnest.feature.parental.filter.ParentalRuleActions.filterSearchResults(results, policy)

    /** Returns whether [entry] remains visible in Your Library under [policy]. */
    fun isLibraryEntryAllowed(entry: LibraryEntry, policy: ParentalPolicy): Boolean =
        io.github.thake.soundnest.feature.parental.filter.ParentalRuleActions.isLibraryEntryAllowed(entry, policy)

    /** Returns whether a saved [RecentItem] remains allowed under [policy]. */
    fun isRecentItemAllowed(
        item: RecentItem,
        policy: ParentalPolicy,
    ): Boolean = io.github.thake.soundnest.feature.parental.filter.ParentalRuleActions.isRecentItemAllowed(item, policy)
}

/**
 * Compact 1-tap inline pills (Pick + Block) shown on Playlist, Album, Artist, and Show detail headers
 * while Parent Mode is unlocked. Both flip in-place so accidental taps can be undone immediately
 * without leaving the page.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ParentInlineBlockPill(
    target: ParentBlockTarget,
    modifier: Modifier = Modifier,
) {
    if (!rememberAdminUnlocked()) return
    if (target.normalizedId.isEmpty()) return

    val context = LocalContext.current
    val policy = rememberParentalPolicy()
    val picked = ParentBlockActions.isPicked(target, policy)
    val blocked = ParentBlockActions.isBlocked(target, policy)
    val noun = ParentBlockActions.kindNoun(context, target.kind)
    val immersive = isImmersive()

    val pickBg = if (picked) ParentPickGreen else ParentPickFill
    val pickBorder = if (picked) ParentPickGreen else ParentPickBorder
    val pickFg = if (picked) Color.Black else ParentPickSoftText
    val pickLabel = if (picked) stringResource(R.string.parent_quick_picked_tap_remove) else stringResource(R.string.parent_quick_pick_noun, noun)

    val blockBg = if (blocked) ParentBlockRed else ParentBlockFill
    val blockBorder = if (blocked) ParentBlockRed else ParentBlockBorder
    val blockFg = if (blocked) Color.Black else ParentBlockSoftText
    val blockLabel = if (blocked) stringResource(R.string.parent_quick_blocked_tap_unblock) else stringResource(R.string.parent_quick_block_noun, noun)

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(pickBg)
                .border(1.dp, pickBorder, RoundedCornerShape(50))
                .clickable { ParentBlockActions.togglePick(context, target) }
                .padding(horizontal = 14.dp, vertical = 7.dp)
                .testTag("parent_inline_pick_${target.kind.name.lowercase()}"),
        ) {
            Icon(
                imageVector = when {
                    picked -> Icons.Rounded.Star
                    immersive -> Icons.Rounded.StarOutline
                    else -> Icons.Outlined.StarOutline
                },
                contentDescription = null,
                tint = pickFg,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = pickLabel,
                color = pickFg,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(blockBg)
                .border(1.dp, blockBorder, RoundedCornerShape(50))
                .clickable { ParentBlockActions.toggleBlock(context, target) }
                .padding(horizontal = 14.dp, vertical = 7.dp)
                .testTag("parent_inline_block_${target.kind.name.lowercase()}"),
        ) {
            Icon(
                imageVector = if (immersive) Icons.Rounded.Block else Icons.Outlined.Block,
                contentDescription = null,
                tint = blockFg,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = blockLabel,
                color = blockFg,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Compact multi-target Pick + Block rows for Song and Episode options sheets (Classic + Immersive).
 * Each target gets one row with its kind/name on the left and side-by-side Pick / Block pills on
 * the right that toggle in-place.
 */
@Composable
fun ParentRuleTargetsSection(
    targets: List<ParentBlockTarget>,
    modifier: Modifier = Modifier,
) {
    if (targets.isEmpty()) return
    val context = LocalContext.current
    val policy = rememberParentalPolicy()
    val immersive = isImmersive()

    Column(
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        targets.forEach { target ->
            val picked = ParentBlockActions.isPicked(target, policy)
            val blocked = ParentBlockActions.isBlocked(target, policy)
            val noun = ParentBlockActions.kindNoun(context, target.kind)
            val includeTitle = target.kind != ParentRuleKind.TRACK && target.kind != ParentRuleKind.EPISODE
            val subtitle = if (includeTitle && target.title.isNotBlank()) target.title else ""

            val pickBg = if (picked) ParentPickGreen else ParentPickFill
            val pickBorder = if (picked) ParentPickGreen else ParentPickBorder
            val pickFg = if (picked) Color.Black else ParentPickSoftText

            val blockBg = if (blocked) ParentBlockRed else ParentBlockFill
            val blockBorder = if (blocked) ParentBlockRed else ParentBlockBorder
            val blockFg = if (blocked) Color.Black else ParentBlockSoftText

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = noun,
                        color = AppText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            color = AppMuted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(pickBg)
                        .border(1.dp, pickBorder, RoundedCornerShape(50))
                        .clickable { ParentBlockActions.togglePick(context, target) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("parent_sheet_pick_${target.kind.name.lowercase()}"),
                ) {
                    Icon(
                        imageVector = when {
                            picked -> Icons.Rounded.Star
                            immersive -> Icons.Rounded.StarOutline
                            else -> Icons.Outlined.StarOutline
                        },
                        contentDescription = null,
                        tint = pickFg,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(if (picked) R.string.parent_compact_picked else R.string.parent_compact_pick),
                        color = pickFg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(blockBg)
                        .border(1.dp, blockBorder, RoundedCornerShape(50))
                        .clickable { ParentBlockActions.toggleBlock(context, target) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("parent_sheet_block_${target.kind.name.lowercase()}"),
                ) {
                    Icon(
                        imageVector = if (immersive) Icons.Rounded.Block else Icons.Outlined.Block,
                        contentDescription = null,
                        tint = blockFg,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(if (blocked) R.string.parent_compact_blocked else R.string.parent_compact_block),
                        color = blockFg,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Lightweight, look-aware (`Classic` + `Immersive`) bottom sheet for picking or blocking a Playlist,
 * Album, Artist, or Podcast Show directly from cards and search/library rows without needing Spotify URIs.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun ParentQuickBlockSheet(
    target: ParentBlockTarget,
    extraTargets: List<ParentBlockTarget> = emptyList(),
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val policy = rememberParentalPolicy()
    val allTargets = remember(target, extraTargets) {
        (listOf(target) + extraTargets).filter { it.normalizedId.isNotEmpty() }
    }
    if (allTargets.isEmpty()) {
        onDismiss()
        return
    }
    val roundCover = target.kind == ParentRuleKind.ARTIST
    val headerSubtitle = target.subtitle.ifBlank { ParentBlockActions.kindNoun(context, target.kind) }

    if (isImmersive()) {
        ImmersiveSheet(
            onDismiss = onDismiss,
            imageUrl = target.coverUri.ifBlank { null },
        ) {
            ImmersiveSheetHeader(
                title = target.title,
                subtitle = headerSubtitle,
                coverUrl = target.coverUri.ifBlank { null },
                round = roundCover,
            )
            ImmersiveSheetDivider(Modifier.padding(vertical = 4.dp))
            allTargets.forEachIndexed { index, item ->
                val picked = ParentBlockActions.isPicked(item, policy)
                val blocked = ParentBlockActions.isBlocked(item, policy)
                val includeName = index > 0 || allTargets.size > 1
                ImmersiveSheetRow(
                    icon = if (picked) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                    label = ParentBlockActions.pickActionLabel(context, item, picked, includeTitle = includeName),
                    tint = ParentPickGreen,
                    modifier = Modifier.testTag("parent_sheet_pick_${item.kind.name.lowercase()}"),
                ) {
                    ParentBlockActions.togglePick(context, item)
                    onDismiss()
                }
                ImmersiveSheetRow(
                    icon = if (blocked) Icons.Rounded.CheckCircle else Icons.Rounded.Block,
                    label = ParentBlockActions.actionLabel(context, item, blocked, includeTitle = includeName),
                    tint = ParentBlockRed,
                    modifier = Modifier.testTag("parent_sheet_block_${item.kind.name.lowercase()}"),
                ) {
                    ParentBlockActions.toggleBlock(context, item)
                    onDismiss()
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    } else {
        LookSheet(
            onDismissRequest = onDismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = tone(0xFF282828),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    if (target.coverUri.isNotBlank()) {
                        GlideImage(
                            model = target.coverUri,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            loading = placeholder(R.drawable.placeholder),
                            failure = placeholder(R.drawable.placeholder),
                            modifier = Modifier
                                .size(48.dp)
                                .clip(if (roundCover) CircleShape else RoundedCornerShape(6.dp)),
                        )
                        Spacer(Modifier.width(14.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = target.title,
                            color = AppText,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (headerSubtitle.isNotBlank()) {
                            Text(
                                text = headerSubtitle,
                                color = AppMuted,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                HorizontalDivider(color = tone(0xFF3E3E3E), thickness = 0.5.dp, modifier = Modifier.padding(vertical = 4.dp))
                allTargets.forEachIndexed { index, item ->
                    val picked = ParentBlockActions.isPicked(item, policy)
                    val blocked = ParentBlockActions.isBlocked(item, policy)
                    val includeName = index > 0 || allTargets.size > 1
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("parent_sheet_pick_${item.kind.name.lowercase()}")
                            .clickable {
                                ParentBlockActions.togglePick(context, item)
                                onDismiss()
                            }
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    ) {
                        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (picked) Icons.Rounded.Star else Icons.Outlined.StarOutline,
                                contentDescription = null,
                                tint = ParentPickGreen,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(Modifier.width(16.dp))
                        Text(
                            text = ParentBlockActions.pickActionLabel(context, item, picked, includeTitle = includeName),
                            color = ParentPickGreen,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("parent_sheet_block_${item.kind.name.lowercase()}")
                            .clickable {
                                ParentBlockActions.toggleBlock(context, item)
                                onDismiss()
                            }
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                    ) {
                        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (blocked) Icons.Outlined.CheckCircle else Icons.Outlined.Block,
                                contentDescription = null,
                                tint = ParentBlockRed,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(Modifier.width(16.dp))
                        Text(
                            text = ParentBlockActions.actionLabel(context, item, blocked, includeTitle = includeName),
                            color = ParentBlockRed,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
