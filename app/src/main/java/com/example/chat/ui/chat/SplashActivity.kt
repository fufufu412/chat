package com.example.chat.ui.chat

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.infra.cache.ContactCache
import com.example.chat.ui.role.RoleConfigActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class SplashActivity : AppCompatActivity() {

    @Inject
    lateinit var contactCache: ContactCache

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        val animationView = findViewById<ImageView>(R.id.splashAnimation)

        // Load frames synchronously (this is fine for SplashScreen which has 2 seconds to load)
        ThinkingAnimationHelper.loadFramesSync(this)
        ThinkingAnimationHelper.startAnimation(animationView)

        // Preload contact list in background
        lifecycleScope.launch {
            contactCache.preloadContacts()
            // Preload emoji stickers to cache
            EmojiStickerLoader.preloadAllStickers(this@SplashActivity)
        }

        // Navigate after 2 seconds
        Handler(Looper.getMainLooper()).postDelayed({
            ThinkingAnimationHelper.stopAnimation(animationView)
            navigateToRoleConfig()
        }, 2000)
    }

    private fun navigateToRoleConfig() {
        startActivity(Intent(this, RoleConfigActivity::class.java))
        finish()
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }
}