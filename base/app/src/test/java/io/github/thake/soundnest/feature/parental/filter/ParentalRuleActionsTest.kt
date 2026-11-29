/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.thake.soundnest.feature.parental.filter

import io.github.thake.soundnest.feature.parental.settings.ParentalPolicy
import io.github.thake.soundnest.feature.parental.ui.ParentBlockTarget
import io.github.thake.soundnest.feature.parental.ui.ParentRuleKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParentalRuleActionsTest {

    @Test
    fun `isBlocked and isPicked inspect matching policy sets per kind`() {
        val policy = ParentalPolicy(
            blockedTrackIds = setOf("trk1"),
            allowedArtistIds = setOf("art1"),
            blockedAlbumIds = setOf("alb1"),
            allowedPlaylistIds = setOf("pl1"),
        )
        assertTrue(ParentalRuleActions.isBlocked(ParentBlockTarget(ParentRuleKind.TRACK, "spotify:track:trk1", "T"), policy))
        assertFalse(ParentalRuleActions.isPicked(ParentBlockTarget(ParentRuleKind.TRACK, "spotify:track:trk1", "T"), policy))
        assertTrue(ParentalRuleActions.isPicked(ParentBlockTarget(ParentRuleKind.ARTIST, "art1", "A"), policy))
        assertTrue(ParentalRuleActions.isBlocked(ParentBlockTarget(ParentRuleKind.ALBUM, "alb1", "Al"), policy))
        assertTrue(ParentalRuleActions.isPicked(ParentBlockTarget(ParentRuleKind.PLAYLIST, "pl1", "P"), policy))
    }

    @Test
    fun `kindNoun maps every rule kind`() {
        assertEquals("Song", ParentalRuleActions.kindNoun(ParentRuleKind.TRACK))
        assertEquals("Podcast Show", ParentalRuleActions.kindNoun(ParentRuleKind.SHOW))
    }
}
