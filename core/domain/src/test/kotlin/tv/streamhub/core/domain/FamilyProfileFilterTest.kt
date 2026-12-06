package tv.streamhub.core.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.BuiltInFamilyProfiles
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.FamilyProfileFilter
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamInfo

class FamilyProfileFilterTest {

    @Test
    fun `kids profile blocks gambling, slots, and 18+ streams while allowing family games`() {
        val kids = BuiltInFamilyProfiles.KIDS
        val defaultProfile = BuiltInFamilyProfiles.DEFAULT

        val slots = sample("Slots", "Крутим слоты 100k")
        val depTitle = sample("Counter-Strike 2", "Spirit vs G2 | 100.000$ ДЕП")
        val matureTitle = sample("Just Chatting", "Вечерний алкострим 18+")
        val minecraft = sample("Minecraft", "Строим замок с подписчиками")

        assertFalse(FamilyProfileFilter.isStreamAllowed(slots, kids))
        assertFalse(FamilyProfileFilter.isStreamAllowed(depTitle, kids))
        assertFalse(FamilyProfileFilter.isStreamAllowed(matureTitle, kids))
        assertTrue(FamilyProfileFilter.isStreamAllowed(minecraft, kids))
        assertTrue(kids.hideChat)

        assertTrue(FamilyProfileFilter.isStreamAllowed(slots, defaultProfile))
        assertTrue(FamilyProfileFilter.isStreamAllowed(depTitle, defaultProfile))
    }

    private fun sample(category: String, title: String): StreamInfo = StreamInfo(
        channel = Channel(id = "ch1", platform = Platform.KICK, slug = "ch1", displayName = "ch1", isLive = true),
        title = title,
        categoryName = category,
        viewerCount = 1_000,
    )
}
