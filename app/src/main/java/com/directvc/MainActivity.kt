package com.directvc

import android.media.AudioManager
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.webrtc.SurfaceViewRenderer

class MainActivity : AppCompatActivity() {

    lateinit var remoteVideoView: SurfaceViewRenderer
    lateinit var localVideoView: SurfaceViewRenderer
    lateinit var waitingLayout: LinearLayout
    lateinit var tvStatus: TextView
    lateinit var tvSubstatus: TextView
    lateinit var btnAction: Button
    lateinit var tvScreenShareIndicator: TextView

    lateinit var controlsLayout: LinearLayout
    lateinit var btnMic: ImageButton
    lateinit var btnCamera: ImageButton
    lateinit var btnSwitchCamera: ImageButton
    lateinit var btnScreenShare: ImageButton
    lateinit var btnEndCall: ImageButton

    // Pairing container
    lateinit var pairingContainer: LinearLayout
    lateinit var etServerUrl: EditText
    lateinit var btnPair: Button
    lateinit var tvPairingCode: TextView
    lateinit var btnMatch: Button
    lateinit var btnResetPairing: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Section 3.4: FLAG_SECURE to prevent OS-level screen leaks and task switcher snapshots
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        // Section 2.4: Keep screen on while waiting or during call
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Section 2.4: Volume keys control call volume
        volumeControlStream = AudioManager.STREAM_VOICE_CALL

        setContentView(R.layout.activity_main)

        bindViews()
    }

    private fun bindViews() {
        remoteVideoView = findViewById(R.id.remote_video_view)
        localVideoView = findViewById(R.id.local_video_view)
        waitingLayout = findViewById(R.id.waiting_layout)
        tvStatus = findViewById(R.id.tv_status)
        tvSubstatus = findViewById(R.id.tv_substatus)
        btnAction = findViewById(R.id.btn_action)
        tvScreenShareIndicator = findViewById(R.id.tv_screen_share_indicator)

        controlsLayout = findViewById(R.id.controls_layout)
        btnMic = findViewById(R.id.btn_mic)
        btnCamera = findViewById(R.id.btn_camera)
        btnSwitchCamera = findViewById(R.id.btn_switch_camera)
        btnScreenShare = findViewById(R.id.btn_screen_share)
        btnEndCall = findViewById(R.id.btn_end_call)

        pairingContainer = findViewById(R.id.pairing_container)
        etServerUrl = findViewById(R.id.et_server_url)
        btnPair = findViewById(R.id.btn_pair)
        tvPairingCode = findViewById(R.id.tv_pairing_code)
        btnMatch = findViewById(R.id.btn_match)
        btnResetPairing = findViewById(R.id.btn_reset_pairing)

        // End Call button closes app and cuts hardware instantly (Section 1.1 & 2.1)
        btnEndCall.setOnClickListener {
            finish()
        }
    }

    fun showWaitingState(message: String, submessage: String? = null) {
        runOnUiThread {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            remoteVideoView.visibility = View.GONE
            localVideoView.visibility = View.GONE
            btnAction.visibility = View.GONE
            pairingContainer.visibility = View.GONE

            tvStatus.text = message
            if (submessage != null) {
                tvSubstatus.text = submessage
                tvSubstatus.visibility = View.VISIBLE
            } else {
                tvSubstatus.visibility = View.GONE
            }
        }
    }

    fun showActiveCallState() {
        runOnUiThread {
            waitingLayout.visibility = View.GONE
            controlsLayout.visibility = View.VISIBLE
            remoteVideoView.visibility = View.VISIBLE
            localVideoView.visibility = View.VISIBLE
        }
    }

    fun showTimedOutOrFailedState(title: String, reason: String?, actionText: String, onAction: () -> Unit) {
        runOnUiThread {
            waitingLayout.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE
            tvStatus.text = title
            if (reason != null) {
                tvSubstatus.text = reason
                tvSubstatus.visibility = View.VISIBLE
            } else {
                tvSubstatus.visibility = View.GONE
            }
            btnAction.text = actionText
            btnAction.visibility = View.VISIBLE
            btnAction.setOnClickListener { onAction() }
        }
    }

    fun showPairingState(code: String?, onMatch: (() -> Unit)?, onStartPair: (() -> Unit)?) {
        runOnUiThread {
            waitingLayout.visibility = View.VISIBLE
            pairingContainer.visibility = View.VISIBLE
            controlsLayout.visibility = View.GONE

            if (code != null) {
                tvStatus.text = "Compare 8-digit Code"
                tvSubstatus.text = "Compare code on live voice call before tapping Match"
                tvSubstatus.visibility = View.VISIBLE
                tvPairingCode.text = code
                tvPairingCode.visibility = View.VISIBLE
                btnMatch.visibility = View.VISIBLE
                btnMatch.setOnClickListener { onMatch?.invoke() }
                btnPair.visibility = View.GONE
            } else {
                tvStatus.text = "Pair New Device"
                tvPairingCode.visibility = View.GONE
                btnMatch.visibility = View.GONE
                btnPair.visibility = View.VISIBLE
                btnPair.setOnClickListener { onStartPair?.invoke() }
            }
        }
    }
}
