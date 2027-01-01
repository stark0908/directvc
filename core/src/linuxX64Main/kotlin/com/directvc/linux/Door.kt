@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package com.directvc.linux

import com.directvc.call.ConnectionConfig
import com.directvc.door.dv_engine_config
import com.directvc.door.dv_platform
import com.directvc.log.DeviceLog
import com.directvc.media.AudioConfig
import com.directvc.common.typeName
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.CName
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.posix.CLOCK_BOOTTIME
import platform.posix.clock_gettime
import platform.posix.timespec

// The functions of door.h. Everything else in this package is ordinary Kotlin and can be tested without C++.

private class Running(val loop: MainLoop, val platform: LinuxPlatform, val app: LinuxApp)

private var running: Running? = null

/** Counts on while the laptop sleeps, as the phones' clock does. */
private fun elapsedMs(): Long = memScoped {
    val now = alloc<timespec>()
    clock_gettime(CLOCK_BOOTTIME, now.ptr)
    now.tv_sec * 1000 + now.tv_nsec / 1_000_000
}

@CName("dv_start")
fun dvStart(platform: CPointer<dv_platform>?, folder: CPointer<ByteVar>?, version: CPointer<ByteVar>?, debug: Int): Int {
    val c = platform?.pointed ?: return 0
    val path = folder?.toKString() ?: return 0
    if (running != null || !Files.makeFolder(path)) return 0
    val log = FileLog(path, debug != 0)
    DeviceLog.sink = log
    setUnhandledExceptionHook { error ->
        val place = error.getStackTrace().firstOrNull { "com.directvc" in it }?.substringAfter("com.directvc.")?.substringBefore(" ")
        DeviceLog.logAppCrash(error.typeName, place ?: "unknown", "", 0)
        DeviceLog.recordCrashTransitions()
    }
    DeviceLog.logAppStart(version?.toKString().orEmpty(), 0)
    val door = CDoor(c)
    val loop = MainLoop(door::wake, door::wakeAfter, ::elapsedMs)
    val linux = LinuxPlatform(door, door, loop, log, ::elapsedMs, FileStorage(path), KeyringSigner(door), debug != 0)
    val app = LinuxApp(linux, door)
    running = Running(loop, linux, app)
    app.start()
    return 1
}

@CName("dv_tick")
fun dvTick() = withApp { it.loop.tick() }

@CName("dv_action")
fun dvAction(json: CPointer<ByteVar>?) = withApp { it.app.onAction(json?.toKString().orEmpty()) }

@CName("dv_stop")
fun dvStop() {
    running?.app?.stop()
    running = null
}

@CName("dv_socket_event")
fun dvSocketEvent(id: Long, kind: Int, number: Int, text: CPointer<ByteVar>?) {
    val copy = text?.toKString().orEmpty()
    val now = running ?: return
    now.loop.post { now.platform.onSocketEvent(id, kind, number, copy) }
}

@CName("dv_engine_event")
fun dvEngineEvent(id: Long, kind: Int, request: Long, number: Int, extra: CPointer<ByteVar>?, text: CPointer<ByteVar>?) {
    val extraCopy = extra?.toKString().orEmpty()
    val copy = text?.toKString().orEmpty()
    val now = running ?: return
    now.loop.post { now.platform.onEngineEvent(id, kind, request, number, extraCopy, copy) }
}

private inline fun withApp(action: (Running) -> Unit) {
    val now = running ?: return
    action(now)
    now.app.showState()
}

private const val MAX_SECRET = 4096

/** Calls the C functions of [c]. */
private class CDoor(private val c: dv_platform) : AppDoor, EngineDoor, SecretStore {
    private val ctx get() = c.ctx
    private fun Int.ok() = this != 0
    private val Boolean.int get() = if (this) 1 else 0

    fun wake() { c.wake!!(ctx) }
    fun wakeAfter(ms: Long) { c.wake_after!!(ctx, ms) }

    override fun openSocket(id: Long, url: String) = memScoped { c.socket_open!!(ctx, id, url.cstr.ptr) }
    override fun send(id: Long, text: String): Boolean = memScoped { c.socket_send!!(ctx, id, text.cstr.ptr).ok() }
    override fun closeSocket(id: Long, code: Int, reason: String) = memScoped { c.socket_close!!(ctx, id, code, reason.cstr.ptr) }
    override fun cancelSocket(id: Long) { c.socket_cancel!!(ctx, id) }

    override fun load(): String? = memScoped {
        val out = allocArray<ByteVar>(MAX_SECRET)
        when (val size = c.secret_load!!(ctx, out, MAX_SECRET)) {
            0 -> null
            in 1 until MAX_SECRET -> out.toKString()
            else -> throw IllegalStateException("Keyring answer $size")
        }
    }
    override fun save(text: String): Boolean = memScoped { c.secret_save!!(ctx, text.cstr.ptr).ok() }
    override fun delete(): Boolean = c.secret_delete!!(ctx).ok()

    override fun show(name: String, json: String) = memScoped { c.show!!(ctx, name.cstr.ptr, json.cstr.ptr) }
    override fun chime() { c.chime!!(ctx) }
    override fun inCall(running: Boolean) { c.in_call!!(ctx, running.int) }

    override fun open(id: Long, offerer: Boolean) = memScoped {
        val config = alloc<dv_engine_config>()
        config.stun_servers = ConnectionConfig.STUN_SERVERS.joinToString(" ").cstr.ptr
        config.field_trials = ConnectionConfig.FIELD_TRIALS.cstr.ptr
        config.candidate_pool_size = ConnectionConfig.CANDIDATE_POOL_SIZE
        config.max_ipv6_networks = ConnectionConfig.MAX_IPV6_NETWORKS
        config.receiving_timeout_ms = ConnectionConfig.RECEIVING_TIMEOUT_MS
        config.backup_ping_interval_ms = ConnectionConfig.BACKUP_PING_INTERVAL_MS
        config.audio_bitrate = AudioConfig.BITRATE_BPS
        config.audio_priority = ConnectionConfig.AUDIO_PRIORITY
        c.engine_open!!(ctx, id, offerer.int, config.ptr).ok()
    }
    override fun close(id: Long) { c.engine_close!!(ctx, id) }
    override fun show(id: Long) { c.engine_show!!(ctx, id) }
    override fun create(id: Long, request: Long, offer: Boolean, iceRestart: Boolean) { c.engine_create!!(ctx, id, request, offer.int, iceRestart.int) }
    override fun describe(id: Long, request: Long, local: Boolean, offer: Boolean, sdp: String) =
        memScoped { c.engine_describe!!(ctx, id, request, local.int, offer.int, sdp.cstr.ptr) }
    override fun candidate(id: Long, mid: String, mline: Int, candidate: String) =
        memScoped { c.engine_candidate!!(ctx, id, mid.cstr.ptr, mline, candidate.cstr.ptr) }
    override fun sendMessage(id: Long, text: String): Boolean = memScoped { c.engine_send!!(ctx, id, text.cstr.ptr).ok() }
    override fun audio(id: Long, on: Boolean) { c.engine_audio!!(ctx, id, on.int) }
    override fun video(id: Long, on: Boolean) { c.engine_video!!(ctx, id, on.int) }
    override fun source(id: Long, source: Int, width: Int, height: Int, fps: Int) { c.engine_source!!(ctx, id, source, width, height, fps) }
    override fun nextCamera(id: Long) { c.engine_next_camera!!(ctx, id) }
    override fun pickScreen(id: Long, on: Boolean) { c.engine_pick_screen!!(ctx, id, on.int) }
    override fun output(id: Long, width: Int, height: Int, fps: Int) { c.engine_output!!(ctx, id, width, height, fps) }
    override fun bitrate(id: Long, min: Int, start: Int, max: Int) = c.engine_bitrate!!(ctx, id, min, start, max).ok()
    override fun sender(id: Long, min: Int, max: Int, fps: Int) = c.engine_sender!!(ctx, id, min, max, fps).ok()
    override fun keyframe(id: Long) { c.engine_keyframe!!(ctx, id) }
    override fun stats(id: Long, request: Long) { c.engine_stats!!(ctx, id, request) }
}
