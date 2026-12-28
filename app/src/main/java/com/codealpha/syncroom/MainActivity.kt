package com.codealpha.syncroom

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONObject
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

class MainActivity : Activity() {
    private val net = RoomNetwork()
    private lateinit var rtc: RtcEngine
    private val bg = 0xff101321.toInt(); private val panel = 0xff20263a.toInt()
    private val ink = 0xfff2f1ff.toInt(); private val muted = 0xffaab4cc.toInt()
    private val accent = 0xff6555df.toInt(); private val teal = 0xff5cdec8.toInt()
    private lateinit var body: LinearLayout
    private var name = ""; private var code = ""; private var selfId = ""
    private var inRoom = false; private var permissionAction: (() -> Unit)? = null
    private var board: BoardView? = null; private var videoList: LinearLayout? = null
    private var fileList: LinearLayout? = null
    private val renderers = mutableMapOf<String, SurfaceViewRenderer>()
    private var localAttached: VideoTrack? = null
    private var micOn = true; private var camOn = true
    private var micButton: Button? = null; private var camButton: Button? = null; private var screenButton: Button? = null
    private var pendingFile: ByteArray? = null
    private var pendingCode = ""
    private fun dp(n: Int) = (n * resources.displayMetrics.density + .5f).toInt()
    private fun rounded(color: Int, radius: Int = 14) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        net.base = getSharedPreferences("settings", MODE_PRIVATE).getString("server", "http://10.0.2.2:3000") ?: "http://10.0.2.2:3000"
        authScreen(false)
    }

    private fun initializeRtc(): Boolean {
        if (::rtc.isInitialized) return true
        return runCatching {
            rtc = RtcEngine(this, { to, data -> net.emit("signal", JSONObject().put("to", to).put("data", data)) },
                { id, track -> addVideo(id, track, peerNames[id] ?: "Participant") }, { message(it) })
        }.onFailure { message("Video engine could not start: ${it.message ?: "unknown error"}") }.isSuccess
    }
    private fun message(text: String) { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
    private fun layout(title: String, subtitle: String) {
        val scroll = ScrollView(this).apply { setBackgroundColor(bg); isFillViewport = true }
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20),dp(18),dp(20),dp(24)) }
        scroll.addView(body); setContentView(scroll)
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        body.addView(brand)
        brand.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher)
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(10) })
        label("SYNCROOM  /  COLLABORATION STUDIO", 11, teal, true, brand)
        label(title, 34, ink, true); label(subtitle, 15, muted)
        space(18)
    }
    private fun label(text: String, size: Int, color: Int, bold: Boolean = false, parent: LinearLayout = body): TextView {
        val v = TextView(this).apply { this.text = text; textSize = size.toFloat(); setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD); setPadding(0,dp(3),0,dp(3)) }
        parent.addView(v); return v
    }
    private fun space(n: Int, parent: LinearLayout = body) { parent.addView(View(this), LinearLayout.LayoutParams(1,dp(n))) }
    private fun card(): LinearLayout {
        val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = rounded(panel); setPadding(dp(16),dp(16),dp(16),dp(16)) }
        body.addView(v); return v
    }
    private fun field(parent: LinearLayout, hint: String, type: Int = InputType.TYPE_CLASS_TEXT): EditText {
        val v = EditText(this).apply { this.hint = hint; inputType = type; textSize = 16f; setTextColor(ink); setHintTextColor(muted)
            background = rounded(bg, 10); setPadding(dp(12),dp(10),dp(12),dp(10)); isSingleLine = true }
        parent.addView(v, LinearLayout.LayoutParams(-1,dp(52))); space(10,parent); return v
    }
    private fun button(parent: LinearLayout, text: String, primary: Boolean = false, action: () -> Unit): Button {
        val v = Button(this).apply { this.text = text; isAllCaps = false; textSize = 14f; setTextColor(ink)
            backgroundTintList = null; background = rounded(if (primary) accent else 0xff303851.toInt(), 10)
            setOnClickListener { action() } }
        parent.addView(v, LinearLayout.LayoutParams(-1,dp(46)).apply { bottomMargin = dp(8) }); return v
    }
    private fun authScreen(register: Boolean) {
        layout(if (register) "Create account" else "Welcome back", "Video calls, shared files and a live whiteboard.")
        val c = card()
        label("Server address", 13, muted, true, c)
        val server = field(c, "https://your-server", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI).apply { setText(net.base) }
        val display = if (register) field(c, "Display name") else null
        val email = field(c, "Email address", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val pass = field(c, "Password (8 or more characters)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val submit = button(c, if (register) "Create account" else "Sign in", true) {}
        submit.setOnClickListener {
            val address = server.text.toString().trim().trimEnd('/')
            val uri = runCatching { Uri.parse(address) }.getOrNull()
            if (uri?.host.isNullOrBlank() || (uri?.scheme != "https" && !(BuildConfig.DEBUG && uri?.scheme == "http"))) {
                message("Enter a valid HTTPS server address, or HTTP in the debug build."); return@setOnClickListener
            }
            net.base = address
            server.setText(net.base)
            getSharedPreferences("settings", MODE_PRIVATE).edit().putString("server", net.base).apply()
            val payload = JSONObject().put("email", email.text.toString()).put("password", pass.text.toString())
            if (register) payload.put("name", display?.text.toString())
            submit.isEnabled = false
            net.request(if (register) "register" else "login", payload) { result ->
                submit.isEnabled = true
                result.onSuccess { json -> name = json.getJSONObject("user").getString("name"); lobby() }
                    .onFailure { message("Cannot sign in: ${it.message}. Check the server address and start the server.") }
            }
        }
        button(c, if (register) "Already have an account? Sign in" else "Create an account") { authScreen(!register) }
        label("Emulator default: http://10.0.2.2:3000", 12, muted, false, c)
    }
    private fun lobby() {
        inRoom = false
        layout("Start a session", "Signed in as $name")
        val c = card(); label("Create a room", 23, ink, true, c)
        label("Invite up to three other participants with a room code.", 15, muted, false, c); space(10,c)
        button(c, "Create room", true) { prepareRoom("") }
        space(12)
        val j = card(); label("Join a room", 23, ink, true, j)
        val input = field(j, "10 character room code")
        button(j, "Join room", true) { prepareRoom(input.text.toString().trim().uppercase()) }
        space(12); button(body, "Sign out") {
            net.request("logout", JSONObject()) { net.clearSession(); name = ""; authScreen(false) }
        }
    }
    private fun prepareRoom(room: String) {
        if (room.isNotEmpty() && room.length != 10) { message("Enter a 10 character room code."); return }
        pendingCode = room
        // Camera permission is needed for the emulator video demo. Keep microphone optional
        // so joining a room never asks to record audio unless the user turns it on later.
        val missing = arrayOf(Manifest.permission.CAMERA).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { permissionAction = { connectRoom() }; requestPermissions(missing.toTypedArray(), 10) }
        else connectRoom()
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10) { val action = permissionAction; permissionAction = null; action?.invoke() }
    }
    private fun connectRoom() {
        net.request("ice") { result ->
            result.onFailure { message("Server request failed: ${it.message ?: "unknown error"}. Check that the server is running on port 3000.") }
            result.onSuccess { ice ->
                if (!initializeRtc()) return@onSuccess
                rtc.configure(ice)
                micOn = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                camOn = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                rtc.startMedia(camOn, micOn)
                net.connect({
                    net.emit("room:join", pendingCode) { reply ->
                        if (reply.has("error")) { message(reply.optString("error")); rtc.stopMedia(); net.disconnect(); return@emit }
                        code = reply.optString("code"); selfId = reply.optString("selfId"); inRoom = true
                        roomScreen()
                        val strokes = reply.optJSONArray("strokes")
                        if (strokes != null) for (i in 0 until strokes.length()) strokes.optJSONObject(i)?.let { board?.add(it) }
                        val peers = reply.optJSONArray("peers")
                        if (peers != null) for (i in 0 until peers.length()) peers.optJSONObject(i)?.let {
                            val id = it.optString("id"); peerNames[id] = it.optString("name"); rtc.offer(id)
                        }
                    }
                }, { event, json -> handleEvent(event, json) }, {
                    if (inRoom) { message("Disconnected from room."); leave(false) }
                })
            }
        }
    }
    private val peerNames = mutableMapOf<String, String>()
    private fun handleEvent(event: String, json: JSONObject) {
        when (event) {
            "error" -> {
                val details = json.optString("message", "unknown socket error")
                message("Room connection failed: $details. Emulator server address should be http://10.0.2.2:3000.")
                rtc.stopMedia(); net.disconnect()
            }
            "peer:joined" -> peerNames[json.optString("id")] = json.optString("name")
            "peer:left" -> { val id = json.optString("value"); removeVideo(id); rtc.remove(id); peerNames.remove(id) }
            "signal" -> if (inRoom) rtc.signal(json.optString("from"), json.optJSONObject("data") ?: return)
            "board:stroke" -> board?.add(json)
            "board:clear" -> board?.clear()
            "file:share" -> {
                val data = json.opt("data") as? ByteArray ?: return
                val title = json.optString("name", "file"); val sender = json.optString("sender", "Participant")
                fileList?.let { list -> button(list, "Save $title · $sender") {
                    pendingFile = data
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { type = "application/octet-stream"; putExtra(Intent.EXTRA_TITLE, title); addCategory(Intent.CATEGORY_OPENABLE) }, 22)
                } }
            }
        }
    }
    private fun roomScreen() {
        layout("Collaboration room", "Live workspace · $name")
        val c = card(); label("ROOM CODE", 11, teal, true, c); label(code, 24, ink, true, c)
        button(c, "Copy room code") {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Room code", code)); message("Room code copied")
        }
        space(14); val call = card(); label("Video call", 23, ink, true, call)
        if (!camOn) label("Camera permission is off. Allow camera access on this emulator to show the virtual camera.", 14, muted, false, call)
        label("Microphone is off", 13, muted, false, call)
        videoList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; call.addView(videoList)
        rtc.localVideo()?.let { localAttached = it; addVideo(selfId, it, "$name (you)") }
        micButton = button(call, if (micOn) "Mic on" else "Mic off") {
            val track = rtc.audio
            if (track == null) { message("Microphone permission is required. Rejoin after granting it.") }
            else { micOn = !micOn; track.setEnabled(micOn); micButton?.text = if (micOn) "Mic on" else "Mic off" }
        }
        camButton = button(call, if (camOn) "Camera on" else "Camera off") {
            val track = rtc.video
            if (track == null) { message("Camera permission is required. Rejoin after granting it.") }
            else { camOn = !camOn; track.setEnabled(camOn); camButton?.text = if (camOn) "Camera on" else "Camera off" }
        }
        screenButton = button(call, "Share screen", true) { toggleScreen() }
        space(14); val white = card(); label("Shared whiteboard", 23, ink, true, white)
        board = BoardView(this).apply { onStroke = { net.emit("board:stroke", it) } }
        white.addView(board, LinearLayout.LayoutParams(-1,dp(220))); space(10,white)
        button(white, "Pen") { board?.erasing = false }
        button(white, "Eraser") { board?.erasing = true }
        button(white, "Clear board") { board?.clear(); net.emit("board:clear") }
        space(14); val files = card(); label("Shared files", 23, ink, true, files)
        label("Send a file up to 2 MB.", 14, muted, false, files)
        button(files, "Choose file") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE) }, 21) }
        fileList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; files.addView(fileList)
        space(12); button(body, "Leave room") { leave(true) }
    }
    private fun addVideo(id: String, track: VideoTrack, title: String) {
        if (!inRoom || renderers.containsKey(id)) return
        val list = videoList ?: return
        val frame = FrameLayout(this).apply { setBackgroundColor(bg) }
        val renderer = SurfaceViewRenderer(this).apply { init(rtc.eglContext, null); setEnableHardwareScaler(true) }
        frame.addView(renderer, FrameLayout.LayoutParams(-1,-1))
        val caption = TextView(this).apply { text = title; textSize = 13f; setTextColor(ink); background = rounded(bg); setPadding(dp(8),dp(4),dp(8),dp(4)) }
        frame.addView(caption, FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.START))
        list.addView(frame, LinearLayout.LayoutParams(-1,dp(190)).apply { bottomMargin = dp(8) })
        renderers[id] = renderer; videoFrames[id] = frame; track.addSink(renderer)
    }
    private val videoFrames = mutableMapOf<String, FrameLayout>()
    private fun removeVideo(id: String) {
        val r = renderers.remove(id) ?: return
        if (id == selfId) { localAttached?.removeSink(r); localAttached = null }
        r.release(); videoFrames.remove(id)?.let { videoList?.removeView(it) }
    }
    private fun refreshLocal() {
        val renderer = renderers[selfId]
        if (renderer != null) {
            localAttached?.removeSink(renderer); localAttached = rtc.localVideo(); localAttached?.addSink(renderer)
        } else rtc.localVideo()?.let { localAttached = it; addVideo(selfId, it, "$name (you)") }
        screenButton?.text = if (rtc.sharing) "Stop sharing" else "Share screen"
    }
    private fun toggleScreen() {
        if (rtc.sharing) { rtc.stopScreen(); stopService(Intent(this, ProjectionService::class.java)); refreshLocal(); return }
        val manager = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(manager.createScreenCaptureIntent(), 20)
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            20 -> {
                ProjectionService.onReady = {
                    if (inRoom) {
                        rtc.startScreen(data) { rtc.stopScreen(); stopService(Intent(this, ProjectionService::class.java)); refreshLocal() }
                        refreshLocal()
                    } else stopService(Intent(this, ProjectionService::class.java))
                }
                val service = Intent(this, ProjectionService::class.java)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(service) else startService(service)
            }
            21 -> runCatching {
                var filename = "file"
                contentResolver.query(data.data!!, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) filename = it.getString(0) }
                val bytes = contentResolver.openInputStream(data.data!!)?.use { input ->
                    val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
                    while (out.size() <= 2*1024*1024) { val n = input.read(buffer); if (n < 0) break; out.write(buffer,0,n) }; out.toByteArray()
                } ?: error("Could not open file")
                require(bytes.size <= 2*1024*1024) { "File must be 2 MB or smaller" }
                net.emit("file:share", JSONObject().put("name", filename).put("data", bytes)) { reply ->
                    message(if (reply.has("error")) reply.optString("error") else "File shared")
                }
            }.onFailure { message(it.message ?: "File sharing failed") }
            22 -> { val bytes = pendingFile; pendingFile = null
                if (bytes != null) runCatching { contentResolver.openOutputStream(data.data!!)?.use { it.write(bytes) } }
                    .onSuccess { message("File saved") }.onFailure { message("Could not save file") }
            }
        }
    }
    private fun leave(notify: Boolean) {
        if (notify) net.emit("room:leave")
        inRoom = false; renderers.keys.toList().forEach { removeVideo(it) }
        rtc.stopMedia(); stopService(Intent(this, ProjectionService::class.java)); net.disconnect()
        peerNames.clear(); code = ""; selfId = ""; board = null; videoList = null; fileList = null
        lobby()
    }
    override fun onDestroy() {
        inRoom = false; net.disconnect(); renderers.keys.toList().forEach { removeVideo(it) }
        if (::rtc.isInitialized) rtc.dispose()
        stopService(Intent(this, ProjectionService::class.java)); super.onDestroy()
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (inRoom) leave(true) else super.onBackPressed() }
}
