package com.skyphone.overlay.webrtc

import android.content.Context
import android.os.SystemClock
import com.skyphone.overlay.OverlayLog
import com.skyphone.overlay.net.Credentials
import com.skyphone.overlay.net.SkydiveApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.CapturerObserver
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpCapabilities
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val ANDROID_SESSION_CONTEXT =
    "You are controlling a real Android phone (portrait touch screen), NOT a macOS desktop. " +
        "Left click = single tap. Right click = long press (~600ms). " +
        "Drag (move to start, computer.drag, computer.move steps, computer.release) = swipe or drag. " +
        "Esc/Back key = Android Back. Home key = Android Home screen. " +
        "There is no menu bar, no Command/Ctrl shortcuts, no mouse cursor. " +
        "After each action, wait for the screen to update before deciding the next step."

sealed interface RtcEvent {
    data object ChannelOpen : RtcEvent
    data class SessionCreated(val raw: JSONObject, val atMs: Long) : RtcEvent
    data class InputAccepted(val raw: JSONObject) : RtcEvent
    data class CommandBatch(
        val batchSeq: Long?,
        val updates: List<RemoteCommandUpdate>,
        val receivedAtMs: Long,
    ) : RtcEvent
    data class StateChanged(val state: String) : RtcEvent
    data class ServerError(val code: String?, val message: String?) : RtcEvent
    data object ServerClosed : RtcEvent
    data class Info(val message: String) : RtcEvent
}

data class RemoteCommandUpdate(
    val commandId: String,
    val op: String,
    val inputVideoCaptureNtpMs: Long?,
    val command: JSONObject,
)

class SkydiveRtcClient(
    private val context: Context,
    private val onEvent: (RtcEvent) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var videoSource: VideoSource? = null
    private var audioSource: AudioSource? = null
    private var videoTrack: VideoTrack? = null
    private var audioTrack: AudioTrack? = null
    private var dataChannel: DataChannel? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null
    private var audioDeviceModule: JavaAudioDeviceModule? = null
    private var statsJob: Job? = null
    private var connectStartMs = 0L
    private var sessionCreatedReceived = false
    private var pendingInitialText: String? = null
    private var iceGatheringDone = CompletableDeferred<Unit>()

    @Volatile
    var isChannelOpen: Boolean = false
        private set

    @Volatile
    var sessionId: String? = null
        private set

    fun createCapturerObserver(): Pair<SurfaceTextureHelper, CapturerObserver> {
        val egl = eglBase ?: EglBase.create().also { eglBase = it }
        val helper = surfaceTextureHelper ?: SurfaceTextureHelper.create("SkyCaptureThread", egl.eglBaseContext)
            .also { surfaceTextureHelper = it }
        val f = ensureFactory()
        val vs = videoSource ?: f.createVideoSource(true).also { videoSource = it }
        return helper to vs.capturerObserver
    }

    private fun ensureFactory(): PeerConnectionFactory {
        factory?.let { return it }
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .createInitializationOptions(),
        )
        val egl = eglBase ?: EglBase.create().also { eglBase = it }
        val encoderFactory = LoggingEncoderFactory(
            DefaultVideoEncoderFactory(egl.eglBaseContext, true, true),
        )
        val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)
        val adm = JavaAudioDeviceModule.builder(context.applicationContext)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
            .also {
                audioDeviceModule = it
                if (context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    it.setMicrophoneMute(true)
                }
            }
        return PeerConnectionFactory.builder()
            .setVideoEncoderFactory(encoderFactory)
            .setVideoDecoderFactory(decoderFactory)
            .setAudioDeviceModule(adm)
            .createPeerConnectionFactory()
            .also { factory = it }
    }

    suspend fun connect(
        creds: Credentials,
        sdUrl: String,
        proxyUrl: String?,
        initialText: String?,
        model: String = SkydiveApi.DEFAULT_MODEL,
    ) {
        disconnectPeerOnly()
        connectStartMs = SystemClock.elapsedRealtime()
        sessionCreatedReceived = false
        pendingInitialText = initialText?.takeIf { it.isNotBlank() }
        iceGatheringDone = CompletableDeferred()

        val f = ensureFactory()
        val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        val observer = object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                OverlayLog.i("ICE state: $state (+${SystemClock.elapsedRealtime() - connectStartMs}ms)")
                onEvent(RtcEvent.StateChanged("ICE: $state"))
            }

            override fun onConnectionChange(state: PeerConnection.PeerConnectionState?) {
                OverlayLog.i("PeerConnection state: $state (+${SystemClock.elapsedRealtime() - connectStartMs}ms)")
                onEvent(RtcEvent.StateChanged("PC: $state"))
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                OverlayLog.i("ICE gathering: $state")
                if (state == PeerConnection.IceGatheringState.COMPLETE) {
                    iceGatheringDone.complete(Unit)
                }
            }

            override fun onIceCandidate(candidate: IceCandidate?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(dc: DataChannel?) {
                OverlayLog.i("Remote DataChannel: ${dc?.label()}")
            }

            override fun onRenegotiationNeeded() {}

            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
                val track = receiver?.track()
                OverlayLog.i("Remote track added: ${track?.kind()} id=${track?.id()}")
                if (track is AudioTrack) {
                    track.setEnabled(true)
                    track.setVolume(1.0)
                }
            }
        }

        val pc = f.createPeerConnection(rtcConfig, observer) ?: error("createPeerConnection returned null")
        peerConnection = pc

        val vs = videoSource ?: f.createVideoSource(true).also { videoSource = it }
        val vt = videoTrack ?: f.createVideoTrack("video0", vs).also { videoTrack = it }
        val aConstraints = MediaConstraints()
        val asrc = audioSource ?: f.createAudioSource(aConstraints).also { audioSource = it }
        val at = audioTrack ?: f.createAudioTrack("audio0", asrc).also { audioTrack = it }

        val videoSender = pc.addTrack(vt, listOf("stream0"))
        pc.addTrack(at, listOf("stream0"))

        videoSender?.let { sender ->
            val params = sender.parameters
            val enc = params.encodings.firstOrNull()
            if (enc != null) {
                enc.minBitrateBps = 1_200_000
                enc.maxBitrateBps = 2_500_000
                enc.maxFramerate = 15
                runCatching { sender.parameters = params }
                    .onSuccess { OverlayLog.i("Video RtpSender bitrate set: min=1200kbps max=2500kbps maxFps=15") }
                    .onFailure { OverlayLog.w("Failed to set RtpSender parameters: ${it.message}") }
            }
        }

        preferH264Baseline(f, pc)

        val dcInit = DataChannel.Init().apply {
            ordered = true
        }
        val dc = pc.createDataChannel("skydive_v1", dcInit)
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                val state = dc.state()
                OverlayLog.i("DataChannel skydive_v1 state=$state (+${SystemClock.elapsedRealtime() - connectStartMs}ms)")
                isChannelOpen = state == DataChannel.State.OPEN
                if (isChannelOpen) {
                    onEvent(RtcEvent.ChannelOpen)
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer?) {
                if (buffer == null || buffer.binary) return
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                val text = String(bytes, StandardCharsets.UTF_8)
                handleServerMessage(text)
            }
        })
        dataChannel = dc

        val offerT0 = SystemClock.elapsedRealtime()
        val offer = createOffer(pc)
        setLocalDescription(pc, offer)
        withTimeoutOrNull(5000) { iceGatheringDone.await() }
        val localSdp = pc.localDescription?.description ?: error("Missing local SDP after ICE gathering")
        OverlayLog.i("Offer SDP ready in ${SystemClock.elapsedRealtime() - offerT0}ms (${localSdp.length} chars)")

        val hs = withContext(Dispatchers.IO) {
            val client = SkydiveApi.buildClient(proxyUrl)
            SkydiveApi.createSession(client, sdUrl, creds, localSdp, model = model)
        }
        sessionId = hs.sessionId
        OverlayLog.i(
            "Handshake HTTP 201 in ${hs.httpMs}ms session=${hs.sessionId} " +
                "(total +${SystemClock.elapsedRealtime() - connectStartMs}ms, H264_in_answer=${hs.answerSdp.contains("H264/90000")})",
        )
        logAnswerSummary(hs.answerSdp)

        val answer = SessionDescription(SessionDescription.Type.ANSWER, hs.answerSdp)
        setRemoteDescription(pc, answer)
        startStatsLoop(pc)
    }

    fun sendTextInstruction(text: String, includeAndroidContext: Boolean) {
        val dc = dataChannel ?: return
        if (dc.state() != DataChannel.State.OPEN) {
            OverlayLog.w("DataChannel not open; cannot send instruction")
            return
        }
        val payloadText = if (includeAndroidContext) {
            "$text\n\n[Client context] $ANDROID_SESSION_CONTEXT"
        } else {
            text
        }
        val msg = JSONObject()
            .put("type", "input.text.append")
            .put("event_id", "event_${UUID.randomUUID().toString().replace("-", "")}")
            .put("submission_id", UUID.randomUUID().toString())
            .put("text", payloadText)
            .put("source", "typed")
        sendDcText(msg.toString())
        OverlayLog.i("Sent input.text.append (chars=${text.length}, androidContext=$includeAndroidContext)")
    }

    fun sendCommandResults(results: List<JSONObject>) {
        val dc = dataChannel ?: return
        if (dc.state() != DataChannel.State.OPEN || results.isEmpty()) return
        val arr = JSONArray()
        for (r in results) arr.put(r)
        val msg = JSONObject()
            .put("type", "computer.command.results")
            .put("event_id", UUID.randomUUID().toString())
            .put("results", arr)
        sendDcText(msg.toString())
    }

    private fun sendDcText(payload: String) {
        val buf = ByteBuffer.wrap(payload.toByteArray(StandardCharsets.UTF_8))
        dataChannel?.send(DataChannel.Buffer(buf, false))
    }

    private fun handleServerMessage(raw: String) {
        val now = SystemClock.elapsedRealtime()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (val type = json.optString("type")) {
            "session.created" -> {
                sessionCreatedReceived = true
                OverlayLog.i("Event session.created (+${now - connectStartMs}ms since connect start)")
                onEvent(RtcEvent.SessionCreated(json, now))
                pendingInitialText?.let { text ->
                    pendingInitialText = null
                    sendTextInstruction(text, includeAndroidContext = true)
                }
            }
            "input.accepted" -> onEvent(RtcEvent.InputAccepted(json))
            "computer.commands" -> {
                val batchSeq = if (json.has("batch_seq")) json.optLong("batch_seq") else null
                val arr = json.optJSONArray("updates") ?: JSONArray()
                val updates = ArrayList<RemoteCommandUpdate>()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val op = item.optString("op", "")
                    if (op == "begin" || op == "delta" || op == "cancelled" || op == "cancel") {
                        continue
                    }
                    if (op.isNotEmpty() && op != "ready") continue
                    val cmd = item.optJSONObject("command") ?: continue
                    val commandId = item.optString("command_id", "")
                    val ntp = if (item.has("input_video_capture_ntp_ms")) {
                        item.optLong("input_video_capture_ntp_ms")
                    } else {
                        null
                    }
                    updates.add(RemoteCommandUpdate(commandId, op, ntp, cmd))
                }
                if (updates.isNotEmpty()) {
                    onEvent(RtcEvent.CommandBatch(batchSeq, updates, now))
                }
            }
            "computer.safety.started" -> onEvent(RtcEvent.Info("computer.safety.started"))
            "computer.safety.finished" -> onEvent(RtcEvent.Info("computer.safety.finished"))
            "error" -> {
                val err = json.optJSONObject("error") ?: json
                onEvent(RtcEvent.ServerError(err.optString("code").ifEmpty { null }, err.optString("message").ifEmpty { null }))
            }
            "closed" -> {
                OverlayLog.i("Event closed from server")
                onEvent(RtcEvent.ServerClosed)
            }
            "telemetry.report" -> {}
            else -> OverlayLog.i("Unhandled event type=$type")
        }
    }

    private fun preferH264Baseline(f: PeerConnectionFactory, pc: PeerConnection) {
        val caps = f.getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO) ?: return
        val h264Baseline = caps.codecs.filter {
            it.name.equals("H264", ignoreCase = true) &&
                it.parameters["profile-level-id"]?.equals("42e01f", ignoreCase = true) == true
        }
        val otherH264 = caps.codecs.filter {
            it.name.equals("H264", ignoreCase = true) && it !in h264Baseline
        }
        val rest = caps.codecs.filter { !it.name.equals("H264", ignoreCase = true) && !it.name.equals("rtx", ignoreCase = true) }
        if (h264Baseline.isNotEmpty()) {
            val ordered: List<RtpCapabilities.CodecCapability> = h264Baseline + otherH264 + rest
            for (t in pc.transceivers) {
                if (t.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO) {
                    t.setCodecPreferences(ordered)
                    OverlayLog.i("Video codec preference set: H264/42e01f first (${ordered.size} codecs)")
                }
            }
        }
    }

    private fun logAnswerSummary(sdp: String) {
        val candidates = sdp.lineSequence()
            .filter { it.startsWith("a=candidate:") }
            .map { line ->
                val cols = line.split(" ")
                val proto = cols.getOrNull(2) ?: "?"
                val ip = cols.getOrNull(4) ?: "?"
                val port = cols.getOrNull(5) ?: "?"
                val typIdx = cols.indexOf("typ")
                val typ = if (typIdx >= 0) cols.getOrNull(typIdx + 1) else "?"
                "$typ/$proto/$ip:$port"
            }
            .toList()
        val h264Lines = sdp.lineSequence()
            .filter { it.contains("H264/90000") || (it.startsWith("a=fmtp:") && it.contains("profile-level-id")) }
            .toList()
        OverlayLog.i("Answer candidates: ${candidates.joinToString(", ")}")
        OverlayLog.i("Answer H264 lines: ${h264Lines.joinToString(" | ")}")
    }

    private fun startStatsLoop(pc: PeerConnection) {
        statsJob?.cancel()
        var lastBytes = 0L
        var lastAt = SystemClock.elapsedRealtime()
        statsJob = scope.launch {
            while (isActive) {
                delay(5000)
                val currentPc = peerConnection ?: break
                if (currentPc !== pc) break
                currentPc.getStats { report ->
                    var outVideo = false
                    var encoder = ""
                    var fps = 0.0
                    var bytesSent = 0L
                    var framesSent = 0L
                    var frameW = 0L
                    var frameH = 0L
                    var rttMs = -1.0
                    for (s in report.statsMap.values) {
                        if (s.type == "outbound-rtp" && s.members["kind"] == "video") {
                            outVideo = true
                            encoder = s.members["encoderImplementation"]?.toString().orEmpty()
                            fps = (s.members["framesPerSecond"] as? Number)?.toDouble() ?: 0.0
                            bytesSent = (s.members["bytesSent"] as? Number)?.toLong() ?: 0L
                            framesSent = (s.members["framesSent"] as? Number)?.toLong() ?: 0L
                            frameW = (s.members["frameWidth"] as? Number)?.toLong() ?: 0L
                            frameH = (s.members["frameHeight"] as? Number)?.toLong() ?: 0L
                        }
                        if (s.type == "candidate-pair" && s.members["state"] == "succeeded") {
                            val rtt = (s.members["currentRoundTripTime"] as? Number)?.toDouble()
                            if (rtt != null) rttMs = rtt * 1000.0
                        }
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (outVideo) {
                        val kbps = (bytesSent - lastBytes) * 8.0 / (now - lastAt).coerceAtLeast(1)
                        OverlayLog.i(
                            "RTC video ${frameW}x${frameH} fps=${"%.1f".format(fps)} " +
                                "kbps=${"%.0f".format(kbps)} framesSent=$framesSent encoder=$encoder rtt=${"%.1f".format(rttMs)}ms",
                        )
                        lastBytes = bytesSent
                        lastAt = now
                    }
                }
            }
        }
    }

    private suspend fun createOffer(pc: PeerConnection): SessionDescription =
        suspendCancellableCoroutine { cont ->
            pc.createOffer(object : SdpObserver {
                override fun onCreateSuccess(desc: SessionDescription?) {
                    if (desc != null) cont.resume(desc) else cont.resumeWithException(IllegalStateException("null offer"))
                }

                override fun onCreateFailure(error: String?) {
                    cont.resumeWithException(IllegalStateException("createOffer failed: $error"))
                }

                override fun onSetSuccess() {}
                override fun onSetFailure(error: String?) {}
            }, MediaConstraints())
        }

    private suspend fun setLocalDescription(pc: PeerConnection, desc: SessionDescription) =
        suspendCancellableCoroutine<Unit> { cont ->
            pc.setLocalDescription(object : SdpObserver {
                override fun onSetSuccess() = cont.resume(Unit)
                override fun onSetFailure(error: String?) =
                    cont.resumeWithException(IllegalStateException("setLocalDescription failed: $error"))

                override fun onCreateSuccess(p0: SessionDescription?) {}
                override fun onCreateFailure(p0: String?) {}
            }, desc)
        }

    private suspend fun setRemoteDescription(pc: PeerConnection, desc: SessionDescription) =
        suspendCancellableCoroutine<Unit> { cont ->
            pc.setRemoteDescription(object : SdpObserver {
                override fun onSetSuccess() = cont.resume(Unit)
                override fun onSetFailure(error: String?) =
                    cont.resumeWithException(IllegalStateException("setRemoteDescription failed: $error"))

                override fun onCreateSuccess(p0: SessionDescription?) {}
                override fun onCreateFailure(p0: String?) {}
            }, desc)
        }

    private fun disconnectPeerOnly() {
        statsJob?.cancel()
        isChannelOpen = false
        runCatching { dataChannel?.dispose() }
        dataChannel = null
        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        peerConnection = null
    }

    fun close() {
        disconnectPeerOnly()
        runCatching { videoTrack?.dispose() }
        runCatching { audioTrack?.dispose() }
        runCatching { videoSource?.dispose() }
        runCatching { audioSource?.dispose() }
        videoTrack = null
        audioTrack = null
        videoSource = null
        audioSource = null
        runCatching { surfaceTextureHelper?.dispose() }
        surfaceTextureHelper = null
        runCatching { factory?.dispose() }
        factory = null
        runCatching { audioDeviceModule?.release() }
        audioDeviceModule = null
        runCatching { eglBase?.release() }
        eglBase = null
        scope.cancel()
    }
}

private class LoggingEncoderFactory(
    private val delegate: DefaultVideoEncoderFactory,
) : VideoEncoderFactory {
    override fun createEncoder(info: org.webrtc.VideoCodecInfo?): VideoEncoder? {
        val enc = delegate.createEncoder(info) ?: return null
        OverlayLog.i("VideoEncoder created for ${info?.name}")
        return object : VideoEncoder {
            override fun initEncode(settings: VideoEncoder.Settings?, callback: VideoEncoder.Callback?): VideoCodecStatus {
                OverlayLog.i(
                    "Encoder initEncode ${info?.name} ${settings?.width}x${settings?.height} " +
                        "startBitrate=${settings?.startBitrate}bps maxFps=${settings?.maxFramerate}",
                )
                return enc.initEncode(settings, callback)
            }

            override fun encode(frame: org.webrtc.VideoFrame?, encodeInfo: VideoEncoder.EncodeInfo?): VideoCodecStatus =
                enc.encode(frame, encodeInfo)

            override fun setRateAllocation(allocation: VideoEncoder.BitrateAllocation?, framerate: Int): VideoCodecStatus =
                enc.setRateAllocation(allocation, framerate)

            override fun getScalingSettings(): VideoEncoder.ScalingSettings = enc.scalingSettings
            override fun getImplementationName(): String = enc.implementationName
            override fun setRates(rcParameters: VideoEncoder.RateControlParameters?): VideoCodecStatus =
                enc.setRates(rcParameters)

            override fun getEncoderInfo(): VideoEncoder.EncoderInfo = enc.encoderInfo
            override fun release(): VideoCodecStatus = enc.release()
        }
    }

    override fun getSupportedCodecs(): Array<org.webrtc.VideoCodecInfo> = delegate.supportedCodecs
}
