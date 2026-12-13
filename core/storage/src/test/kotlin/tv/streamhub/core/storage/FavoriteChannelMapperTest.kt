package tv.streamhub.core.storage

import org.junit.Assert.assertEquals
import org.junit.Test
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
}
