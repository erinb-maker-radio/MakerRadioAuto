package org.makerradio.auto.ui

import android.content.ComponentName
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import org.makerradio.auto.R
import org.makerradio.auto.service.ArtistInfoClient
import org.makerradio.auto.service.MakerRadioService
import java.net.URL

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MakerRadioMain"
    }

    private lateinit var browserFuture: ListenableFuture<MediaBrowser>
    private val browser: MediaBrowser?
        get() = if (browserFuture.isDone && !browserFuture.isCancelled) {
            try { browserFuture.get() } catch (e: Exception) { null }
        } else null

    private lateinit var titleText: TextView
    private lateinit var artistText: TextView
    private lateinit var statusText: TextView
    private lateinit var playPauseButton: FloatingActionButton
    private lateinit var artworkImage: ImageView

    // New UI elements
    private lateinit var bioSection: LinearLayout
    private lateinit var bioHeader: TextView
    private lateinit var bioText: TextView
    private lateinit var artistImage: ImageView
    private lateinit var discographySection: LinearLayout
    private lateinit var albumsList: LinearLayout
    private lateinit var concertsSection: LinearLayout
    private lateinit var concertsList: LinearLayout
    private lateinit var eventsSection: LinearLayout
    private lateinit var eventsList: LinearLayout

    private val artistInfoClient = ArtistInfoClient()
    private var lastFetchedArtist: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        titleText = findViewById(R.id.titleText)
        artistText = findViewById(R.id.artistText)
        statusText = findViewById(R.id.statusText)
        playPauseButton = findViewById(R.id.playPauseButton)
        artworkImage = findViewById(R.id.artworkImage)

        bioSection = findViewById(R.id.bioSection)
        bioHeader = findViewById(R.id.bioHeader)
        bioText = findViewById(R.id.bioText)
        artistImage = findViewById(R.id.artistImage)
        discographySection = findViewById(R.id.discographySection)
        albumsList = findViewById(R.id.albumsList)
        concertsSection = findViewById(R.id.concertsSection)
        concertsList = findViewById(R.id.concertsList)
        eventsSection = findViewById(R.id.eventsSection)
        eventsList = findViewById(R.id.eventsList)

        playPauseButton.setOnClickListener {
            Log.d(TAG, "Play button tapped, browserFuture.isDone=${browserFuture.isDone}")
            val b = browser
            if (b == null) {
                Log.w(TAG, "Browser not ready yet")
                statusText.text = "Connecting to service..."
                return@setOnClickListener
            }

            Log.d(TAG, "Player state: isPlaying=${b.isPlaying}, itemCount=${b.mediaItemCount}, state=${b.playbackState}")

            if (b.isPlaying) {
                b.pause()
            } else {
                if (b.mediaItemCount == 0 || b.playbackState == Player.STATE_IDLE) {
                    Log.d(TAG, "Setting media item and preparing...")
                    val liveItem = MediaItem.Builder()
                        .setMediaId(MakerRadioService.LIVE_RADIO_ID)
                        .setUri(MakerRadioService.STREAM_URL)
                        .setMediaMetadata(
                            MediaMetadata.Builder()
                                .setTitle("Maker Radio Live")
                                .setArtist("94.5 FM Chico")
                                .build()
                        )
                        .build()
                    b.setMediaItem(liveItem)
                    b.prepare()
                }
                b.play()
                statusText.text = "Connecting..."
            }
        }

        // Fetch Maker Radio events immediately
        fetchEvents()
    }

    override fun onStart() {
        super.onStart()
        Log.d(TAG, "onStart - building MediaBrowser")
        val sessionToken = SessionToken(
            this,
            ComponentName(this, MakerRadioService::class.java)
        )
        browserFuture = MediaBrowser.Builder(this, sessionToken).buildAsync()
        browserFuture.addListener({
            Log.d(TAG, "MediaBrowser connected")
            runOnUiThread { setupPlayer() }
        }, MoreExecutors.directExecutor())
    }

    override fun onStop() {
        MediaBrowser.releaseFuture(browserFuture)
        super.onStop()
    }

    private fun setupPlayer() {
        val b = browser ?: return
        Log.d(TAG, "setupPlayer - isPlaying=${b.isPlaying}, state=${b.playbackState}")

        b.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                Log.d(TAG, "isPlaying changed: $isPlaying")
                runOnUiThread { updatePlayButton(isPlaying) }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                Log.d(TAG, "playbackState changed: $playbackState")
                runOnUiThread { updateStatus(playbackState) }
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                Log.d(TAG, "metadata changed: ${mediaMetadata.artist} - ${mediaMetadata.title}")
                runOnUiThread { updateMetadata(mediaMetadata) }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                Log.e(TAG, "Player error: ${error.message}", error)
                runOnUiThread {
                    statusText.text = "Error: ${error.message}"
                    Toast.makeText(this@MainActivity, "Playback error: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
        })

        updatePlayButton(b.isPlaying)
        updateStatus(b.playbackState)
        if (b.mediaItemCount > 0) {
            updateMetadata(b.mediaMetadata)
        }

        statusText.text = "Ready - tap play"
    }

    private fun updatePlayButton(isPlaying: Boolean) {
        playPauseButton.setImageResource(
            if (isPlaying) android.R.drawable.ic_media_pause
            else android.R.drawable.ic_media_play
        )
    }

    private fun updateStatus(playbackState: Int) {
        statusText.text = when (playbackState) {
            Player.STATE_BUFFERING -> "Connecting..."
            Player.STATE_READY -> if (browser?.isPlaying == true) "Streaming live" else "Paused"
            Player.STATE_IDLE -> "Ready - tap play"
            Player.STATE_ENDED -> "Stream ended"
            else -> ""
        }
    }

    private fun updateMetadata(metadata: MediaMetadata) {
        titleText.text = metadata.title ?: "Maker Radio"
        artistText.text = metadata.artist ?: "94.5 FM Chico"

        metadata.artworkUri?.let { uri ->
            loadImage(uri.toString(), artworkImage)
        }

        // Fetch artist data when artist changes
        val artist = metadata.artist?.toString()
        val title = metadata.title?.toString()
        if (artist != null && artist != "94.5 FM Chico" && artist != lastFetchedArtist) {
            lastFetchedArtist = artist
            fetchArtistData(artist, title)
        }
    }

    // --- Data Fetching ---

    private fun fetchArtistData(artist: String, title: String?) {
        Log.d(TAG, "Fetching artist data for: $artist")

        artistInfoClient.fetchArtistInfo(artist, title, null) { data ->
            runOnUiThread {
                if (data == null) {
                    bioSection.visibility = View.GONE
                    discographySection.visibility = View.GONE
                    return@runOnUiThread
                }

                // Bio
                if (data.bio != null) {
                    bioSection.visibility = View.VISIBLE
                    bioHeader.text = "About ${data.name}"
                    bioText.text = data.bio

                    if (data.image != null) {
                        artistImage.visibility = View.VISIBLE
                        loadImage(data.image, artistImage)
                    } else {
                        artistImage.visibility = View.GONE
                    }
                } else {
                    bioSection.visibility = View.GONE
                }

                // Discography
                if (data.albums.isNotEmpty()) {
                    discographySection.visibility = View.VISIBLE
                    albumsList.removeAllViews()

                    for (album in data.albums) {
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            setPadding(0, dp(8), 0, dp(8))
                        }

                        // Album artwork
                        val albumArt = ImageView(this).apply {
                            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            setBackgroundColor(Color.parseColor("#2a2a3e"))
                        }
                        if (album.artwork != null) {
                            loadImage(album.artwork, albumArt)
                        }
                        row.addView(albumArt)

                        // Album info
                        val info = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(12), 0, 0, 0)
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        }

                        val nameView = TextView(this).apply {
                            text = album.name
                            setTextColor(Color.WHITE)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                            setTypeface(null, Typeface.BOLD)
                            maxLines = 1
                        }
                        info.addView(nameView)

                        val detailParts = mutableListOf<String>()
                        album.year?.let { detailParts.add("$it") }
                        album.trackCount?.let { detailParts.add("$it tracks") }
                        if (detailParts.isNotEmpty()) {
                            val detailView = TextView(this).apply {
                                text = detailParts.joinToString(" · ")
                                setTextColor(Color.parseColor("#B0B0B0"))
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                            }
                            info.addView(detailView)
                        }

                        row.addView(info)
                        albumsList.addView(row)
                    }
                } else {
                    discographySection.visibility = View.GONE
                }
            }
        }

        artistInfoClient.fetchConcerts(artist) { concerts ->
            runOnUiThread {
                if (concerts.isNotEmpty()) {
                    concertsSection.visibility = View.VISIBLE
                    concertsList.removeAllViews()

                    for (concert in concerts) {
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(0, dp(6), 0, dp(6))
                        }

                        val dateText = buildString {
                            append(formatDate(concert.date))
                            concert.time?.let { append(" at $it") }
                        }
                        val dateView = TextView(this).apply {
                            text = dateText
                            setTextColor(Color.WHITE)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            setTypeface(null, Typeface.BOLD)
                        }
                        row.addView(dateView)

                        val venueText = buildString {
                            append(concert.venue)
                            val loc = listOfNotNull(concert.city, concert.state).joinToString(", ")
                            if (loc.isNotEmpty()) append(", $loc")
                        }
                        val venueView = TextView(this).apply {
                            text = venueText
                            setTextColor(Color.parseColor("#B0B0B0"))
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        }
                        row.addView(venueView)

                        concertsList.addView(row)
                    }
                } else {
                    concertsSection.visibility = View.GONE
                }
            }
        }
    }

    private fun fetchEvents() {
        artistInfoClient.fetchEvents { events ->
            runOnUiThread {
                if (events.isNotEmpty()) {
                    eventsSection.visibility = View.VISIBLE
                    eventsList.removeAllViews()

                    for (event in events) {
                        val row = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(0, dp(6), 0, dp(6))
                        }

                        val nameView = TextView(this).apply {
                            text = event.name
                            setTextColor(Color.WHITE)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            setTypeface(null, Typeface.BOLD)
                        }
                        row.addView(nameView)

                        val detailText = buildString {
                            event.startDate?.let { append(formatDate(it)) }
                            event.startTime?.let {
                                if (isNotEmpty()) append(" at $it")
                            }
                            event.venueName?.let {
                                if (isNotEmpty()) append(" · ")
                                append(it)
                            }
                        }
                        if (detailText.isNotEmpty()) {
                            val detailView = TextView(this).apply {
                                text = detailText
                                setTextColor(Color.parseColor("#B0B0B0"))
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                            }
                            row.addView(detailView)
                        }

                        eventsList.addView(row)
                    }
                } else {
                    eventsSection.visibility = View.GONE
                }
            }
        }
    }

    // --- Helpers ---

    private fun loadImage(url: String, imageView: ImageView) {
        Thread {
            try {
                val connection = URL(url).openConnection()
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                val inputStream = connection.getInputStream()
                val bitmap = BitmapFactory.decodeStream(inputStream)
                inputStream.close()
                if (bitmap != null) {
                    runOnUiThread { imageView.setImageBitmap(bitmap) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Image load failed ($url): ${e.message}")
            }
        }.start()
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
        ).toInt()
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
