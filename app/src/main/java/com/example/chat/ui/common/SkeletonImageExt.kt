package com.example.chat.ui.common

import android.graphics.drawable.GradientDrawable
import android.view.animation.AnimationUtils
import android.widget.ImageView
import androidx.annotation.DrawableRes
import coil.load
import coil.transform.Transformation
import com.example.chat.R

/**
 * 带骨架屏（shimmer）过渡的 [ImageView] 图片加载扩展。
 *
 * <p>背景：项目里已经有
 * <ul>
 *   <li>`R.drawable.skeleton_background` — 双层绿调骨架色（带微对比）</li>
 *   <li>`R.anim.skeleton_shimmer` — 1 秒 alpha 0.3 ↔ 1.0 reverse 循环</li>
 * </ul>
 * 在 [ChatActivity] / [com.example.chat.ui.chat.adapter.MCPAppMessageViewHolder] 里
 * 的做法是给 ViewGroup 子 View 启动 shimmer。这里针对单张 ImageView 做了封装：
 *
 * <p>使用：
 * ```
 * imageView.loadWithSkeleton(url)
 * imageAvatar.loadWithSkeleton(file, circular = true)
 * // 背景图场景：传 BlurTransformation 渲染模糊版
 * imageBackgroundBlur.loadWithSkeleton(file, transformation = BlurTransformation(context, 20, 4))
 * ```
 *
 * <p>实现要点：
 * <ul>
 *   <li>占位背景直接挂在 ImageView 上，避免引入额外 FrameLayout</li>
 *   <li>圆形场景用 `GradientDrawable(OVAL)`，与 `CircleCropTransformation` 形状一致</li>
 *   <li>加载成功/失败都用 `crossfade(true)` 走原本的渐入，再清掉骨架背景和动画</li>
 *   <li>每次新 load 会清掉上一次残留的 skeleton（list 复用场景）</li>
 * </ul>
 */
fun ImageView.loadWithSkeleton(
    data: Any?,
    circular: Boolean = false,
    @DrawableRes errorDrawable: Int = R.drawable.icon,
    transformation: Transformation? = null
) {
    // 1. 清理上一次残留（RecyclerView item 复用场景）
    clearAnimation()
    setBackgroundResource(R.drawable.skeleton_background)
    setImageDrawable(null)

    // 2. 圆形场景用圆形 skeleton，否则用方块 skeleton
    if (circular) {
        // 临时把 background 换成 OVAL 形状的 skeleton
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xFFE8E6E3.toInt())
        }
        background = circle
    }

    // 3. 启动 shimmer 动画
    val anim = AnimationUtils.loadAnimation(context, R.anim.skeleton_shimmer)
    startAnimation(anim)

    // 4. 真正加载图片
    load(data) {
        crossfade(true)
        if (transformation != null) {
            transformations(transformation)
        }
        placeholder(
            if (circular) {
                GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFFE8E6E3.toInt())
                }
            } else {
                android.graphics.drawable.ColorDrawable(0xFFE8E6E3.toInt())
            }
        )
        error(errorDrawable)
        listener(
            onSuccess = { _, _ ->
                // 加载成功：清掉 skeleton 背景和动画
                clearAnimation()
                background = null
            },
            onError = { _, _ ->
                // 加载失败：保留 errorDrawable，骨架也清掉
                clearAnimation()
                background = null
            },
            onCancel = {
                clearAnimation()
                background = null
            }
        )
    }
}
