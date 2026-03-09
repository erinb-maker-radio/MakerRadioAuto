package org.makerradio.auto.service

import android.util.Log
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class AlbumInfo(
    val name: String,
    val artwork: String?,
    val year: Int?,
    val trackCount: Int?,
    val url: String?
)

data class ConcertInfo(
    val name: String,
    val date: String,
    val time: String?,
    val venue: String,
    val city: String?,
    val state: String?,
    val url: String?,
    val source: String?
)

data class MakerRadioEvent(
    val id: String,
    val name: String,
    val description: String?,
    val eventType: String?,
    val startDate: String?,
    val startTime: String?,
    val venueName: String?,
    val ticketUrl: String?,
    val imageUrl: String?
)

data class ArtistData(
    val name: String,
    val bio: String?,
    val image: String?,
    val albums: List<AlbumInfo>,
    val concerts: List<ConcertInfo>,
    val youtubeTitle: String?,
    val youtubeUrl: String?,
    val youtubeThumbnail: String?,
    val links: Map<String, String>
)

class ArtistInfoClient {
    companion object {
        private const val TAG = "ArtistInfoClient"
        private const val BASE_URL = "https://events.makerradio.org"
        private const val EVENTS_URL = "$BASE_URL/api/events/public"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun fetchArtistInfo(
        artist: String,
        song: String?,
        genre: String?,
        callback: (ArtistData?) -> Unit
    ) {
        val encodedArtist = URLEncoder.encode(artist, "UTF-8")
        var url = "$BASE_URL/ws/artist-info?name=$encodedArtist"
        if (!song.isNullOrEmpty()) url += "&song=${URLEncoder.encode(song, "UTF-8")}"
        if (!genre.isNullOrEmpty()) url += "&genre=${URLEncoder.encode(genre, "UTF-8")}"

        Log.d(TAG, "Fetching artist info: $url")
        val request = Request.Builder().url(url).build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.w(TAG, "Artist info fetch failed: ${e.message}")
                callback(null)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val body = response.body?.string() ?: return callback(null)
                    val json = JSONObject(body)

                    val albums = mutableListOf<AlbumInfo>()
                    json.optJSONArray("albums")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val a = arr.getJSONObject(i)
                            albums.add(AlbumInfo(
                                name = a.optString("name", "Unknown Album"),
                                artwork = a.optString("artwork", "").ifEmpty { null },
                                year = if (a.has("year") && !a.isNull("year")) a.optInt("year") else null,
                                trackCount = if (a.has("trackCount") && !a.isNull("trackCount")) a.optInt("trackCount") else null,
                                url = a.optString("url", "").ifEmpty { null }
                            ))
                        }
                    }

                    val links = mutableMapOf<String, String>()
                    json.optJSONObject("links")?.let { linksObj ->
                        linksObj.keys().forEach { key ->
                            val value = linksObj.optString(key, "")
                            if (value.isNotEmpty()) links[key] = value
                        }
                    }

                    var youtubeTitle: String? = null
                    var youtubeUrl: String? = null
                    var youtubeThumbnail: String? = null
                    json.optJSONObject("youtube")?.let { yt ->
                        youtubeTitle = yt.optString("title", "").ifEmpty { null }
                        youtubeUrl = yt.optString("url", "").ifEmpty { null }
                        youtubeThumbnail = yt.optString("thumbnail", "").ifEmpty { null }
                    }

                    val data = ArtistData(
                        name = json.optString("name", artist),
                        bio = json.optString("bio", "").ifEmpty { null },
                        image = json.optString("image", "").ifEmpty { null },
                        albums = albums,
                        concerts = emptyList(),
                        youtubeTitle = youtubeTitle,
                        youtubeUrl = youtubeUrl,
                        youtubeThumbnail = youtubeThumbnail,
                        links = links
                    )

                    Log.d(TAG, "Artist info: ${data.name}, bio=${data.bio?.take(50)}, albums=${data.albums.size}")
                    callback(data)
                } catch (e: Exception) {
                    Log.w(TAG, "Artist info parse error: ${e.message}")
                    callback(null)
                }
            }
        })
    }

    fun fetchConcerts(artist: String, callback: (List<ConcertInfo>) -> Unit) {
        val encodedArtist = URLEncoder.encode(artist, "UTF-8")
        val url = "$BASE_URL/ws/artist-concerts?name=$encodedArtist"

        Log.d(TAG, "Fetching concerts: $url")
        val request = Request.Builder().url(url).build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.w(TAG, "Concerts fetch failed: ${e.message}")
                callback(emptyList())
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val body = response.body?.string() ?: return callback(emptyList())
                    val json = JSONObject(body)
                    val concerts = mutableListOf<ConcertInfo>()

                    json.optJSONArray("concerts")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val c = arr.getJSONObject(i)
                            concerts.add(ConcertInfo(
                                name = c.optString("name", ""),
                                date = c.optString("date", ""),
                                time = c.optString("time", "").ifEmpty { null },
                                venue = c.optString("venue", "Unknown Venue"),
                                city = c.optString("city", "").ifEmpty { null },
                                state = c.optString("state", "").ifEmpty { null },
                                url = c.optString("url", "").ifEmpty { null },
                                source = c.optString("source", "").ifEmpty { null }
                            ))
                        }
                    }

                    Log.d(TAG, "Concerts: ${concerts.size} found for $artist")
                    callback(concerts)
                } catch (e: Exception) {
                    Log.w(TAG, "Concerts parse error: ${e.message}")
                    callback(emptyList())
                }
            }
        })
    }

    fun fetchEvents(callback: (List<MakerRadioEvent>) -> Unit) {
        Log.d(TAG, "Fetching Maker Radio events")
        val request = Request.Builder().url(EVENTS_URL).build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                Log.w(TAG, "Events fetch failed: ${e.message}")
                callback(emptyList())
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val body = response.body?.string() ?: return callback(emptyList())
                    val arr = JSONArray(body)
                    val events = mutableListOf<MakerRadioEvent>()

                    for (i in 0 until arr.length()) {
                        val e = arr.getJSONObject(i)
                        events.add(MakerRadioEvent(
                            id = e.optString("id", ""),
                            name = e.optString("name", "Event"),
                            description = e.optString("description", "").ifEmpty { null },
                            eventType = e.optString("event_type", "").ifEmpty { null },
                            startDate = e.optString("start_date", "").ifEmpty { null },
                            startTime = e.optString("start_time", "").ifEmpty { null },
                            venueName = e.optString("venue_name", "").ifEmpty { null },
                            ticketUrl = e.optString("ticket_url", "").ifEmpty { null },
                            imageUrl = e.optString("image_url", "").ifEmpty { null }
                        ))
                    }

                    Log.d(TAG, "Events: ${events.size} found")
                    callback(events)
                } catch (e: Exception) {
                    Log.w(TAG, "Events parse error: ${e.message}")
                    callback(emptyList())
                }
            }
        })
    }
}
