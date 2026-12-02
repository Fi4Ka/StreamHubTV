package tv.streamhub.core.storage

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.storage.db.toDomain
import tv.streamhub.core.storage.db.toEntity

class FavoriteChannelMapperTest {

    @Test
    fun `round-trip mapping preserves all favorite channel fields`() {
        val original = FavoriteChannel(
            platform = Platform.KICK,
            channelId = "98765",
            slug = "demo_streamer",
            displayName = "Demo Streamer",
            avatarUrl = "https://example.com/avatar.png",
            addedAtEpochMs = 1_750_000_000_000L,
        )

        val restored = original.toEntity().toDomain()

        assertEquals(original, restored)
    }
}
