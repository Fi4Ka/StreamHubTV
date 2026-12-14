package tv.streamhub.app.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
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
import tv.streamhub.core.domain.model.CategoryInfo
import tv.streamhub.core.domain.model.CategoryPage
import tv.streamhub.core.domain.model.Channel
import tv.streamhub.core.domain.model.ChatDisplayMode
import tv.streamhub.core.domain.model.ChatMessage
import tv.streamhub.core.domain.model.DnsOverHttpsMode
import tv.streamhub.core.domain.model.Emote
import tv.streamhub.core.domain.model.EmotePerformanceMode
import tv.streamhub.core.domain.model.FavoriteChannel
import tv.streamhub.core.domain.model.HomeSortMode
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.PlaybackSource
import tv.streamhub.core.domain.model.PlayerBufferProfile
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamPage
import tv.streamhub.core.domain.model.StreamProtocol
import tv.streamhub.core.domain.model.VodInfo
import tv.streamhub.core.domain.provider.CatalogBrowseCapableProvider
import tv.streamhub.core.domain.provider.StreamPlatformProvider
import tv.streamhub.core.domain.repository.FavoritesRepository
import tv.streamhub.core.domain.repository.SettingsRepository
import tv.streamhub.core.emotes.ChatToken
import tv.streamhub.core.emotes.EmoteRegistry
import tv.streamhub.feature.companion.CompanionServerState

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

    @Test
    fun `cycleChatDisplayMode cycles OVERLAY to FLOATING_OUTLINED to SIDEBAR to HIDDEN and back`() = runTest {
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = FakeSettingsRepository(),
            providers = emptyList(),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        assertEquals(ChatDisplayMode.OVERLAY, viewModel.uiState.value.settings.chatDisplayMode)

        viewModel.cycleChatDisplayMode()
        advanceUntilIdle()
        assertEquals(ChatDisplayMode.FLOATING_OUTLINED, viewModel.uiState.value.settings.chatDisplayMode)

        viewModel.cycleChatDisplayMode()
        advanceUntilIdle()
        assertEquals(ChatDisplayMode.SIDEBAR, viewModel.uiState.value.settings.chatDisplayMode)

        viewModel.cycleChatDisplayMode()
        advanceUntilIdle()
        assertEquals(ChatDisplayMode.HIDDEN, viewModel.uiState.value.settings.chatDisplayMode)

        viewModel.cycleChatDisplayMode()
        advanceUntilIdle()
        assertEquals(ChatDisplayMode.OVERLAY, viewModel.uiState.value.settings.chatDisplayMode)

        collectorJob.cancel()
    }

    @Test
    fun `live chat collects messages up to 150 cap and cancels on closePlayer`() = runTest {
        val chatFlow = MutableSharedFlow<ChatMessage>()
        val fakeProvider = FakeVkProvider(chatFlowOverride = chatFlow)
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = FakeSettingsRepository(),
            providers = listOf(fakeProvider),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.openStream(viewModel.uiState.value.liveStreams.first())
        advanceUntilIdle()
        assertEquals(1, chatFlow.subscriptionCount.value)

        repeat(160) { index ->
            chatFlow.emit(
                ChatMessage(
                    id = "msg-$index",
                    platform = Platform.VK_VIDEO,
                    channelId = "rasty_airsoft",
                    authorName = "user$index",
                    text = "hello $index",
                    timestampEpochMs = index.toLong(),
                ),
            )
        }
        advanceUntilIdle()

        val messages = viewModel.activeChatMessages.value
        assertEquals(StreamHubViewModel.MAX_CHAT_MESSAGES, messages.size)
        assertEquals("msg-10", messages.first().id)
        assertEquals("msg-159", messages.last().id)

        viewModel.closePlayer()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.activePlayback)
        assertTrue(viewModel.activeChatMessages.value.isEmpty())
        assertEquals(0, chatFlow.subscriptionCount.value)

        collectorJob.cancel()
    }

    @Test
    fun `companion default state is stopped and toggle is safe without controller`() = runTest {
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = FakeSettingsRepository(),
            providers = emptyList(),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        assertEquals(CompanionServerState(), viewModel.uiState.value.companion)
        assertFalse(viewModel.uiState.value.companion.isRunning)

        viewModel.toggleCompanionServer()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.companion.isRunning)

        collectorJob.cancel()
    }

    @Test
    fun `openChannel passes full Channel with externalUserId to emoteRegistry`() = runTest {
        val fakeRegistry = RecordingEmoteRegistry()
        val fakeProvider = FakeVkProvider()
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = FakeSettingsRepository(),
            providers = listOf(fakeProvider),
            emoteRegistry = fakeRegistry,
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        val channel = Channel(
            id = "rasty_airsoft",
            platform = Platform.VK_VIDEO,
            slug = "rasty_airsoft",
            displayName = "rasty_airsoft",
            isLive = true,
            externalUserId = "987654",
        )
        viewModel.openChannel(channel)
        advanceUntilIdle()

        assertEquals(listOf(channel), fakeRegistry.loadedChannels)
        collectorJob.cancel()
    }

    @Test
    fun `refreshCatalog runs providers in parallel, interleaves round-robin, and filters by platform`() = runTest {
        val vkProvider = DelayedMultiStreamProvider(
            platform = Platform.VK_VIDEO,
            delayMs = 200L,
            streams = listOf(
                sampleStream(Platform.VK_VIDEO, "vk1", 100),
                sampleStream(Platform.VK_VIDEO, "vk2", 50),
            ),
        )
        val twitchProvider = DelayedMultiStreamProvider(
            platform = Platform.TWITCH,
            delayMs = 200L,
            streams = listOf(
                sampleStream(Platform.TWITCH, "tw1", 50_000),
                sampleStream(Platform.TWITCH, "tw2", 20_000),
            ),
        )
        val kickProvider = DelayedMultiStreamProvider(
            platform = Platform.KICK,
            delayMs = 200L,
            streams = listOf(
                sampleStream(Platform.KICK, "kk1", 10_000),
            ),
        )

        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = FakeSettingsRepository(),
            providers = listOf(vkProvider, twitchProvider, kickProvider),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        // Sequential would take >= 600ms; parallel finishes around 200ms.
        assertTrue("Expected parallel refresh < 400ms, was $currentTime", currentTime < 400L)

        // Round-robin across VK, TWITCH, KICK: vk1, tw1, kk1, vk2, tw2
        assertEquals(
            listOf("vk1", "tw1", "kk1", "vk2", "tw2"),
            viewModel.uiState.value.liveStreams.map { it.channel.id },
        )

        viewModel.selectHomePlatform(Platform.TWITCH)
        advanceUntilIdle()
        assertEquals(Platform.TWITCH, viewModel.uiState.value.selectedHomePlatform)
        assertEquals(
            listOf("tw1", "tw2"),
            viewModel.uiState.value.liveStreams.map { it.channel.id },
        )

        viewModel.selectHomePlatform(null)
        advanceUntilIdle()
        assertEquals(5, viewModel.uiState.value.liveStreams.size)

        collectorJob.cancel()
    }

    @Test
    fun `chat messages are batched in 150ms flush windows`() = runTest {
        val chatFlow = MutableSharedFlow<ChatMessage>()
        val fakeProvider = FakeVkProvider(chatFlowOverride = chatFlow)
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = FakeSettingsRepository(),
            providers = listOf(fakeProvider),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.openStream(viewModel.uiState.value.liveStreams.first())
        advanceUntilIdle()

        val observedBatchCounts = mutableListOf<Int>()
        val playbackWatchJob = backgroundScope.launch {
            var lastSize = 0
            viewModel.activeChatMessages.collect { messages ->
                val size = messages.size
                if (size != lastSize && size > 0) {
                    observedBatchCounts += size
                    lastSize = size
                }
            }
        }

        repeat(20) { index ->
            chatFlow.emit(
                ChatMessage(
                    id = "burst-$index",
                    platform = Platform.VK_VIDEO,
                    channelId = "rasty_airsoft",
                    authorName = "user$index",
                    text = "msg $index",
                    timestampEpochMs = index.toLong(),
                ),
            )
        }
        advanceTimeBy(StreamHubViewModel.CHAT_BATCH_WINDOW_MS + 10L)
        advanceUntilIdle()

        assertEquals(listOf(20), observedBatchCounts)

        playbackWatchJob.cancel()
        collectorJob.cancel()
    }

    @Test
    fun `toggleAutoFrameRate updates settings reactively`() = runTest {
        val fakeSettings = FakeSettingsRepository()
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = fakeSettings,
            providers = emptyList(),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        val initial = viewModel.uiState.value.settings.autoFrameRateEnabled
        viewModel.toggleAutoFrameRate()
        advanceUntilIdle()
        assertEquals(!initial, viewModel.uiState.value.settings.autoFrameRateEnabled)

        viewModel.toggleAutoFrameRate()
        advanceUntilIdle()
        assertEquals(initial, viewModel.uiState.value.settings.autoFrameRateEnabled)

        collectorJob.cancel()
    }

    @Test
    fun `toggleFavorite preserves externalUserId on saved FavoriteChannel`() = runTest {
        val fakeFavorites = FakeFavoritesRepository()
        val viewModel = StreamHubViewModel(
            favoritesRepository = fakeFavorites,
            settingsRepository = FakeSettingsRepository(),
            providers = emptyList(),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        val channel = Channel(
            id = "bratishkinoff",
            platform = Platform.TWITCH,
            slug = "bratishkinoff",
            displayName = "Bratishkinoff",
            externalUserId = "132456789",
        )
        viewModel.toggleFavorite(channel)
        advanceUntilIdle()

        val saved = viewModel.uiState.value.favorites.single()
        assertEquals("132456789", saved.externalUserId)
        assertTrue(channel.compositeKey in viewModel.uiState.value.favoriteKeys)
        collectorJob.cancel()
    }

    @Test
    fun `formatViewerCount abbreviates thousands and millions`() {
        assertEquals("72", formatViewerCount(72))
        assertEquals("1.5K", formatViewerCount(1_500))
        assertEquals("42.2K", formatViewerCount(42_150))
        assertEquals("1.2M", formatViewerCount(1_230_000))
    }

    @Test
    fun `resolveNextZappedStream wraps around forward and backward`() {
        val streams = listOf(
            sampleStream(Platform.VK_VIDEO, "ch1", 100),
            sampleStream(Platform.TWITCH, "ch2", 200),
            sampleStream(Platform.KICK, "ch3", 300),
        )
        assertEquals("ch2", resolveNextZappedStream(streams, streams[0].channel.compositeKey, 1)?.channel?.id)
        assertEquals("ch1", resolveNextZappedStream(streams, streams[2].channel.compositeKey, 1)?.channel?.id)
        assertEquals("ch3", resolveNextZappedStream(streams, streams[0].channel.compositeKey, -1)?.channel?.id)
        assertNull(resolveNextZappedStream(listOf(streams[0]), streams[0].channel.compositeKey, 1))
    }

    @Test
    fun `sleep timer presets cycle and format countdown cleanly`() {
        assertEquals(15 * 60, nextSleepTimerSeconds(0))
        assertEquals(30 * 60, nextSleepTimerSeconds(15 * 60))
        assertEquals(60 * 60, nextSleepTimerSeconds(30 * 60))
        assertEquals(90 * 60, nextSleepTimerSeconds(60 * 60))
        assertEquals(0, nextSleepTimerSeconds(90 * 60))
        assertEquals("05:09", formatSleepCountdown(309))
    }

    @Test
    fun `audio boost, tunneled playback and clock toggles update settings reactively`() = runTest {
        val fakeSettings = FakeSettingsRepository()
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = fakeSettings,
            providers = emptyList(),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.toggleTunneledPlayback()
        viewModel.cycleAudioBoostDb()
        viewModel.toggleClockOverlay()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.settings.tunneledPlaybackEnabled)
        assertEquals(3, viewModel.uiState.value.settings.audioBoostDb)
        assertTrue(viewModel.uiState.value.settings.showClockOverlay)

        collectorJob.cancel()
    }

    @Test
    fun `extractTopCategories ranks by total viewers and filters home streams by category`() {
        val streams = listOf(
            sampleStream(Platform.TWITCH, "t1", 5_000).copy(categoryName = "Dota 2"),
            sampleStream(Platform.VK_VIDEO, "v1", 2_000).copy(categoryName = "Dota 2"),
            sampleStream(Platform.KICK, "k1", 3_000).copy(categoryName = "CS2"),
            sampleStream(Platform.TWITCH, "t2", 1_000).copy(categoryName = "Just Chatting"),
        )
        assertEquals(listOf("Dota 2", "Counter-Strike 2", "Just Chatting"), extractTopCategories(streams))
        val dotaOnly = filterAndInterleaveStreams(streams, selectedPlatform = null, selectedCategory = "Dota 2")
        assertEquals(listOf("v1", "t1"), dotaOnly.map { it.channel.id })
    }

    @Test
    fun `cycleDnsOverHttpsMode cycles SYSTEM to CLOUDFLARE to GOOGLE to QUAD9 and persists settings`() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = settingsRepo,
            providers = emptyList(),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.cycleDnsOverHttpsMode()
        advanceUntilIdle()
        assertEquals(DnsOverHttpsMode.CLOUDFLARE, viewModel.uiState.value.settings.dnsOverHttpsMode)

        viewModel.cycleDnsOverHttpsMode()
        advanceUntilIdle()
        assertEquals(DnsOverHttpsMode.GOOGLE, viewModel.uiState.value.settings.dnsOverHttpsMode)

        viewModel.cycleDnsOverHttpsMode()
        advanceUntilIdle()
        assertEquals(DnsOverHttpsMode.QUAD9, viewModel.uiState.value.settings.dnsOverHttpsMode)

        viewModel.cycleDnsOverHttpsMode()
        advanceUntilIdle()
        assertEquals(DnsOverHttpsMode.SYSTEM, viewModel.uiState.value.settings.dnsOverHttpsMode)

        collectorJob.cancel()
    }

    @Test
    fun `cross-platform multistream opens and closes secondary playback independently`() = runTest {
        val fakeProvider = FakeVkProvider()
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = FakeSettingsRepository(),
            providers = listOf(fakeProvider),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        val primary = viewModel.uiState.value.liveStreams.first()
        viewModel.openStream(primary)
        viewModel.openSecondaryStream(primary)
        advanceUntilIdle()

        val secondary = viewModel.secondaryPlayback.value
        assertNotNull(secondary)
        assertFalse(secondary!!.isLoading)
        assertEquals(1, secondary.sources.size)

        viewModel.closeSecondaryStream()
        assertNull(viewModel.secondaryPlayback.value)
        assertNotNull(viewModel.uiState.value.activePlayback)

        collectorJob.cancel()
    }

    @Test
    fun `toggleFavorite immediately updates favoriteLiveStreams and openVod restores ChannelProfile on close`() =
        runTest {
            val fakeProvider = FakeVkProvider()
            val viewModel = StreamHubViewModel(
                favoritesRepository = FakeFavoritesRepository(),
                settingsRepository = FakeSettingsRepository(),
                providers = listOf(fakeProvider),
            )
            val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
            advanceUntilIdle()

            val stream = viewModel.uiState.value.liveStreams.first()
            viewModel.toggleFavorite(stream.channel)
            advanceUntilIdle()
            assertEquals(1, viewModel.uiState.value.favoriteLiveStreams.size)

            viewModel.openChannelProfile(stream.channel)
            advanceUntilIdle()
            assertNotNull(viewModel.channelProfile.value)

            val vod = VodInfo(
                id = "vod1",
                platform = Platform.VK_VIDEO,
                channel = stream.channel,
                title = "Past stream",
                durationSec = 3600,
            )
            viewModel.openVod(vod)
            advanceUntilIdle()
            assertNull(viewModel.channelProfile.value)
            assertNotNull(viewModel.uiState.value.activePlayback)

            viewModel.closePlayer()
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.activePlayback)
            assertNotNull(viewModel.channelProfile.value)
            assertEquals(stream.channel.compositeKey, viewModel.channelProfile.value!!.channel.compositeKey)

            collectorJob.cancel()
        }

    @Test
    fun `hybrid mirror switch keeps Twitch chat active while loading VK video`() = runTest {
        val twitchChat = MutableSharedFlow<ChatMessage>()
        val vkStream = sampleStream(Platform.VK_VIDEO, "recrent", 3_000).copy(categoryName = "Warzone")
        val twitchStream = sampleStream(Platform.TWITCH, "recrent", 8_000).copy(categoryName = "Warzone")
        val vkProvider = DelayedMultiStreamProvider(Platform.VK_VIDEO, 0L, listOf(vkStream))
        val twitchProvider = FakeChatTwitchProvider(twitchStream, twitchChat)
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = FakeSettingsRepository(),
            providers = listOf(vkProvider, twitchProvider),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        viewModel.openStream(twitchStream)
        advanceUntilIdle()
        val mirror = viewModel.uiState.value.activePlayback?.crossPlatformMirror
        assertNotNull(mirror)
        assertEquals(Platform.VK_VIDEO, mirror!!.channel.platform)

        viewModel.switchToCrossPlatformMirrorVideo(mirror)
        advanceUntilIdle()
        val hybrid = viewModel.uiState.value.activePlayback!!
        assertEquals(Platform.VK_VIDEO, hybrid.channel.platform)
        assertEquals(Platform.TWITCH, hybrid.chatChannel.platform)
        assertEquals(Platform.TWITCH, hybrid.hybridOriginalVideoChannel?.platform)

        twitchChat.emit(
            ChatMessage(
                id = "ttv-hybrid-1",
                platform = Platform.TWITCH,
                channelId = "recrent",
                authorName = "viewer",
                text = "PogChamp",
                timestampEpochMs = 1_000L,
            ),
        )
        advanceTimeBy(StreamHubViewModel.CHAT_BATCH_WINDOW_MS + 20L)
        advanceUntilIdle()
        assertEquals(listOf("PogChamp"), viewModel.activeChatMessages.value.map { it.text })

        collectorJob.cancel()
    }

    @Test
    fun `home sort modes, pagination, and recent search history work cleanly`() = runTest {
        val browseProvider = FakeBrowseCapableProvider()
        val viewModel = StreamHubViewModel(
            favoritesRepository = FakeFavoritesRepository(),
            settingsRepository = FakeSettingsRepository(),
            providers = listOf(browseProvider),
        )
        val collectorJob = backgroundScope.launch { viewModel.uiState.collect() }
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.liveStreams.size)
        assertTrue(viewModel.canLoadMoreHome.value)

        viewModel.loadMoreHomeStreams()
        advanceUntilIdle()
        assertEquals(3, viewModel.uiState.value.liveStreams.size)
        assertFalse(viewModel.canLoadMoreHome.value)

        viewModel.cycleHomeSortMode()
        advanceUntilIdle()
        assertEquals(HomeSortMode.VIEWERS_DESC, viewModel.uiState.value.settings.homeSortMode)

        viewModel.cycleHomeSortMode()
        advanceUntilIdle()
        assertEquals(HomeSortMode.FRESHEST, viewModel.uiState.value.settings.homeSortMode)
        assertEquals("p1_fresh", viewModel.uiState.value.liveStreams.first().channel.id)

        viewModel.performSearch("Dota")
        advanceUntilIdle()
        viewModel.performSearch("CS2")
        advanceUntilIdle()
        assertEquals(listOf("CS2", "Dota"), viewModel.uiState.value.settings.recentSearchQueries)

        viewModel.selectDestination(TvDestination.CATEGORIES)
        advanceUntilIdle()
        assertEquals(1, viewModel.categoriesState.value.categories.size)
        assertEquals("Dota 2", viewModel.categoriesState.value.categories.first().displayName)

        collectorJob.cancel()
    }

    @Test
    fun `vod speed cycling and quality HUD label formatting work cleanly`() {
        assertEquals(1.25f, nextVodPlaybackSpeed(1.0f))
        assertEquals(1.5f, nextVodPlaybackSpeed(1.25f))
        assertEquals(2.0f, nextVodPlaybackSpeed(1.5f))
        assertEquals(0.75f, nextVodPlaybackSpeed(2.0f))
        assertEquals("1440p60", formatActiveResolutionShort("2560x1440", 60f))
        assertEquals("1080p", formatActiveResolutionShort("1920x1080", 30f))
    }

    private fun sampleStream(platform: Platform, id: String, viewers: Int): StreamInfo = StreamInfo(
        channel = Channel(
            id = id,
            platform = platform,
            slug = id,
            displayName = id,
            isLive = true,
        ),
        title = "Stream $id",
        categoryName = "Gaming",
        viewerCount = viewers,
    )

    private class DelayedMultiStreamProvider(
        override val platform: Platform,
        private val delayMs: Long,
        private val streams: List<StreamInfo>,
    ) : StreamPlatformProvider {
        override suspend fun getTopStreams(limit: Int): Result<List<StreamInfo>> {
            delay(delayMs)
            return Result.success(streams)
        }

        override suspend fun searchChannels(query: String, limit: Int): Result<List<Channel>> =
            Result.success(streams.map { it.channel })

        override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> =
            Result.success(emptyList())

        override suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>> =
            Result.success(emptyList())

        override fun observeChat(channel: Channel): Flow<ChatMessage> = emptyFlow()
    }

    private class RecordingEmoteRegistry : EmoteRegistry {
        private val mutableRevision = MutableStateFlow(0)
        override val revision: StateFlow<Int> = mutableRevision.asStateFlow()
        val loadedChannels = mutableListOf<Channel>()

        override suspend fun loadGlobalEmotes() = Unit
        override suspend fun loadChannelEmotes(platform: Platform, channelId: String) = Unit
        override suspend fun loadChannelEmotes(channel: Channel) {
            loadedChannels += channel
            mutableRevision.value += 1
        }
        override fun resolveByCode(code: String): Emote? = null
        override fun tokenize(text: String, nativeEmotes: List<Emote>): List<ChatToken> = emptyList()
    }

    private class FakeVkProvider(
        private val chatFlowOverride: Flow<ChatMessage>? = null,
    ) : StreamPlatformProvider {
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

        override fun observeChat(channel: Channel): Flow<ChatMessage> = chatFlowOverride ?: emptyFlow()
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

        override suspend fun setChatDisplayMode(mode: ChatDisplayMode) {
            state.value = state.value.copy(chatDisplayMode = mode)
        }

        override suspend fun setChatOverlayOpacity(opacity: Float) {
            state.value = state.value.copy(chatOverlayOpacity = opacity)
        }

        override suspend fun setChatFontScale(scale: Float) {
            state.value = state.value.copy(chatFontScale = scale)
        }

        override suspend fun setShowStatsForNerds(enabled: Boolean) {
            state.value = state.value.copy(showStatsForNerds = enabled)
        }

        override suspend fun setAutoFrameRateEnabled(enabled: Boolean) {
            state.value = state.value.copy(autoFrameRateEnabled = enabled)
        }

        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
            state.value = transform(state.value)
        }
    }

    private class FakeChatTwitchProvider(
        private val stream: StreamInfo,
        private val chatFlow: Flow<ChatMessage>,
    ) : StreamPlatformProvider {
        override val platform: Platform = Platform.TWITCH
        override suspend fun getTopStreams(limit: Int): Result<List<StreamInfo>> = Result.success(listOf(stream))
        override suspend fun searchChannels(query: String, limit: Int): Result<List<Channel>> =
            Result.success(listOf(stream.channel))
        override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> =
            Result.success(listOf(stream))
        override suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>> =
            Result.success(
                listOf(PlaybackSource("https://ttv.example/live.m3u8", StreamProtocol.HLS, "Auto")),
            )
        override fun observeChat(channel: Channel): Flow<ChatMessage> = chatFlow
    }

    private class FakeBrowseCapableProvider : StreamPlatformProvider, CatalogBrowseCapableProvider {
        override val platform: Platform = Platform.TWITCH
        private val page1 = listOf(
            StreamInfo(
                channel = Channel("p1_old", Platform.TWITCH, "p1_old", "OldTop", isLive = true),
                title = "Old",
                categoryName = "Dota 2",
                viewerCount = 9_000,
                startedAtEpochMs = 1_000L,
            ),
            StreamInfo(
                channel = Channel("p1_fresh", Platform.TWITCH, "p1_fresh", "Fresh", isLive = true),
                title = "Fresh",
                categoryName = "Dota 2",
                viewerCount = 2_000,
                startedAtEpochMs = 9_000L,
            ),
        )
        private val page2 = listOf(
            StreamInfo(
                channel = Channel("p2_more", Platform.TWITCH, "p2_more", "More", isLive = true),
                title = "More",
                categoryName = "Dota 2",
                viewerCount = 500,
                startedAtEpochMs = 5_000L,
            ),
        )

        override suspend fun getTopStreams(limit: Int): Result<List<StreamInfo>> = Result.success(page1)
        override suspend fun searchChannels(query: String, limit: Int): Result<List<Channel>> =
            Result.success(page1.map { it.channel })
        override suspend fun getLiveStreamsForChannels(channelIds: List<String>): Result<List<StreamInfo>> =
            Result.success(emptyList())
        override suspend fun resolvePlaybackSources(channel: Channel): Result<List<PlaybackSource>> =
            Result.success(emptyList())
        override fun observeChat(channel: Channel): Flow<ChatMessage> = emptyFlow()

        override suspend fun getTopCategories(limit: Int, cursor: String?): Result<CategoryPage> =
            Result.success(
                CategoryPage(
                    categories = listOf(
                        CategoryInfo("dota2", "Dota 2", "Dota 2", viewerCount = 11_500, platforms = setOf(Platform.TWITCH)),
                    ),
                    nextCursor = null,
                ),
            )

        override suspend fun getStreamsPage(
            limit: Int,
            language: String?,
            category: String?,
            cursor: String?,
        ): Result<StreamPage> = if (cursor == null) {
            Result.success(StreamPage(page1, nextCursor = "c2"))
        } else {
            Result.success(StreamPage(page2, nextCursor = null))
        }
    }
}
