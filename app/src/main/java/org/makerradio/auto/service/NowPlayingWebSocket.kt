package org.makerradio.auto.service

import android.os.Handler
import android.os.Looper
import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class NowPlayingWebSocket(
    private val url: String,
    private val onMetadataUpdate: (title: String?, artist: String?, artworkUrl: String?) -> Unit
) {
    companion object {
        private const val TAG = "NowPlayingWS"
        private const val RECONNECT_DELAY_MS = 5000L
    }

    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private var webSocket: WebSocket? = null
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var isConnected = false
    @Volatile private var isConnecting = false

    @Synchronized
    fun connect() {
        if (isConnected || isConnecting) return
        isConnecting = true

        Log.d(TAG, "Connecting to $url")
        val request = Request.Builder().url(url).build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "WebSocket connected")
                isConnected = true
                isConnecting = false
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    val type = json.optString("type", "")

                    if (type != "nowplaying") return

                    val data = json.optJSONObject("data") ?: return
                    val title = data.optString("title", "").ifEmpty { null }
                    val artist = data.optString("artist", "").ifEmpty { null }

                    // Artwork can be a relative path like "/artwork/13220" or a full URL
                    // Must go through /ws/ prefix since nginx routes that to the WS server
                    var artworkUrl = data.optString("artwork", "").ifEmpty { null }
                    if (artworkUrl != null && artworkUrl.startsWith("/")) {
                        artworkUrl = "https://events.makerradio.org/ws$artworkUrl"
                    }

                    Log.d(TAG, "Now playing: $artist - $title (artwork: $artworkUrl)")
                    handler.post { onMetadataUpdate(title, artist, artworkUrl) }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to parse message: $text", e)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "WebSocket error: ${t.message}")
                isConnected = false
                isConnecting = false
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "WebSocket closed: $reason")
                isConnected = false
                isConnecting = false
                scheduleReconnect()
            }
        })
    }

    fun disconnect() {
        handler.removeCallbacksAndMessages(null)
        webSocket?.close(1000, "App closing")
        isConnected = false
    }

    private fun scheduleReconnect() {
        handler.postDelayed({ connect() }, RECONNECT_DELAY_MS)
    }
}
