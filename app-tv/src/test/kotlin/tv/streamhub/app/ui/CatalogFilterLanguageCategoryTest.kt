package tv.streamhub.app.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamLanguageFilter
import tv.streamhub.core.domain.provider.CatalogFilterCapableProvider
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogFilterLanguageCategoryTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `extractTopCategories collapses Counter-Strike and Counter-Strike 2 into one chip`() {
        val streams = listOf(
            testStream(Platform.TWITCH, "t1", "Counter-Strike", 10_000, "en"),
            testStream(Platform.VK_VIDEO, "v1", "Counter-Strike 2", 4_000, "ru"),
            testStream(Platform.KICK, "k1", "Dota 2", 2_000, "ru"),
        )

        val categories = extractTopCategories(streams)
        assertEquals(listOf("Counter-Strike 2", "Dota 2"), categories)
        assertTrue(StreamCategoryMatcher.matches("Counter-Strike", "Counter-Strike 2"))
        assertTrue(StreamCategoryMatcher.matches("Общение", "Just Chatting"))
    }

    @Test
    fun `selecting language RU and game category fetches full stream list from providers`() = runTest {
        val fakeTwitch = FakeFilterableProvider(
            platform = Platform.TWITCH,
            allStreams = listOf(
                testStream(Platform.TWITCH, "global_en", "Just Chatting", 50_000, "en"),
                testStream(Platform.TWITCH, "single_cs", "Counter-Strike", 5_000, "ru"),
            ),
            ruStreams = listOf(
                testStream(Platform.TWITCH, "ru_top1", "Dota 2", 18_000, "ru"),
                testStream(Platform.TWITCH, "ru_top2", "Counter-Strike", 9_000, "ru"),
            ),
            categoryStreams = listOf(
                testStream(Platform.TWITCH, "cs_ru_1", "Counter-Strike", 15_000, "ru"),
                testStream(Platform.TWITCH, "cs_ru_2", "Counter-Strike", 12_000, "ru"),
                testStream(Platform.TWITCH, "cs_ru_3", "Counter-Strike", 8_000, "ru"),
                testStream(Platform.TWITCH, "cs_ru_4", "Counter-Strike", 4_000, "ru"),
            ),
        )
        val viewModel = StreamHubViewModel(
            favoritesRepository = StubFavoritesRepo(),
            settingsRepository = StubSettingsRepo(),
            providers = listOf(fakeTwitch),
        )
        val collector = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        assertEquals(StreamLanguageFilter.ALL, viewModel.uiState.value.selectedHomeLanguage)
        assertEquals(2, viewModel.uiState.value.liveStreams.size)

        viewModel.selectHomeLanguage(StreamLanguageFilter.RU)
        advanceUntilIdle()

        assertEquals(StreamLanguageFilter.RU, viewModel.uiState.value.selectedHomeLanguage)
        assertTrue(viewModel.uiState.value.liveStreams.all { it.language == "ru" })
        assertEquals(listOf("ru_top1", "ru_top2"), viewModel.uiState.value.liveStreams.map { it.channel.slug })

        viewModel.selectHomeCategory("Counter-Strike 2")
        advanceUntilIdle()

        val gameStreams = viewModel.uiState.value.liveStreams
        assertTrue("Expected 4+ streams for selected category, got ${gameStreams.size}", gameStreams.size >= 4)
        assertEquals("ru", fakeTwitch.lastCategoryLang)
        assertEquals("Counter-Strike 2", fakeTwitch.lastCategoryQuery)

        collector.cancel()
    }

    private fun testStream(
        platform: Platform,
        slug: String,
        category: String,
        viewers: Int,
        lang: String,
    ): StreamInfo = StreamInfo(
        channel = Channel(id = slug, platform = platform, slug = slug, displayName = slug, isLive = true),
        title = "$slug live",
        categoryName = category,
        viewerCount = viewers,
        language = lang,
    )

    private class FakeFilterableProvider(
        override val platform: Platform,
        private val allStreams: List<StreamInfo>,
        private val ruStreams: List<StreamInfo>,
        private val categoryStreams: List<StreamInfo>,
    ) : StreamPlatformProvider, CatalogFilterCapableProvider {
        var lastCategoryLang: String? = null
        var lastCategoryQuery: String? = null

        override suspend fun getTopStreams(limit: Int): Result<List<StreamInfo>> =
            Result.success(allStreams.take(limit))

        override suspend fun getFilteredStreams(
            limit: Int,
            language: String?,
            category: String?,
        ): Result<List<StreamInfo>> {
            if (!category.isNullOrBlank()) {
                lastCategoryLang = language
                lastCategoryQuery = category
                return Result.success(categoryStreams.take(limit))
            }
            return Result.success(if (language == "ru") ruStreams.take(limit) else allStreams.take(limit))
        }

        override suspend fun searchChannels(query: String, limit: Int): Result<List<Channel>> =
            Result.success(emptyList())

        override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> =
            Result.success(emptyList())

        override suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>> =
            Result.success(emptyList())

        override fun observeChat(channel: Channel): Flow<ChatMessage> = emptyFlow()
    }

    private class StubFavoritesRepo : FavoritesRepository {
        private val state = MutableStateFlow<List<FavoriteChannel>>(emptyList())
        override fun observeFavorites(): Flow<List<FavoriteChannel>> = state
        override suspend fun addFavorite(channel: FavoriteChannel) = Unit
        override suspend fun removeFavorite(platform: Platform, channelId: String) = Unit
        override suspend fun isFavorite(platform: Platform, channelId: String): Boolean = false
    }

    private class StubSettingsRepo : SettingsRepository {
        private val state = MutableStateFlow(AppSettings())
        override fun observeSettings(): Flow<AppSettings> = state
        override suspend fun setEmotePerformanceMode(mode: EmotePerformanceMode) = Unit
        override suspend fun setBufferProfile(profile: PlayerBufferProfile) = Unit
        override suspend fun setChatOverlayEnabled(enabled: Boolean) = Unit
        override suspend fun setChatDisplayMode(mode: ChatDisplayMode) = Unit
        override suspend fun setChatOverlayOpacity(opacity: Float) = Unit
        override suspend fun setChatFontScale(scale: Float) = Unit
        override suspend fun setShowStatsForNerds(enabled: Boolean) = Unit
        override suspend fun setAutoFrameRateEnabled(enabled: Boolean) = Unit
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
            state.value = transform(state.value)
        }
    }
}
