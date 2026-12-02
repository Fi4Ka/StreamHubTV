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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tv.streamhub.core.domain.model.AppSettings
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository

@OptIn(ExperimentalCoroutinesApi::class)
class StreamHubViewModelTest {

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
    fun `favorites and settings mutations update uiState reactively`() = runTest {
        val fakeFavorites = FakeFavoritesRepository()
        val fakeSettings = FakeSettingsRepository()
        val viewModel = StreamHubViewModel(
            favoritesRepository = fakeFavorites,
            settingsRepository = fakeSettings,
            providers = emptyList(),
        )

        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.addFavorite(
            FavoriteChannel(
                platform = Platform.VK_VIDEO,
                channelId = "streamer1",
                slug = "streamer1",
                displayName = "Streamer 1",
            ),
        )
        viewModel.cycleEmotePerformanceMode()
        viewModel.toggleChatOverlay()
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.favorites.size)
        assertEquals(EmotePerformanceMode.STATIC, viewModel.uiState.value.settings.emotePerformanceMode)
        assertFalse(viewModel.uiState.value.settings.chatOverlayEnabled)

        viewModel.removeFavorite(Platform.VK_VIDEO, "streamer1")
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.favorites.isEmpty())

        collectorJob.cancel()
    }

    @Test
    fun `catalog refresh, search, and playback resolution work end-to-end`() = runTest {
        val fakeProvider = FakeVkProvider()
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = FakeSettingsRepository(),
            providers = listOf(fakeProvider),
        )

        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.liveStreams.size)

        viewModel.performSearch("tarkov")
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.search.results.size)

        viewModel.openStream(viewModel.uiState.value.liveStreams.first())
        advanceUntilIdle()

        val playback = viewModel.uiState.value.activePlayback
        assertNotNull(playback)
        assertFalse(playback!!.isLoading)
        assertEquals(1, playback.sources.size)
        assertEquals(StreamProtocol.HLS, playback.sources.first().protocol)

        viewModel.closePlayer()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.activePlayback)

        collectorJob.cancel()
    }

    private class FakeVkProvider : StreamPlatformProvider {
        override val platform: Platform = Platform.VK_VIDEO

        private val sampleChannel = Channel(
            id = "rasty_airsoft",
            platform = Platform.VK_VIDEO,
            slug = "rasty_airsoft",
            displayName = "rasty_airsoft",
            isLive = true,
        )

        private val sampleStream = StreamInfo(
            channel = sampleChannel,
            title = "PVE Challenge",
            categoryName = "Escape from Tarkov",
            viewerCount = 72,
        )

        override suspend fun getTopStreams(limit: Int): Result<List<StreamInfo>> =
            Result.success(listOf(sampleStream))

        override suspend fun searchChannels(query: String, limit: Int): Result<List<Channel>> =
            Result.success(listOf(sampleChannel))

        override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> =
            Result.success(listOf(sampleStream).filter { it.channel.slug in channelIds })

        override suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>> =
            Result.success(
                listOf(
                    PlaybackSource(
                        url = "https://example.com/live.m3u8",
                        protocol = StreamProtocol.HLS,
                        qualityLabel = "Auto (HLS)",
                    ),
                ),
            )

        override fun observeChat(channel: Channel): Flow<ChatMessage> = emptyFlow()
    }

    private class FakeFavoritesRepository : FavoritesRepository {
        private val items = MutableStateFlow<List<FavoriteChannel>>(emptyList())

        override fun observeFavorites(): Flow<List<FavoriteChannel>> = items

        override suspend fun addFavorite(channel: FavoriteChannel) {
            items.value = items.value.filterNot { it.compositeKey == channel.compositeKey } + channel
        }

        override suspend fun removeFavorite(platform: Platform, channelId: String) {
            val key = "${platform.name}:$channelId"
            items.value = items.value.filterNot { it.compositeKey == key }
        }

        override suspend fun isFavorite(platform: Platform, channelId: String): Boolean {
            val key = "${platform.name}:$channelId"
            return items.value.any { it.compositeKey == key }
        }
    }

    private class FakeSettingsRepository : SettingsRepository {
        private val state = MutableStateFlow(AppSettings())

        override fun observeSettings(): Flow<AppSettings> = state

        override suspend fun setEmotePerformanceMode(mode: EmotePerformanceMode) {
            state.value = state.value.copy(emotePerformanceMode = mode)
        }

        override suspend fun setBufferProfile(profile: PlayerBufferProfile) {
            state.value = state.value.copy(bufferProfile = profile)
        }

        override suspend fun setChatOverlayEnabled(enabled: Boolean) {
            state.value = state.value.copy(chatOverlayEnabled = enabled)
        }

        override suspend fun setShowStatsForNerds(enabled: Boolean) {
            state.value = state.value.copy(showStatsForNerds = enabled)
        }
    }
}
