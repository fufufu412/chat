package com.example.chat.ui.common

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.renderscript.Allocation
import android.renderscript.Element
import android.renderscript.RenderScript
import android.renderscript.ScriptIntrinsicBlur
import coil.size.Size
import coil.transform.Transformation

/**
 * 简单 Box Blur [Transformation]，用于把背景图渲染成模糊版。
 *
 * <p>为什么不用 `coil.transform.BlurTransformation`：
 * Coil 2.x 把 BlurTransformation 移到了 `io.coil-kt:coil-transformations` 独立 artifact 里，
 * 默认 `coil-base` 不带。为了避免再引一个依赖，直接自己实现一个轻量版。
 *
 * <p>实现说明：
 * <ul>
 *   <li>先按 `sampling` 降采样（节省 CPU / 内存），再对缩小后的 bitmap 做模糊</li>
 *   <li>Android 8 以下用 RenderScript（已废弃但还能跑），API 26+ 走 `RenderEffect` 不太合适
 *   在 Transformation 里（需要 `ImageView` 已经 attach 到 window 才能生效），所以统一走 RenderScript
 *   + 降采样这条路径</li>
 *   <li>`radius` 控制模糊强度，建议 10~25</li>
 * </ul>
 *
 * <p>使用：
 * ```
 * imageBackgroundBlur.loadWithSkeleton(file, transformation = BoxBlurTransformation(context, 20, 4))
 * ```
 */
class BoxBlurTransformation(
    private val context: android.content.Context,
    private val radius: Int = 20,
    private val sampling: Int = 4
) : Transformation {

    override val cacheKey: String = "box-blur-$radius-$sampling"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val width = input.width / sampling
        val height = input.height / sampling
        if (width <= 0 || height <= 0) return input

        val scaled = Bitmap.createScaledBitmap(input, width, height, true)
        val blurred = blur(scaled)
        if (blurred !== scaled) scaled.recycle()
        return blurred
    }

    @Suppress("DEPRECATION")
    private fun blur(bitmap: Bitmap): Bitmap {
        val rs = RenderScript.create(context)
        return try {
            val output = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            val allocIn = Allocation.createFromBitmap(rs, bitmap)
            val allocOut = Allocation.createFromBitmap(rs, output)
            val script = ScriptIntrinsicBlur.create(rs, Element.U8_4(rs))
            script.setRadius(radius.coerceIn(1, 25).toFloat())
            script.setInput(allocIn)
            script.forEach(allocOut)
            allocOut.copyTo(output)
            output
        } finally {
            rs.destroy()
        }
    }
}
