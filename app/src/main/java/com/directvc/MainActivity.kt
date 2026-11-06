package com.directvc

import android.media.AudioManager
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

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
    }
}
