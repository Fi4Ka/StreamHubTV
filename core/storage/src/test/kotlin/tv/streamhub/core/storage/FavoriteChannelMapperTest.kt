package tv.streamhub.core.storage

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.storage.db.toDomain
import tv.streamhub.core.storage.db.toEntity

class FavoriteChannelMapperTest {

    @Test
    fun `round-trip mapping preserves canonical id and externalUserId`() {
        val original = FavoriteChannel(
            platform = Platform.TWITCH,
            channelId = "demo_streamer",
            slug = "demo_streamer",
            displayName = "Demo Streamer",
            avatarUrl = "https://example.com/avatar.png",
            addedAtEpochMs = 1_750_000_000_000L,
            externalUserId = "71092938",
        )

        val entity = original.toEntity()
        val restored = entity.toDomain()

        assertEquals("TWITCH:demo_streamer", entity.compositeKey)
        assertEquals(original, restored)
        assertEquals("71092938", restored.externalUserId)
    }

    @Test
    fun `recent search queries encoding preserves order, pipes, and deduplicates case-insensitively`() {
        val input = listOf(
            "  stray228 ",
            "Counter-Strike | Major",
            "STRAY228",
            "",
            "recrent\ntest",
        )
        val encoded = DataStoreSettingsRepository.encodeRecentSearchQueries(input)
        val decoded = DataStoreSettingsRepository.decodeRecentSearchQueries(encoded)
        assertEquals(listOf("stray228", "Counter-Strike | Major", "recrent test"), decoded)
    }

    @Test
    fun `LOW_RAM_THRESHOLD_BYTES keeps 2GB 4K TV sticks on BALANCED while classifying 1 to 1_5GB as low RAM`() {
        assertEquals(1_650_000_000L, DataStoreSettingsRepository.LOW_RAM_THRESHOLD_BYTES)

        // 2 GB 4K TV sticks (Xiaomi TV Stick 4K / Mi Box S / SberBox 4K report ~1.85..1.95 GB totalMem)
        assertFalse(
            DataStoreSettingsRepository.isLowRamDevice(
                activityManagerLowRamFlag = false,
                totalMemBytes = 1_900_000_000L,
            ),
        )

        // Real 1 GB / 1.5 GB set-top boxes or explicit ActivityManager.isLowRamDevice
        assertTrue(
            DataStoreSettingsRepository.isLowRamDevice(
                activityManagerLowRamFlag = false,
                totalMemBytes = 1_450_000_000L,
            ),
        )
        assertTrue(
            DataStoreSettingsRepository.isLowRamDevice(
                activityManagerLowRamFlag = true,
                totalMemBytes = 1_950_000_000L,
            ),
        )
    }

    @Test
    fun `DataStoreSettingsRepository persists pipOnHomeEnabled, floatingChatAutoFade, and pinnedFavoriteKeys`() {
        val defaults = DataStoreSettingsRepository.mapPreferencesToSettings(emptyPreferences())
        assertTrue(defaults.pipOnHomeEnabled)
        assertTrue(defaults.floatingChatAutoFade)
        assertEquals(emptySet<String>(), defaults.pinnedFavoriteKeys)

        val updated = defaults.copy(
            chatDisplayMode = ChatDisplayMode.FLOATING_OUTLINED,
            pipOnHomeEnabled = false,
            floatingChatAutoFade = false,
            pinnedFavoriteKeys = linkedSetOf("TWITCH:shroud", "KICK:xqc", "VK_VIDEO:stray228"),
        )
        val prefs = mutablePreferencesOf()
        DataStoreSettingsRepository.writeSettingsToPreferences(prefs, updated)
        val restored = DataStoreSettingsRepository.mapPreferencesToSettings(prefs)

        assertEquals(ChatDisplayMode.FLOATING_OUTLINED, restored.chatDisplayMode)
        assertTrue(restored.chatOverlayEnabled)
        assertFalse(restored.pipOnHomeEnabled)
        assertFalse(restored.floatingChatAutoFade)
        assertEquals(setOf("TWITCH:shroud", "KICK:xqc", "VK_VIDEO:stray228"), restored.pinnedFavoriteKeys)
    }
}
