package org.makerradio.auto.service

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException

class MakerRadioService : MediaLibraryService() {

    companion object {
        private const val TAG = "MakerRadioService"
        const val STREAM_URL = "http://142.44.212.80:8080/makerradio"
        const val WEBSOCKET_URL = "wss://events.makerradio.org/ws/now-playing"
        const val API_POLL_URL = "https://rax.tunr.org/api/public/nowplaying"
        const val ROOT_ID = "root"
        const val LIVE_RADIO_ID = "live_radio"
        const val ARTIST_ID = "artist_info"
        const val BIO_ID = "artist_bio"
        const val DISCOGRAPHY_ID = "discography"
        const val CONCERTS_ID = "concerts"
        const val EVENTS_ID = "events"
        const val ALBUM_PREFIX = "album_"
        const val CONCERT_PREFIX = "concert_"
        const val EVENT_PREFIX = "event_"
        const val POLL_INTERVAL_MS = 10000L
        const val EVENTS_POLL_MS = 60000L
    }

    private var mediaLibrarySession: MediaLibrarySession? = null
    private lateinit var player: ExoPlayer
    private var metadataClient: NowPlayingWebSocket? = null
    private val artistInfoClient = ArtistInfoClient()
    private var wsConnected = false
    private val handler = Handler(Looper.getMainLooper())
    private val httpClient = OkHttpClient()
    private var lastArtist: String? = null
    private var lastTitle: String? = null
    private var lastArtworkUrl: String? = null
    private var pendingArtist: String? = null
    private var pendingTitle: String? = null
    private var pendingArtworkUrl: String? = null

    // Artist data for browse tree
    private var currentArtistData: ArtistData? = null
    private var currentConcerts: List<ConcertInfo> = emptyList()
    private var currentEvents: List<MakerRadioEvent> = emptyList()
    private var lastFetchedArtist: String? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()

        val okHttpClient = OkHttpClient.Builder().build()
        val dataSourceFactory = OkHttpDataSource.Factory(okHttpClient)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()

        player.addListener(object : Player.Listener {
            override fun onMetadata(metadata: Metadata) {
                for (i in 0 until metadata.length()) {
                    val entry = metadata[i]
                    if (entry is androidx.media3.extractor.metadata.icy.IcyInfo) {
                        entry.title?.takeIf { it.isNotBlank() }?.let { handleIcyTitle(it) }
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && (pendingTitle != null || pendingArtist != null)) {
                    Log.d(TAG, "Applying pending metadata: $pendingArtist - $pendingTitle")
                    applyMetadata(pendingTitle, pendingArtist, pendingArtworkUrl)
                }
            }
        })

        val sessionActivityIntent = packageManager
            .getLaunchIntentForPackage(packageName)
            ?.let { intent ->
                PendingIntent.getActivity(
                    this, 0, intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }

        mediaLibrarySession = MediaLibrarySession.Builder(
            this, player, MakerRadioCallback()
        ).apply {
            sessionActivityIntent?.let { setSessionActivity(it) }
        }.build()

        // Try WebSocket first
        metadataClient = NowPlayingWebSocket(WEBSOCKET_URL) { title, artist, artworkUrl ->
            wsConnected = true
            updateNowPlaying(title, artist, artworkUrl)
        }
        metadataClient?.connect()

        // HTTP polling fallback
        startPolling()

        // Fetch Maker Radio events
        fetchMakerRadioEvents()
        startEventPolling()

        Log.d(TAG, "Service created")
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaLibrarySession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = mediaLibrarySession?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        metadataClient?.disconnect()
        mediaLibrarySession?.run {
            player.release()
            release()
        }
        mediaLibrarySession = null
        super.onDestroy()
        Log.d(TAG, "Service destroyed")
    }

    // --- HTTP Polling Fallback ---

    private fun startPolling() {
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (!wsConnected) {
                    pollNowPlaying()
                }
                handler.postDelayed(this, POLL_INTERVAL_MS)
            }
        }, POLL_INTERVAL_MS)
    }

    private fun pollNowPlaying() {
        val request = Request.Builder().url(API_POLL_URL).build()
        httpClient.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.w(TAG, "Poll failed: ${e.message}")
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val body = response.body?.string() ?: return
                    val json = JSONObject(body)
                    val np = json.optJSONObject("nowPlaying") ?: return
                    val artist = np.optString("artist", "").ifEmpty { null }
                    val title = np.optString("title", "").ifEmpty { null }
                    var artwork = np.optString("artwork", "").ifEmpty { null }
                    if (artwork != null && artwork.startsWith("/")) {
                        artwork = "https://events.makerradio.org/ws$artwork"
                    }
                    Log.d(TAG, "Poll: $artist - $title (art: $artwork)")
                    handler.post { updateNowPlaying(title, artist, artwork) }
                } catch (e: Exception) {
                    Log.w(TAG, "Poll parse error: ${e.message}")
                }
            }
        })
    }

    // --- Events Polling ---

    private fun startEventPolling() {
        handler.postDelayed(object : Runnable {
            override fun run() {
                fetchMakerRadioEvents()
                handler.postDelayed(this, EVENTS_POLL_MS)
            }
        }, EVENTS_POLL_MS)
    }

    private fun fetchMakerRadioEvents() {
        artistInfoClient.fetchEvents { events ->
            handler.post {
                currentEvents = events
                notifyBrowseTreeChanged(EVENTS_ID)
                notifyBrowseTreeChanged(ROOT_ID)
            }
        }
    }

    // --- Artist Data Fetching ---

    private fun fetchArtistData(artist: String, title: String?) {
        if (artist == lastFetchedArtist) return
        lastFetchedArtist = artist

        Log.d(TAG, "Fetching artist data for: $artist")

        artistInfoClient.fetchArtistInfo(artist, title, null) { data ->
            handler.post {
                currentArtistData = data
                notifyBrowseTreeChanged(ROOT_ID)
                notifyBrowseTreeChanged(ARTIST_ID)
                notifyBrowseTreeChanged(DISCOGRAPHY_ID)
            }
        }

        artistInfoClient.fetchConcerts(artist) { concerts ->
            handler.post {
                currentConcerts = concerts
                notifyBrowseTreeChanged(CONCERTS_ID)
                notifyBrowseTreeChanged(ROOT_ID)
            }
        }
    }

    private fun notifyBrowseTreeChanged(parentId: String) {
        mediaLibrarySession?.let { session ->
            session.connectedControllers.forEach { controller ->
                session.notifyChildrenChanged(controller, parentId, 0, null)
            }
        }
    }

    // --- Metadata Updates ---

    private fun updateNowPlaying(title: String?, artist: String?, artworkUrl: String?) {
        if (title != null) pendingTitle = title
        if (artist != null) pendingArtist = artist
        if (artworkUrl != null) pendingArtworkUrl = artworkUrl

        // Fetch artist data whenever artist changes
        if (artist != null && artist != lastFetchedArtist) {
            fetchArtistData(artist, title)
        }

        if (player.mediaItemCount == 0) {
            Log.d(TAG, "Stored pending: $artist - $title (player has no items yet)")
            return
        }

        applyMetadata(title, artist, artworkUrl)
    }

    private fun applyMetadata(title: String?, artist: String?, artworkUrl: String?) {
        if (title == lastTitle && artist == lastArtist && artworkUrl == null) return
        lastTitle = title
        lastArtist = artist
        if (artworkUrl != null) lastArtworkUrl = artworkUrl

        val currentItem = player.currentMediaItem ?: return
        val updatedMetadata = currentItem.mediaMetadata.buildUpon()
            .setTitle(title ?: "Maker Radio")
            .setArtist(artist ?: "94.5 FM Chico")
            .apply {
                val art = artworkUrl ?: lastArtworkUrl
                if (art != null) {
                    setArtworkUri(Uri.parse(art))
                }
            }
            .build()

        val updatedItem = currentItem.buildUpon()
            .setMediaMetadata(updatedMetadata)
            .build()

        player.replaceMediaItem(player.currentMediaItemIndex, updatedItem)
        Log.d(TAG, "Applied: $artist - $title (art: ${artworkUrl ?: lastArtworkUrl})")
    }

    private fun handleIcyTitle(icyTitle: String) {
        Log.d(TAG, "ICY: $icyTitle")
        val parts = icyTitle.split(" - ", limit = 2)
        val artist = if (parts.size > 1) parts[0].trim() else null
        val title = if (parts.size > 1) parts[1].trim() else icyTitle.trim()
        updateNowPlaying(title, artist, null)
    }

    // --- Media Tree for Android Auto ---

    private inner class MakerRadioCallback : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val rootItem = MediaItem.Builder()
                .setMediaId(ROOT_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                        .setTitle("Maker Radio")
                        .build()
                )
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val items = when (parentId) {
                ROOT_ID -> buildRootChildren()
                ARTIST_ID -> buildArtistChildren()
                DISCOGRAPHY_ID -> buildDiscographyChildren()
                CONCERTS_ID -> buildConcertChildren()
                EVENTS_ID -> buildEventChildren()
                else -> null
            }

            return if (items != null) {
                Futures.immediateFuture(LibraryResult.ofItemList(items, params))
            } else {
                Futures.immediateFuture(
                    LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                )
            }
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val item = when {
                mediaId == LIVE_RADIO_ID -> buildLiveRadioItem()
                mediaId == ARTIST_ID -> buildArtistFolderItem()
                mediaId == DISCOGRAPHY_ID -> buildDiscographyFolderItem()
                mediaId == CONCERTS_ID -> buildConcertsFolderItem()
                mediaId == EVENTS_ID -> buildEventsFolderItem()
                mediaId == BIO_ID -> buildBioItem()
                mediaId.startsWith(ALBUM_PREFIX) -> {
                    val idx = mediaId.removePrefix(ALBUM_PREFIX).toIntOrNull()
                    idx?.let { currentArtistData?.albums?.getOrNull(it) }?.let { buildAlbumItem(it, idx!!) }
                }
                mediaId.startsWith(CONCERT_PREFIX) -> {
                    val idx = mediaId.removePrefix(CONCERT_PREFIX).toIntOrNull()
                    idx?.let { currentConcerts.getOrNull(it) }?.let { buildConcertItem(it, idx!!) }
                }
                mediaId.startsWith(EVENT_PREFIX) -> {
                    val idx = mediaId.removePrefix(EVENT_PREFIX).toIntOrNull()
                    idx?.let { currentEvents.getOrNull(it) }?.let { buildEventItem(it, idx!!) }
                }
                else -> null
            }

            return if (item != null) {
                Futures.immediateFuture(LibraryResult.ofItem(item, null))
            } else {
                Futures.immediateFuture(
                    LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                )
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>
        ): ListenableFuture<List<MediaItem>> {
            val resolved = mediaItems.map { item ->
                if (item.mediaId == LIVE_RADIO_ID || item.mediaId.isEmpty()) {
                    buildLiveRadioItem()
                } else {
                    item
                }
            }
            return Futures.immediateFuture(resolved)
        }

        // --- Root Level ---

        private fun buildRootChildren(): List<MediaItem> {
            val items = mutableListOf<MediaItem>()

            // Always show Live Radio first
            items.add(buildLiveRadioItem())

            // Always show all folders so Android Auto sees them immediately
            items.add(buildArtistFolderItem())
            items.add(buildConcertsFolderItem())
            items.add(buildEventsFolderItem())

            return items
        }

        // --- Live Radio ---

        private fun buildLiveRadioItem(): MediaItem {
            return MediaItem.Builder()
                .setMediaId(LIVE_RADIO_ID)
                .setUri(STREAM_URL)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("Maker Radio Live")
                        .setArtist("94.5 FM Chico")
                        .setIsBrowsable(false)
                        .setIsPlayable(true)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                        .build()
                )
                .build()
        }

        // --- Artist Info Folder ---

        private fun buildArtistFolderItem(): MediaItem {
            val data = currentArtistData
            val artistName = data?.name ?: lastArtist ?: "Artist"
            val subtitle = when {
                data?.bio != null -> data.bio.take(100) + if (data.bio.length > 100) "..." else ""
                lastArtist != null -> "Loading..."
                else -> "Play a song to see artist info"
            }

            return MediaItem.Builder()
                .setMediaId(ARTIST_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("About $artistName")
                        .setSubtitle(subtitle)
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                        .apply {
                            data?.image?.let { setArtworkUri(Uri.parse(it)) }
                        }
                        .build()
                )
                .build()
        }

        private fun buildArtistChildren(): List<MediaItem> {
            val items = mutableListOf<MediaItem>()
            val data = currentArtistData

            if (data == null) {
                items.add(buildPlaceholderItem("artist_loading", "Play a song to see artist info"))
                return items
            }

            // Bio
            if (data.bio != null) {
                items.add(buildBioItem())
            }

            // Discography sub-folder
            if (data.albums.isNotEmpty()) {
                items.add(buildDiscographyFolderItem())
            }

            // YouTube video
            if (data.youtubeTitle != null) {
                items.add(
                    MediaItem.Builder()
                        .setMediaId("youtube_video")
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle(data.youtubeTitle)
                                .setSubtitle("YouTube")
                                .setIsBrowsable(false)
                                .setIsPlayable(false)
                                .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
                                .apply {
                                    data.youtubeThumbnail?.let { setArtworkUri(Uri.parse(it)) }
                                }
                                .build()
                        )
                        .build()
                )
            }

            // Social links as items
            data?.links?.forEach { (platform, url) ->
                val label = platform.replaceFirstChar { it.uppercase() }
                items.add(
                    MediaItem.Builder()
                        .setMediaId("link_$platform")
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle(label)
                                .setSubtitle(url)
                                .setIsBrowsable(false)
                                .setIsPlayable(false)
                                .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
                                .build()
                        )
                        .build()
                )
            }

            return items
        }

        private fun buildBioItem(): MediaItem {
            val data = currentArtistData
            return MediaItem.Builder()
                .setMediaId(BIO_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(data?.bio ?: "No bio available")
                        .setSubtitle("Biography")
                        .setIsBrowsable(false)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
                        .apply {
                            data?.image?.let { setArtworkUri(Uri.parse(it)) }
                        }
                        .build()
                )
                .build()
        }

        // --- Discography ---

        private fun buildDiscographyFolderItem(): MediaItem {
            val count = currentArtistData?.albums?.size ?: 0
            return MediaItem.Builder()
                .setMediaId(DISCOGRAPHY_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("Discography")
                        .setSubtitle("$count album${if (count != 1) "s" else ""}")
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS)
                        .build()
                )
                .build()
        }

        private fun buildDiscographyChildren(): List<MediaItem> {
            val albums = currentArtistData?.albums ?: return emptyList()
            return albums.mapIndexed { idx, album -> buildAlbumItem(album, idx) }
        }

        private fun buildAlbumItem(album: AlbumInfo, index: Int): MediaItem {
            val subtitle = buildString {
                album.year?.let { append("$it") }
                album.trackCount?.let {
                    if (isNotEmpty()) append(" · ")
                    append("$it tracks")
                }
            }.ifEmpty { null }

            return MediaItem.Builder()
                .setMediaId("$ALBUM_PREFIX$index")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(album.name)
                        .setSubtitle(subtitle)
                        .setIsBrowsable(false)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_ALBUM)
                        .apply {
                            album.artwork?.let { setArtworkUri(Uri.parse(it)) }
                        }
                        .build()
                )
                .build()
        }

        // --- Concerts ---

        private fun buildConcertsFolderItem(): MediaItem {
            val count = currentConcerts.size
            val subtitle = when {
                count > 0 -> "$count upcoming show${if (count != 1) "s" else ""}"
                lastArtist != null -> "No upcoming shows"
                else -> "Play a song to see concerts"
            }
            return MediaItem.Builder()
                .setMediaId(CONCERTS_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("Concerts Near Chico")
                        .setSubtitle(subtitle)
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                        .build()
                )
                .build()
        }

        private fun buildConcertChildren(): List<MediaItem> {
            if (currentConcerts.isEmpty()) {
                val msg = if (lastArtist != null) "No upcoming shows for ${lastArtist}" else "Play a song to see concerts"
                return listOf(buildPlaceholderItem("no_concerts", msg))
            }
            return currentConcerts.mapIndexed { idx, concert -> buildConcertItem(concert, idx) }
        }

        private fun buildConcertItem(concert: ConcertInfo, index: Int): MediaItem {
            val title = buildString {
                append(formatDate(concert.date))
                concert.time?.let { append(" at $it") }
            }
            val subtitle = buildString {
                append(concert.venue)
                val location = listOfNotNull(concert.city, concert.state)
                    .joinToString(", ")
                if (location.isNotEmpty()) append(", $location")
            }

            return MediaItem.Builder()
                .setMediaId("$CONCERT_PREFIX$index")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setSubtitle(subtitle)
                        .setIsBrowsable(false)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
                        .build()
                )
                .build()
        }

        // --- Maker Radio Events ---

        private fun buildEventsFolderItem(): MediaItem {
            val count = currentEvents.size
            val subtitle = if (count > 0) "$count upcoming event${if (count != 1) "s" else ""}" else "Loading..."
            return MediaItem.Builder()
                .setMediaId(EVENTS_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("Maker Radio Events")
                        .setSubtitle(subtitle)
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                        .build()
                )
                .build()
        }

        private fun buildEventChildren(): List<MediaItem> {
            if (currentEvents.isEmpty()) {
                return listOf(buildPlaceholderItem("no_events", "No upcoming events"))
            }
            return currentEvents.mapIndexed { idx, event -> buildEventItem(event, idx) }
        }

        private fun buildEventItem(event: MakerRadioEvent, index: Int): MediaItem {
            val subtitle = buildString {
                event.startDate?.let { append(formatDate(it)) }
                event.startTime?.let {
                    if (isNotEmpty()) append(" at $it")
                }
                event.venueName?.let {
                    if (isNotEmpty()) append(" · ")
                    append(it)
                }
            }.ifEmpty { event.eventType }

            return MediaItem.Builder()
                .setMediaId("$EVENT_PREFIX$index")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(event.name)
                        .setSubtitle(subtitle)
                        .setIsBrowsable(false)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
                        .apply {
                            event.imageUrl?.let { setArtworkUri(Uri.parse(it)) }
                        }
                        .build()
                )
                .build()
        }

        // --- Helpers ---

        private fun buildPlaceholderItem(id: String, text: String): MediaItem {
            return MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(text)
                        .setIsBrowsable(false)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
                        .build()
                )
                .build()
        }

        private fun formatDate(dateStr: String): String {
            return try {
                val parts = dateStr.split("-")
                if (parts.size == 3) {
                    val months = arrayOf(
                        "", "Jan", "Feb", "Mar", "Apr", "May", "Jun",
                        "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"
                    )
                    val month = parts[1].toInt()
                    val day = parts[2].toInt()
                    "${months[month]} $day"
                } else dateStr
            } catch (e: Exception) {
                dateStr
            }
        }
    }
}
