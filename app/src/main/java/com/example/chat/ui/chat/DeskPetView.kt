package com.example.chat.ui.chat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Desk pet view with sprite animation support.
 * Displays frames in sequence to create animation effect.
 * Supports click and drag interactions.
 */
class DeskPetView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    // Frame resources - user should provide these
    private var frameResIds: IntArray = intArrayOf()

    // Loaded bitmaps
    private val frames = mutableListOf<Bitmap?>()
    private var loadingJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main)

    // Animation state
    private var currentFrame = 0
    private var isAnimating = false
    private val frameDuration = 114L // ms per frame (35 frames in 4 seconds)

    // Position tracking for drag
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var petX = 0f
    private var petY = 0f

    // Click detection
    private var isDragging = false
    private val clickThreshold = 10f

    // Animation handler
    private val handler = Handler(Looper.getMainLooper())
    private val frameRunnable = object : Runnable {
        override fun run() {
            if (isAnimating && frames.isNotEmpty()) {
                // Advance to next valid frame (skip null frames)
                do {
                    currentFrame = (currentFrame + 1) % frames.size
                } while (frames.getOrNull(currentFrame) == null && frames.any { it != null })

                invalidate()
                handler.postDelayed(this, frameDuration)
            }
        }
    }

    // Click listener
    var onPetClickListener: (() -> Unit)? = null

    init {
        // Set default position
        petX = 100f
        petY = 100f
        isClickable = true
        isFocusable = true
    }

    /**
     * Set the frame resource IDs for animation.
     * @param resIds array of drawable resource IDs for each frame
     */
    fun setFrames(resIds: IntArray) {
        frameResIds = resIds
        loadingJob?.cancel()
        loadingJob = scope.launch {
            withContext(Dispatchers.IO) {
                frames.clear()
                for (resId in resIds) {
                    if (resId != 0) {
                        try {
                            val bitmap = BitmapFactory.decodeResource(context.resources, resId)
                            frames.add(bitmap)
                        } catch (e: Exception) {
                            frames.add(null)
                        }
                    } else {
                        frames.add(null)
                    }
                }
            }
            if (frames.isNotEmpty()) {
                startAnimation()
            }
        }
    }

    /**
     * Start the animation loop
     */
    fun startAnimation() {
        if (!isAnimating && frames.isNotEmpty()) {
            isAnimating = true
            handler.post(frameRunnable)
        }
    }

    /**
     * Stop the animation loop
     */
    fun stopAnimation() {
        isAnimating = false
        handler.removeCallbacks(frameRunnable)
    }

    /**
     * Pause animation (keeps current frame)
     */
    fun pauseAnimation() {
        isAnimating = false
        handler.removeCallbacks(frameRunnable)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val defaultWidth = 150.dpToPx()
        val defaultHeight = 150.dpToPx()

        val width = resolveSize(defaultWidth, widthMeasureSpec)
        val height = resolveSize(defaultHeight, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        // Find a valid frame to draw (prefer current, fallback to first valid)
        val bitmap = frames.getOrNull(currentFrame) ?: frames.firstOrNull { it != null }
        bitmap?.let {
            // Scale bitmap to fit view while maintaining aspect ratio
            val scaledBitmap = scaleBitmapToFit(it, width, height)
            val left = (width - scaledBitmap.width) / 2f
            val top = (height - scaledBitmap.height) / 2f
            canvas.drawBitmap(scaledBitmap, left, top, null)
        }
    }

    private fun scaleBitmapToFit(bitmap: Bitmap, viewWidth: Int, viewHeight: Int): Bitmap {
        val ratio = minOf(
            viewWidth.toFloat() / bitmap.width,
            viewHeight.toFloat() / bitmap.height
        )
        val newWidth = (bitmap.width * ratio).toInt()
        val newHeight = (bitmap.height * ratio).toInt()
        return Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                return true
            }
            MotionEvent.ACTION_UP -> {
                onPetClickListener?.invoke()
                performClick()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    fun setPosition(x: Float, y: Float) {
        petX = x
        petY = y
        this.x = x
        this.y = y
    }

    private fun Int.dpToPx(): Int {
        return (this * context.resources.displayMetrics.density).toInt()
    }
}
