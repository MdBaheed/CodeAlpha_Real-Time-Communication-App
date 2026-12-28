package com.codealpha.syncroom

import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import io.socket.client.IO
import io.socket.client.Socket
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

class RoomNetwork {
    private val main = Handler(Looper.getMainLooper())
    var base = "http://10.0.2.2:3000"
        set(value) { field = normalizeAddress(value) }
    private var cookie = ""
    var socket: Socket? = null
        private set

    private fun normalizeAddress(address: String): String {
        val uri = runCatching { Uri.parse(address) }.getOrNull() ?: return address
        val host = uri.host?.lowercase(Locale.ROOT) ?: return address
        val isEmulator = Build.FINGERPRINT.startsWith("generic", ignoreCase = true) ||
            Build.MODEL.contains("sdk_gphone", ignoreCase = true) ||
            Build.PRODUCT.contains("sdk_gphone", ignoreCase = true)
        if (!isEmulator || host !in setOf("localhost", "127.0.0.1")) return address

        val authority = uri.encodedAuthority ?: return address
        val hostIndex = authority.lowercase(Locale.ROOT).indexOf(host)
        if (hostIndex < 0) return address
        val emulatorAuthority = authority.replaceRange(hostIndex, hostIndex + host.length, "10.0.2.2")
        return uri.buildUpon().encodedAuthority(emulatorAuthority).build().toString()
    }

    fun request(route: String, body: JSONObject? = null, done: (Result<JSONObject>) -> Unit) {
        val address = base
        val session = cookie
        thread {
            val result = runCatching {
                val connection = URL("$address/api/$route").openConnection() as HttpURLConnection
                connection.connectTimeout = 12000; connection.readTimeout = 12000
                if (session.isNotEmpty()) connection.setRequestProperty("Cookie", session)
                if (body != null) {
                    connection.requestMethod = "POST"; connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                try {
                    val status = connection.responseCode
                    connection.getHeaderField("Set-Cookie")?.substringBefore(';')?.let { cookie = it }
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    val text = stream?.bufferedReader()?.use { it.readText() } ?: "{}"
                    val json = JSONObject(text)
                    if (status !in 200..299) error(json.optString("error", "Server returned $status"))
                    json
                } finally { connection.disconnect() }
            }
            main.post { done(result) }
        }
    }

    fun connect(onConnect: () -> Unit, onEvent: (String, JSONObject) -> Unit, onDisconnect: () -> Unit) {
        disconnect()
        val options = IO.Options().apply {
            forceNew = true; reconnection = false; transports = arrayOf("websocket")
            extraHeaders = mapOf("Cookie" to listOf(cookie))
        }
        val s = IO.socket(base, options); socket = s
        s.on(Socket.EVENT_CONNECT) { main.post { onConnect() } }
        s.on(Socket.EVENT_CONNECT_ERROR) { args -> main.post { onEvent("error", JSONObject().put("message", args.firstOrNull()?.toString() ?: "Connection failed")) } }
        s.on(Socket.EVENT_DISCONNECT) { main.post { onDisconnect() } }
        for (event in listOf("signal", "peer:joined", "peer:left", "board:stroke", "board:clear", "file:share")) {
            s.on(event) { args ->
                val value = args.firstOrNull()
                val json = if (value is JSONObject) value else JSONObject().put("value", value?.toString() ?: "")
                main.post { onEvent(event, json) }
            }
        }
        s.connect()
    }

    fun emit(event: String, payload: Any? = null, ack: ((JSONObject) -> Unit)? = null) {
        val s = socket ?: return
        if (ack != null) {
            val callback = io.socket.client.Ack { args ->
                val response = args.firstOrNull() as? JSONObject ?: JSONObject()
                main.post { ack(response) }
            }
            s.emit(event, payload, callback)
        } else if (payload == null) s.emit(event) else s.emit(event, payload)
    }
    fun disconnect() { val old = socket; socket = null; old?.off(); old?.disconnect() }
    fun clearSession() { cookie = ""; disconnect() }
}
