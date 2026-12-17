package com.freewatchnav.app

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

class IncomingLinkActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val raw = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }

        val forward = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (!raw.isNullOrBlank()) {
                putExtra(MainActivity.EXTRA_INCOMING_QUERY, raw)
            }
        }
        startActivity(forward)
        finish()
    }
}
