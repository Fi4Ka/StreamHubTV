package tv.streamhub.core.domain

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.streamhub.core.domain.model.BuiltInFamilyProfiles
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.FamilyProfile
import tv.streamhub.core.domain.model.FamilyProfileFilter
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamInfo

class FamilyProfileFilterTest {

    @Test
    fun `kids profile blocks gambling, slots, and 18+ categories while allowing family games`() {
        val kids = BuiltInFamilyProfiles.KIDS
        val defaultProfile = BuiltInFamilyProfiles.DEFAULT

        val blockedSamples = listOf(
            sample("Slots", "Крутим слоты 100k"),
            sample("Casino", "Вечерний стрим"),
            sample("Poker", "Турнир"),
            sample("Gambling", "Бонусы"),
            sample("Pools, Hot Tubs, and Beaches", "Летний бассейн"),
            sample("Counter-Strike 2", "Spirit vs G2"),
            sample("CS2", "Premier 25k ELO"),
            sample("Grand Theft Auto V", "RP сервер"),
            sample("GTA", "Прохождение"),
            sample("PUBG: BATTLEGROUNDS", "Топ 1 сквады"),
            sample("Escape from Tarkov", "Рейды на Лабу"),
            sample("Rust", "Выживание с нуля"),
            sample("Call of Duty: Warzone", "Катки"),
            sample("Just Chatting", "Общаемся с чатом"),
            sample("Общение", "Смотрим видео"),
            sample("IRL", "Прогулка по городу"),
            sample("Minecraft", "Стрим | 100.000$ ДЕП"),
        )
        blockedSamples.forEach { stream ->
            assertFalse(
                "Expected blocked in kids profile: ${stream.categoryName} / ${stream.title}",
                FamilyProfileFilter.isStreamAllowed(stream, kids),
            )
            assertTrue(FamilyProfileFilter.isStreamAllowed(stream, defaultProfile))
        }

        // Legacy persisted kids profile from v1.2.6 (with empty blockedCategories list) still blocks 18+ categories
        val legacyPersistedKids = FamilyProfile(
            id = BuiltInFamilyProfiles.KIDS_ID,
            name = "Детский",
            badge = "🧒",
            isKidSafe = true,
            hideChat = true,
            blockedCategories = emptyList(),
        )
        assertFalse(FamilyProfileFilter.isCategoryAllowed("Grand Theft Auto V", legacyPersistedKids))
        assertFalse(FamilyProfileFilter.isCategoryAllowed("PUBG: Battlegrounds", legacyPersistedKids))
        assertFalse(FamilyProfileFilter.isCategoryAllowed("Just Chatting", legacyPersistedKids))

        // Safe family games (including substrings like "irl" in "Swirl" or "rust" in "Trusty") pass cleanly
        val allowedKidsSamples = listOf(
            sample("Minecraft", "Строим замок с подписчиками"),
            sample("EA Sports FC 25", "Лига Чемпионов финал"),
            sample("Rocket League", "Турнир 3х3"),
            sample("Super Swirl Adventure", "Детский платформер"),
            sample("Trusty Racers", "Гонки на машинках"),
        )
        allowedKidsSamples.forEach { stream ->
            assertTrue(
                "Expected allowed in kids profile: ${stream.categoryName}",
                FamilyProfileFilter.isStreamAllowed(stream, kids),
            )
        }
        assertTrue(kids.hideChat)
    }

    private fun sample(category: String, title: String): StreamInfo = StreamInfo(
        channel = Channel(id = "ch1", platform = Platform.KICK, slug = "ch1", displayName = "ch1", isLive = true),
        title = title,
        categoryName = category,
        viewerCount = 1_000,
    )
}
