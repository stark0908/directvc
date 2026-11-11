package com.directvc.ui

import android.Manifest
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.directvc.MainActivity
import com.directvc.app.DirectVcApplication
import com.directvc.call.*
import com.directvc.crypto.AndroidKeystoreIdentitySigner
import com.directvc.crypto.SoftwareIdentitySigner
import com.directvc.session.TestWebRtcEngine
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import org.webrtc.DataChannel

/** Only the hardware keystore is substituted; lifecycle callbacks and media/status code are real. */
@Implements(AndroidKeystoreIdentitySigner::class, isInAndroidSdk = false)
class ShadowIdentitySigner {
    private val signer = SoftwareIdentitySigner()
    @Implementation fun createKeyIfNeeded() = signer.createKeyIfNeeded()
    @Implementation fun getPublicKeyDer() = signer.publicKeyDer
    @Implementation fun sign(bytes: ByteArray) = signer.sign(bytes)
    @Implementation fun hasKey() = signer.hasKey()
    @Implementation fun deleteKey() = signer.deleteKey()
}

/** Bootstrap the Android activity without native EGL initialization or starting a network workflow. */
@Implements(MainActivity::class, isInAndroidSdk = false)
class ShadowMediaActivity : org.robolectric.shadows.ShadowActivity() {
    @RealObject private lateinit var activity: MainActivity
    @Implementation fun onCreate(bundle: Bundle?) {
        MethodHandles.privateLookupIn(MainActivity::class.java, MethodHandles.lookup())
            .findSpecial(AppCompatActivity::class.java, "onCreate",
                MethodType.methodType(Void.TYPE, Bundle::class.java), MainActivity::class.java)
            .invokeWithArguments(activity, bundle)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = DirectVcApplication::class,
    shadows = [ShadowIdentitySigner::class, ShadowMediaActivity::class])
class MainActivityMediaTest {
    @Test fun screenLockThenResumePublishesUnpausedVideoToPeer() {
        val app = RuntimeEnvironment.getApplication() as DirectVcApplication
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        val graph = app.graph
        // Seed an established call without creating native WebRTC resources.
        graph.javaClass.getDeclaredMethod("beginCallOwners").apply { isAccessible = true }.invoke(graph)
        graph.mediaController.begin("call", true)
        graph.mediaController.attachEngine("call", object : IWebRtcEngine by TestWebRtcEngine() {
            override val isCipherVerified = true
        })
        graph.mediaController.focus("call", true)
        // Lifecycle code obtains the call ID from the real controller.
        graph.callController.dispatch(CallEvent.AttachLive("call", 1))
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        MainActivity::class.java.getDeclaredField("currentUiState").apply { isAccessible = true }
            .set(activity, UiState.InCall())
        val messages = mutableListOf<JSONObject>()
        graph.dataChannelController.channelWrapper = object : IDataChannelWrapper {
            override fun state() = DataChannel.State.OPEN
            override fun send(buffer: DataChannel.Buffer): Boolean {
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                messages.add(JSONObject(String(bytes, Charsets.UTF_8)))
                return true
            }
            override fun registerObserver(observer: DataChannel.Observer) {}
            override fun unregisterObserver() {}
            override fun close() {}
        }
        messages.clear()
        fun lifecycle(name: String) {
            MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
        }
        lifecycle("onPause")
        assertFalse(graph.mediaController.state.cameraEnabled)
        assertTrue(messages.last { it.getString("t") == "video_paused" }.getBoolean("on"))
        lifecycle("onResume")
        assertTrue(graph.mediaController.state.cameraEnabled)
        assertFalse("Unlock must clear the peer's paused overlay",
            messages.last { it.getString("t") == "video_paused" }.getBoolean("on"))
    }
}
