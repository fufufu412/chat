package com.example.chat.ui.chat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.chat.R
import com.example.chat.core.response.LocationInfo
import com.example.chat.infra.cache.ContactCache
import com.example.chat.infra.cache.LocationCache
import com.example.chat.infra.location.LocationManager
import com.example.chat.infra.service.VoiceAssistantService
import com.example.chat.infra.storage.SecureStorage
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

    @Inject
    lateinit var secureStorage: SecureStorage

    companion object {
        private const val LOCATION_PERMISSION_REQUEST_CODE = 1001
        private const val TAG = "SplashActivity"
    }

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

        // 预加载唤醒词模型（如果语音唤醒功能已开启）
        if (secureStorage.wakeWordEnabled) {
            Log.i(TAG, "语音唤醒已开启，预加载模型")
            VoiceAssistantService.preload(this)
        }

        // 检查并请求定位权限
        if (checkLocationPermission()) {
            // 已有权限，进行定位
            startLocationUpdate()
        } else {
            // 请求权限
            requestLocationPermission()
        }

        // Navigate after 2 seconds
        Handler(Looper.getMainLooper()).postDelayed({
            ThinkingAnimationHelper.stopAnimation(animationView)
            navigateToRoleConfig()
        }, 2000)
    }

    /**
     * 检查是否有定位权限
     */
    private fun checkLocationPermission(): Boolean {
        val fineLocation = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseLocation = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fineLocation || coarseLocation
    }

    /**
     * 请求定位权限
     */
    private fun requestLocationPermission() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ),
            LOCATION_PERMISSION_REQUEST_CODE
        )
    }

    /**
     * 权限请求结果回调
     */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == LOCATION_PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                // 权限授予成功，进行定位
                Log.d(TAG, "Location permission granted")
                startLocationUpdate()
            } else {
                Log.w(TAG, "Location permission denied")
            }
        }
    }

    /**
     * 开始定位
     */
    private fun startLocationUpdate() {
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
                    Log.d(TAG, "Location cached: ${locationInfo.address}, lat=${locationInfo.latitude}, lng=${locationInfo.longitude}")
                } else {
                    Log.w(TAG, "Location failed: errorCode=${location?.errorCode}, errorInfo=${location?.errorInfo}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Location exception: ${e.message}")
            }
        }
    }

    private fun navigateToRoleConfig() {
        startActivity(Intent(this, RoleConfigActivity::class.java))
        finish()
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
    }
}