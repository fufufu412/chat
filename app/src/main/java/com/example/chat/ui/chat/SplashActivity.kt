package com.example.chat.ui.chat

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.core.response.LocationInfo
import com.example.chat.infra.cache.ContactCache
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.location.LocationManager
import com.example.chat.ui.role.RoleConfigActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class SplashActivity : AppCompatActivity() {

    @Inject
    lateinit var contactCache: ContactCache

    @Inject
    lateinit var locationCache: LocationCache

    @Inject
    lateinit var locationManager: LocationManager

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

        // 在后台进行一次定位，缓存位置信息
        lifecycleScope.launch {
            try {
                val location = locationManager.getCurrentLocation(timeoutMs = 10000)
                if (location != null && location.errorCode == 0) {
                    val locationInfo = LocationInfo(
                        latitude = location.latitude,
                        longitude = location.longitude,
                        address = locationManager.getAddressDescription(location),
                        city = location.city
                    )
                    locationCache.cacheLocation(locationInfo)
                    Log.d("SplashActivity", "Location cached: ${locationInfo.address}, lat=${locationInfo.latitude}, lng=${locationInfo.longitude}")
                } else {
                    Log.w("SplashActivity", "Location failed: errorCode=${location?.errorCode}, errorInfo=${location?.errorInfo}")
                }
            } catch (e: Exception) {
                Log.e("SplashActivity", "Location exception: ${e.message}")
            }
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