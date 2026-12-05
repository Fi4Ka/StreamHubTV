package tv.streamhub.app.system

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.tvprovider.media.tv.Channel as TvHomeChannel
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import tv.streamhub.core.domain.model.StreamInfo

/**
 * GMS-free Android TV Home Screen Preview Channel publisher (`androidx.tvprovider`, API 26+).
 * Publishes live favorite streams as clickable cards (`streamhub://watch/{platform}/{slug}`)
 * and safely no-ops on non-Leanback / YaOS / Salyut devices where the TV provider is absent.
 */
class TvHomeChannelPublisher(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun publishLiveFavorites(liveFavorites: List<StreamInfo>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val channelId = ensureHomeChannelId() ?: return
            val resolver = appContext.contentResolver
            resolver.delete(
                TvContractCompat.buildPreviewProgramsUriForChannel(channelId),
                null,
                null,
            )
            liveFavorites.take(MAX_PREVIEW_PROGRAMS).forEachIndexed { index, stream ->
                val watchUri = DeepLinkParser.buildWatchUri(
                    platform = stream.channel.platform,
                    slug = stream.channel.slug,
                    displayName = stream.channel.displayName,
                )
                val description = buildProgramDescription(stream)
                val builder = PreviewProgram.Builder()
                    .setChannelId(channelId)
                    .setType(TvContractCompat.PreviewPrograms.TYPE_CHANNEL)
                    .setTitle("[${stream.channel.platform.shortBadge}] ${stream.channel.displayName}")
                    .setDescription(description)
                    .setIntentUri(Uri.parse(watchUri))
                    .setInternalProviderId(stream.channel.compositeKey)
                    .setWeight(MAX_PREVIEW_PROGRAMS - index)
                    .setLive(true)
                stream.thumbnailUrl?.takeIf { it.startsWith("https://", ignoreCase = true) }?.let { thumb ->
                    builder.setPosterArtUri(Uri.parse(thumb))
                    builder.setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
                }
                resolver.insert(TvContractCompat.PreviewPrograms.CONTENT_URI, builder.build().toContentValues())
            }
        }
    }

    private fun ensureHomeChannelId(): Long? {
        val existingId = prefs.getLong(KEY_CHANNEL_ID, -1L)
        if (existingId > 0L) {
            return existingId
        }
        val channel = TvHomeChannel.Builder()
            .setType(TvContractCompat.Channels.TYPE_PREVIEW)
            .setDisplayName(CHANNEL_DISPLAY_NAME)
            .setAppLinkIntentUri(Uri.parse("streamhub://open/live/home"))
            .build()
        val insertedUri = appContext.contentResolver.insert(
            TvContractCompat.Channels.CONTENT_URI,
            channel.toContentValues(),
        ) ?: return null
        val newId = ContentUris.parseId(insertedUri)
        if (newId > 0L) {
            prefs.edit().putLong(KEY_CHANNEL_ID, newId).apply()
            TvContractCompat.requestChannelBrowsable(appContext, newId)
            return newId
        }
        return null
    }

    private fun buildProgramDescription(stream: StreamInfo): String = buildString {
        append(stream.title.ifBlank { stream.channel.displayName })
        if (stream.categoryName.isNotBlank()) {
            append(" • ")
            append(stream.categoryName)
        }
        if (stream.viewerCount > 0) {
            append(" • ")
            append(stream.viewerCount)
            append(" зр.")
        }
    }

    companion object {
        private const val PREFS_NAME = "streamhub_tv_home_channel"
        private const val KEY_CHANNEL_ID = "preview_channel_id"
        private const val CHANNEL_DISPLAY_NAME = "StreamHub TV — В эфире"
        private const val MAX_PREVIEW_PROGRAMS = 12
    }
}
