package tv.streamhub.app.ui

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import tv.streamhub.core.domain.model.CategoryInfo
import tv.streamhub.core.domain.model.FamilyProfileFilter
import tv.streamhub.core.domain.model.HomeSortMode
import tv.streamhub.core.domain.model.Platform
import tv.streamhub.core.domain.model.StreamCategoryMatcher
import tv.streamhub.core.domain.model.StreamInfo
import tv.streamhub.core.domain.model.StreamLanguageFilter
import tv.streamhub.core.domain.provider.CatalogBrowseCapableProvider
import tv.streamhub.core.domain.provider.CatalogFilterCapableProvider

internal const val MAX_CATALOG_STREAMS_IN_RAM = 150
internal const val MAX_CATALOG_CATEGORIES_IN_RAM = 120
internal const val CATALOG_PAGE_SIZE = 30
internal const val CATEGORY_PAGE_SIZE = 25
internal const val MAX_RECENT_SEARCH_QUERIES = 6

data class CategoriesCatalogUiState(
    val categories: List<CategoryInfo> = emptyList(),
    val selectedPlatform: Platform? = null,
    val selectedLanguage: StreamLanguageFilter = StreamLanguageFilter.ALL,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMoreCategories: Boolean = false,
    val selectedCategory: CategoryInfo? = null,
    val categoryStreams: List<StreamInfo> = emptyList(),
    val isLoadingStreams: Boolean = false,
    val isLoadingMoreStreams: Boolean = false,
    val hasMoreCategoryStreams: Boolean = false,
    val errorMessage: String? = null,
)

fun StreamHubViewModel.cycleHomeSortMode() {
    val modes = HomeSortMode.entries
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val next = modes[(current.homeSortMode.ordinal + 1) % modes.size]
            current.copy(homeSortMode = next)
        }
    }
}

fun StreamHubViewModel.resetHomeFilters() {
    categoryFetchJob?.cancel()
    selectedHomeCategory.value = null
    categoryCatalogStreams.value = null
    mutableIsCategoryLoading.value = false
    val langChanged = selectedHomeLanguage.value != StreamLanguageFilter.ALL
    selectedHomeLanguage.value = StreamLanguageFilter.ALL
    selectHomePlatform(null)
    viewModelScope.launch {
        settingsRepository.updateSettings {
            it.copy(
                preferredHomePlatform = null,
                preferredHomeLanguage = StreamLanguageFilter.ALL,
                homeSortMode = HomeSortMode.MIX,
            )
        }
    }
    if (langChanged) {
        refreshCatalog()
    }
}

fun StreamHubViewModel.loadMoreHomeStreams() {
    if (mutableIsLoadingMoreHome.value) return
    val activeCategory = selectedHomeCategory.value?.takeIf { it.isNotBlank() }
    val cursors = if (activeCategory != null) homeCategoryNextCursors else homeNextCursors
    val currentList = if (activeCategory != null) {
        categoryCatalogStreams.value.orEmpty()
    } else {
        catalogState.value.liveStreams
    }
    if (cursors.isEmpty() || currentList.size >= MAX_CATALOG_STREAMS_IN_RAM) {
        mutableCanLoadMoreHome.value = false
        return
    }
    mutableIsLoadingMoreHome.value = true
    viewModelScope.launch {
        val langIso = selectedHomeLanguage.value.isoCode
        val updatedCursors = LinkedHashMap<Platform, String>()
        val fetched = supervisorScope {
            cursors.entries.mapNotNull { (platform, cursor) ->
                val provider = providers.firstOrNull { it.platform == platform } as? CatalogBrowseCapableProvider
                    ?: return@mapNotNull null
                async {
                    platform to provider.getStreamsPage(
                        limit = CATALOG_PAGE_SIZE,
                        language = langIso,
                        category = activeCategory,
                        cursor = cursor,
                    ).getOrNull()
                }
            }.awaitAll()
        }
        val appended = mutableListOf<StreamInfo>()
        fetched.forEach { (platform, page) ->
            if (page != null) {
                appended += page.streams
                page.nextCursor?.takeIf { it.isNotBlank() }?.let { updatedCursors[platform] = it }
            }
        }
        val merged = mergeUniqueStreams(currentList, appended, MAX_CATALOG_STREAMS_IN_RAM)
        if (activeCategory != null) {
            homeCategoryNextCursors = updatedCursors
            categoryCatalogStreams.value = merged
        } else {
            homeNextCursors = updatedCursors
            catalogState.update { it.copy(liveStreams = merged) }
        }
        mutableCanLoadMoreHome.value = updatedCursors.isNotEmpty() && merged.size < MAX_CATALOG_STREAMS_IN_RAM
        mutableIsLoadingMoreHome.value = false
    }
}

fun StreamHubViewModel.loadCategoriesCatalog(forceRefresh: Boolean = false) {
    val current = mutableCategoriesState.value
    if (!forceRefresh && (current.isLoading || current.categories.isNotEmpty())) return
    categoriesJob?.cancel()
    categoriesJob = viewModelScope.launch {
        val platformFilter = mutableCategoriesState.value.selectedPlatform
        mutableCategoriesState.update { it.copy(isLoading = true, errorMessage = null) }
        val targetProviders = providers.filter { platformFilter == null || it.platform == platformFilter }
        val results = supervisorScope {
            targetProviders.map { provider ->
                async {
                    if (provider is CatalogBrowseCapableProvider) {
                        provider.platform to provider.getTopCategories(limit = CATEGORY_PAGE_SIZE, cursor = null)
                    } else {
                        provider.platform to null
                    }
                }
            }.awaitAll()
        }
        val nextCursors = LinkedHashMap<Platform, String>()
        val rawPages = mutableListOf<Pair<Platform, List<CategoryInfo>>>()
        results.forEach { (platform, outcome) ->
            outcome?.onSuccess { page ->
                if (page.categories.isNotEmpty()) {
                    rawPages += platform to page.categories
                }
                page.nextCursor?.takeIf { it.isNotBlank() }?.let { nextCursors[platform] = it }
            }
        }
        categoryListNextCursors = nextCursors
        val activeProfile = activeFamilyProfile.value
        val merged = mergeCategoriesAcrossPlatforms(rawPages)
            .ifEmpty { aggregateCategoriesFromStreams(catalogState.value.liveStreams, platformFilter) }
            .filter { FamilyProfileFilter.isCategoryAllowed(it.displayName, activeProfile) }
            .take(MAX_CATALOG_CATEGORIES_IN_RAM)
        mutableCategoriesState.update {
            it.copy(
                categories = merged,
                isLoading = false,
                hasMoreCategories = nextCursors.isNotEmpty() && merged.size < MAX_CATALOG_CATEGORIES_IN_RAM,
                errorMessage = if (merged.isEmpty()) "Категории временно недоступны" else null,
            )
        }
    }
}

fun StreamHubViewModel.loadMoreCategories() {
    val current = mutableCategoriesState.value
    if (current.isLoadingMore || categoryListNextCursors.isEmpty()) return
    if (current.categories.size >= MAX_CATALOG_CATEGORIES_IN_RAM) return
    mutableCategoriesState.update { it.copy(isLoadingMore = true) }
    viewModelScope.launch {
        val nextCursors = LinkedHashMap<Platform, String>()
        val rawPages = mutableListOf<Pair<Platform, List<CategoryInfo>>>()
        val fetched = supervisorScope {
            categoryListNextCursors.entries.mapNotNull { (platform, cursor) ->
                val provider = providers.firstOrNull { it.platform == platform } as? CatalogBrowseCapableProvider
                    ?: return@mapNotNull null
                async { platform to provider.getTopCategories(limit = CATEGORY_PAGE_SIZE, cursor = cursor).getOrNull() }
            }.awaitAll()
        }
        fetched.forEach { (platform, page) ->
            if (page != null) {
                if (page.categories.isNotEmpty()) rawPages += platform to page.categories
                page.nextCursor?.takeIf { it.isNotBlank() }?.let { nextCursors[platform] = it }
            }
        }
        categoryListNextCursors = nextCursors
        val activeProfile = activeFamilyProfile.value
        val combined = mergeCategoriesAcrossPlatforms(
            current.categories.map { (it.platforms.firstOrNull() ?: Platform.TWITCH) to listOf(it) } + rawPages,
            preserveExistingPlatforms = true,
        ).filter { FamilyProfileFilter.isCategoryAllowed(it.displayName, activeProfile) }
            .take(MAX_CATALOG_CATEGORIES_IN_RAM)
        mutableCategoriesState.update {
            it.copy(
                categories = combined,
                isLoadingMore = false,
                hasMoreCategories = nextCursors.isNotEmpty() && combined.size < MAX_CATALOG_CATEGORIES_IN_RAM,
            )
        }
    }
}

fun StreamHubViewModel.selectCategoriesPlatform(platform: Platform?) {
    val current = mutableCategoriesState.value
    if (current.selectedPlatform == platform) return
    mutableCategoriesState.update { it.copy(selectedPlatform = platform) }
    val opened = current.selectedCategory
    if (opened != null) {
        openCategoryCatalog(opened)
    } else {
        loadCategoriesCatalog(forceRefresh = true)
    }
}

fun StreamHubViewModel.selectCategoriesLanguage(language: StreamLanguageFilter) {
    val current = mutableCategoriesState.value
    if (current.selectedLanguage == language) return
    mutableCategoriesState.update { it.copy(selectedLanguage = language) }
    current.selectedCategory?.let { openCategoryCatalog(it) }
}

fun StreamHubViewModel.openCategoryCatalog(category: CategoryInfo) {
    categoryStreamsJob?.cancel()
    mutableCategoriesState.update {
        it.copy(
            selectedCategory = category,
            categoryStreams = emptyList(),
            isLoadingStreams = true,
            isLoadingMoreStreams = false,
            hasMoreCategoryStreams = false,
            errorMessage = null,
        )
    }
    categoryStreamsJob = viewModelScope.launch {
        val state = mutableCategoriesState.value
        val langIso = state.selectedLanguage.isoCode
        val targetProviders = providers.filter {
            state.selectedPlatform == null || it.platform == state.selectedPlatform
        }
        val nextCursors = LinkedHashMap<Platform, String>()
        val fetched = supervisorScope {
            targetProviders.map { provider ->
                async {
                    when (provider) {
                        is CatalogBrowseCapableProvider -> {
                            val page = provider.getStreamsPage(
                                limit = CATALOG_PAGE_SIZE,
                                language = langIso,
                                category = category.name,
                                cursor = null,
                            ).getOrNull()
                            provider.platform to page
                        }
                        is CatalogFilterCapableProvider -> {
                            val list = provider.getFilteredStreams(
                                limit = CATALOG_PAGE_SIZE,
                                language = langIso,
                                category = category.name,
                            ).getOrDefault(emptyList())
                            provider.platform to tv.streamhub.core.domain.model.StreamPage(list, null)
                        }
                        else -> provider.platform to null
                    }
                }
            }.awaitAll()
        }
        val remote = mutableListOf<StreamInfo>()
        fetched.forEach { (platform, page) ->
            if (page != null) {
                remote += page.streams
                page.nextCursor?.takeIf { it.isNotBlank() }?.let { nextCursors[platform] = it }
            }
        }
        val localMatches = catalogState.value.liveStreams.filter {
            (state.selectedPlatform == null || it.channel.platform == state.selectedPlatform) &&
                StreamCategoryMatcher.matches(it.categoryName, category.displayName)
        }
        val activeProfile = activeFamilyProfile.value
        val merged = mergeUniqueStreams(remote, localMatches, MAX_CATALOG_STREAMS_IN_RAM)
            .let {
                filterAndInterleaveStreams(
                    streams = it,
                    selectedPlatform = state.selectedPlatform,
                    selectedCategory = null,
                    selectedLanguage = state.selectedLanguage,
                    sortMode = uiState.value.settings.homeSortMode,
                )
            }
            .filter { FamilyProfileFilter.isStreamAllowed(it, activeProfile) }
        categoryStreamsNextCursors = nextCursors
        mutableCategoriesState.update {
            it.copy(
                categoryStreams = merged,
                isLoadingStreams = false,
                hasMoreCategoryStreams = nextCursors.isNotEmpty() && merged.size < MAX_CATALOG_STREAMS_IN_RAM,
            )
        }
    }
}

fun StreamHubViewModel.loadMoreCategoryStreams() {
    val state = mutableCategoriesState.value
    val category = state.selectedCategory ?: return
    if (state.isLoadingMoreStreams || categoryStreamsNextCursors.isEmpty()) return
    if (state.categoryStreams.size >= MAX_CATALOG_STREAMS_IN_RAM) return
    mutableCategoriesState.update { it.copy(isLoadingMoreStreams = true) }
    viewModelScope.launch {
        val langIso = state.selectedLanguage.isoCode
        val nextCursors = LinkedHashMap<Platform, String>()
        val fetched = supervisorScope {
            categoryStreamsNextCursors.entries.mapNotNull { (platform, cursor) ->
                val provider = providers.firstOrNull { it.platform == platform } as? CatalogBrowseCapableProvider
                    ?: return@mapNotNull null
                async {
                    platform to provider.getStreamsPage(
                        limit = CATALOG_PAGE_SIZE,
                        language = langIso,
                        category = category.name,
                        cursor = cursor,
                    ).getOrNull()
                }
            }.awaitAll()
        }
        val appended = mutableListOf<StreamInfo>()
        fetched.forEach { (platform, page) ->
            if (page != null) {
                appended += page.streams
                page.nextCursor?.takeIf { it.isNotBlank() }?.let { nextCursors[platform] = it }
            }
        }
        val activeProfile = activeFamilyProfile.value
        val filteredAppended = filterAndInterleaveStreams(
            streams = appended,
            selectedPlatform = state.selectedPlatform,
            selectedCategory = null,
            selectedLanguage = state.selectedLanguage,
            sortMode = uiState.value.settings.homeSortMode,
        ).filter { FamilyProfileFilter.isStreamAllowed(it, activeProfile) }
        val merged = mergeUniqueStreams(state.categoryStreams, filteredAppended, MAX_CATALOG_STREAMS_IN_RAM)
        categoryStreamsNextCursors = nextCursors
        mutableCategoriesState.update {
            it.copy(
                categoryStreams = merged,
                isLoadingMoreStreams = false,
                hasMoreCategoryStreams = nextCursors.isNotEmpty() && merged.size < MAX_CATALOG_STREAMS_IN_RAM,
            )
        }
    }
}

fun StreamHubViewModel.closeSelectedCategory() {
    categoryStreamsJob?.cancel()
    categoryStreamsNextCursors = emptyMap()
    mutableCategoriesState.update {
        it.copy(
            selectedCategory = null,
            categoryStreams = emptyList(),
            isLoadingStreams = false,
            isLoadingMoreStreams = false,
            hasMoreCategoryStreams = false,
        )
    }
}

internal fun StreamHubViewModel.recordRecentSearchQuery(query: String) {
    val clean = query.trim()
    if (clean.length < 2) return
    viewModelScope.launch {
        settingsRepository.updateSettings { current ->
            val next = buildList {
                add(clean)
                current.recentSearchQueries
                    .filterNot { it.equals(clean, ignoreCase = true) }
                    .take(MAX_RECENT_SEARCH_QUERIES - 1)
                    .forEach(::add)
            }
            current.copy(recentSearchQueries = next)
        }
    }
}

internal fun StreamHubViewModel.syncAddedFavoriteLiveStatus(channel: tv.streamhub.core.domain.model.Channel) {
    val knownLive = catalogState.value.liveStreams.firstOrNull {
        it.channel.compositeKey == channel.compositeKey
    } ?: activePlayback.value?.takeIf {
        it.channel.compositeKey == channel.compositeKey &&
            it.contentKind == tv.streamhub.core.domain.model.PlaybackContentKind.LIVE
    }?.let { active ->
        StreamInfo(
            channel = active.channel.copy(isLive = true),
            title = active.title,
            categoryName = active.categoryName,
            viewerCount = 0,
        )
    }
    if (knownLive != null) {
        catalogState.update { cur ->
            val merged = (cur.favoriteLiveStreams.filterNot {
                it.channel.compositeKey == channel.compositeKey
            } + knownLive).sortedByDescending { it.viewerCount }
            cur.copy(favoriteLiveStreams = merged)
        }
    }
    val provider = providers.firstOrNull { it.platform == channel.platform } ?: return
    viewModelScope.launch {
        val fresh = provider.getLiveStreamsForChannels(listOf(channel.slug.ifBlank { channel.id }))
            .getOrDefault(emptyList())
            .firstOrNull() ?: return@launch
        catalogState.update { cur ->
            val merged = (cur.favoriteLiveStreams.filterNot {
                it.channel.compositeKey == fresh.channel.compositeKey
            } + fresh).sortedByDescending { it.viewerCount }
            cur.copy(favoriteLiveStreams = merged)
        }
    }
}

internal fun mergeUniqueStreams(
    existing: List<StreamInfo>,
    incoming: List<StreamInfo>,
    maxSize: Int,
): List<StreamInfo> {
    val map = LinkedHashMap<String, StreamInfo>(existing.size + incoming.size)
    existing.forEach { s -> map[s.channel.compositeKey] = s }
    incoming.forEach { s ->
        val key = s.channel.compositeKey
        if (key !in map && map.size < maxSize) {
            map[key] = s
        }
    }
    return map.values.toList()
}

internal fun mergeCategoriesAcrossPlatforms(
    pages: List<Pair<Platform, List<CategoryInfo>>>,
    preserveExistingPlatforms: Boolean = false,
): List<CategoryInfo> {
    val grouped = LinkedHashMap<String, CategoryInfo>()
    pages.forEach { (sourcePlatform, items) ->
        items.forEach { raw ->
            val rawName = raw.displayName.ifBlank { raw.name }.trim()
            val key = StreamCategoryMatcher.canonicalKey(rawName)
            if (key.isEmpty()) return@forEach
            val display = StreamCategoryMatcher.displayLabel(rawName)
            val platforms = if (preserveExistingPlatforms && raw.platforms.isNotEmpty()) {
                raw.platforms
            } else {
                raw.platforms.ifEmpty { setOf(sourcePlatform) }
            }
            val existing = grouped[key]
            if (existing == null) {
                grouped[key] = raw.copy(
                    id = key,
                    name = raw.name.ifBlank { display },
                    displayName = display,
                    platforms = platforms,
                )
            } else {
                val preferredName = raw.name.takeIf { sourcePlatform == Platform.TWITCH && it.isNotBlank() }
                    ?: existing.name
                grouped[key] = existing.copy(
                    name = preferredName,
                    coverUrl = existing.coverUrl?.takeIf { it.isNotBlank() } ?: raw.coverUrl,
                    viewerCount = existing.viewerCount + raw.viewerCount,
                    platforms = existing.platforms + platforms,
                )
            }
        }
    }
    return grouped.values.sortedByDescending { it.viewerCount }
}

internal fun aggregateCategoriesFromStreams(
    streams: List<StreamInfo>,
    selectedPlatform: Platform? = null,
): List<CategoryInfo> {
    val scoped = if (selectedPlatform == null) streams else streams.filter { it.channel.platform == selectedPlatform }
    return scoped
        .filter { it.categoryName.isNotBlank() }
        .groupBy { StreamCategoryMatcher.canonicalKey(it.categoryName) }
        .entries
        .map { (key, group) ->
            val display = StreamCategoryMatcher.displayLabel(group.first().categoryName)
            CategoryInfo(
                id = key,
                name = display,
                displayName = display,
                coverUrl = group.firstNotNullOfOrNull { it.thumbnailUrl?.takeIf(String::isNotBlank) },
                viewerCount = group.sumOf { it.viewerCount },
                platforms = group.mapTo(mutableSetOf()) { it.channel.platform },
            )
        }
        .sortedByDescending { it.viewerCount }
}
