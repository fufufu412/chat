package com.example.chat.ui.settings.widget

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import com.example.chat.infra.storage.DailyTokenUsage
import com.example.chat.infra.storage.HourlyTokenUsage
import java.text.NumberFormat
import java.util.Locale

/**
 * Token 用量折线图 - 莫兰迪精致风格
 *
 * 设计特点：
 * - 渐变填充区域（从主色到透明）
 * - 平滑曲线（贝塞尔曲线）
 * - 精致的数据点（带光晕效果）
 * - 动态显示峰值点和标注
 * - Y轴自适应范围
 */
class TokenLineChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    /** 图表显示模式 */
    enum class ChartMode {
        DAILY,   // 按天显示
        HOURLY   // 按小时显示
    }

    /** 每日用量数据列表 */
    var data: List<DailyTokenUsage> = emptyList()
        set(value) {
            field = value
            chartMode = ChartMode.DAILY
            // 转换为统一内部数据
            chartData = value.map { ChartDataPoint(it.date, it.timestamp, it.totalTokens) }
            calculateStats()
            createGradient()
            invalidate()
        }

    /** 设置按小时数据 */
    fun setHourlyData(hourlyData: List<HourlyTokenUsage>) {
        chartMode = ChartMode.HOURLY
        chartData = hourlyData.map { ChartDataPoint(it.hour, it.timestamp, it.totalTokens) }
        calculateStats()
        createGradient()
        invalidate()
    }

    /** 统一数据点 */
    private data class ChartDataPoint(
        val label: String,      // X轴标签（"MM-dd" 或 "HH:00"）
        val timestamp: Long,    // 排序用时间戳
        val totalTokens: Long   // 用量
    )

    private var chartMode = ChartMode.DAILY
    private var chartData: List<ChartDataPoint> = emptyList()

    private val numberFormat = NumberFormat.getNumberInstance(Locale.getDefault())
    private val density = resources.displayMetrics.density

    // 统计数据
    private var maxTokens = 0L
    private var minTokens = 0L
    private var avgTokens = 0L
    private var peakIndex = 0

    // 莫兰迪色系
    private val primaryColor = 0xFF8B9A82.toInt()       // 雾绿主色
    private val primaryLightColor = 0xFFA8B89F.toInt()  // 雾绿浅色
    private val accentColor = 0xFFC4A484.toInt()        // 暖杏强调色
    private val textSecondaryColor = 0xFF8A8A8A.toInt() // 次文字
    private val dividerColor = 0xFFE8E6E3.toInt()       // 分割线

    // 渐变填充
    private var fillGradient: LinearGradient? = null

    // 绘制工具
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = primaryColor
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = primaryColor
    }

    private val pointGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = primaryColor
        alpha = 50
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = dividerColor
        pathEffect = DashPathEffect(floatArrayOf(4f * density, 4f * density), 0f)
    }

    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = dividerColor
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textSize = 10f * density
        color = textSecondaryColor
        textAlign = Paint.Align.RIGHT
    }

    private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textSize = 10f * density
        color = textSecondaryColor
        textAlign = Paint.Align.CENTER
    }

    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * density
        color = primaryColor
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val peakValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * density
        color = accentColor
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val linePath = Path()
    private val fillPath = Path()

    // 尺寸 - 调整间距避免重叠
    private val paddingLeftValue = 44f * density    // Y轴标签空间
    private val paddingRightValue = 12f * density
    private val paddingTopValue = 20f * density     // 顶部留白（顶部数值标签空间）
    private val paddingBottomValue = 40f * density  // 底部留白（日期标签 + 统计摘要空间）
    private val pointRadiusValue = 5f * density
    private val glowRadius = 12f * density

    private fun calculateStats() {
        if (chartData.isEmpty()) {
            maxTokens = 0L
            minTokens = 0L
            avgTokens = 0L
            peakIndex = 0
            return
        }

        maxTokens = chartData.maxOf { it.totalTokens }
        minTokens = chartData.minOf { it.totalTokens }
        avgTokens = chartData.sumOf { it.totalTokens } / chartData.size
        peakIndex = chartData.indexOfFirst { it.totalTokens == maxTokens }

        // Y轴范围：最大值的 1.2 倍，最小值保持一个合理的下限
        val yMax = (maxTokens * 1.2f).toLong()
        maxTokens = maxOf(yMax, 1000L)
        minTokens = 0L
    }

    private fun createGradient() {
        if (width > 0 && height > 0) {
            val chartTop = paddingTopValue
            val chartBottom = height - paddingBottomValue
            fillGradient = LinearGradient(
                0f, chartTop,
                0f, chartBottom,
                primaryLightColor,
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            fillPaint.shader = fillGradient
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        createGradient()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val width = width.toFloat()
        val height = height.toFloat()
        val chartWidth = width - paddingLeftValue - paddingRightValue
        val chartHeight = height - paddingTopValue - paddingBottomValue

        // 无数据时显示空状态
        if (chartData.isEmpty()) {
            val emptyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 14f * density
                color = textSecondaryColor
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("暂无统计数据", width / 2f, height / 2f, emptyTextPaint)
            return
        }

        // 绘制 Y 轴
        canvas.drawLine(paddingLeftValue, paddingTopValue, paddingLeftValue, height - paddingBottomValue, axisPaint)

        // 绘制网格线和 Y 轴刻度
        val gridCount = 4
        for (i in 0..gridCount) {
            val y = paddingTopValue + chartHeight * i / gridCount
            // 虚线网格
            canvas.drawLine(paddingLeftValue, y, width - paddingRightValue, y, gridPaint)

            // Y 轴刻度值（只在左侧显示，避免与图表重叠）
            val value = maxTokens - (maxTokens - minTokens) * i / gridCount
            val valueText = formatCompactValue(value)
            canvas.drawText(valueText, paddingLeftValue - 6f * density, y + 4f * density, labelPaint)
        }

        // 计算数据点坐标
        val points = mutableListOf<Pair<Float, Float>>()
        val xStep = if (chartData.size > 1) chartWidth / (chartData.size - 1) else chartWidth / 2

        chartData.forEachIndexed { index, dataPoint ->
            val x = paddingLeftValue + index * xStep
            val yRatio = if (maxTokens > minTokens) {
                (dataPoint.totalTokens - minTokens).toFloat() / (maxTokens - minTokens).toFloat()
            } else 0.5f
            val y = paddingTopValue + chartHeight * (1f - yRatio)
            points.add(Pair(x, y))
        }

        // 绘制填充区域（渐变）
        if (points.size >= 2) {
            fillPath.reset()
            fillPath.moveTo(points.first().first, height - paddingBottomValue)

            // 使用贝塞尔曲线平滑
            for (i in 0 until points.size - 1) {
                val p0 = points[i]
                val p1 = points[i + 1]
                val midX = (p0.first + p1.first) / 2
                fillPath.lineTo(p0.first, p0.second)
                fillPath.cubicTo(
                    midX, p0.second,
                    midX, p1.second,
                    p1.first, p1.second
                )
            }
            fillPath.lineTo(points.last().first, height - paddingBottomValue)
            fillPath.close()
            canvas.drawPath(fillPath, fillPaint)
        }

        // 绘制折线（贝塞尔曲线）
        if (points.size >= 2) {
            linePath.reset()
            linePath.moveTo(points.first().first, points.first().second)

            for (i in 0 until points.size - 1) {
                val p0 = points[i]
                val p1 = points[i + 1]
                val midX = (p0.first + p1.first) / 2
                linePath.cubicTo(
                    midX, p0.second,
                    midX, p1.second,
                    p1.first, p1.second
                )
            }
            canvas.drawPath(linePath, linePaint)
        }

        // 绘制数据点
        points.forEachIndexed { index, (x, y) ->
            val dataPoint = chartData[index]
            val isPeak = index == peakIndex && maxTokens > 0

            // 光晕效果（所有点都有轻微光晕）
            canvas.drawCircle(x, y, glowRadius, pointGlowPaint)

            // 数据点（峰值点用强调色）
            val pointColor = if (isPeak) accentColor else primaryColor
            pointPaint.color = pointColor
            canvas.drawCircle(x, y, pointRadiusValue, pointPaint)

            // 白色描边（让点更突出）
            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f * density
                color = Color.WHITE
            }
            canvas.drawCircle(x, y, pointRadiusValue, strokePaint)

            // 显示数值（峰值点必显示，其他点在数据少时显示）
            if (isPeak || chartData.size <= 5) {
                val valueText = formatCompactValue(dataPoint.totalTokens)
                val textY = y - 14f * density
                val paint = if (isPeak) peakValuePaint else valuePaint
                paint.color = if (isPeak) accentColor else primaryColor
                canvas.drawText(valueText, x, textY, paint)
            }
        }

        // 绘制 X 轴标签
        drawXAxisLabels(canvas, xStep, width, height)

        // 绘制底部统计摘要
        drawStatsSummary(canvas, width, height)
    }

    /**
     * 绘制 X 轴标签，根据模式选择不同的显示策略
     */
    private fun drawXAxisLabels(canvas: Canvas, xStep: Float, width: Float, height: Float) {
        when (chartMode) {
            ChartMode.HOURLY -> {
                // 按小时模式：每3小时显示一个标签，始终显示首尾
                chartData.forEachIndexed { index, dataPoint ->
                    val x = paddingLeftValue + index * xStep
                    val hourNum = dataPoint.label.removeSuffix(":00").toIntOrNull() ?: 0
                    val shouldShow = index == 0 ||
                            index == chartData.size - 1 ||
                            hourNum % 3 == 0
                    if (shouldShow) {
                        canvas.drawText(dataPoint.label, x, height - paddingBottomValue + 18f * density, datePaint)
                    }
                }
            }
            ChartMode.DAILY -> {
                // 按天模式：隔一个显示，避免拥挤
                chartData.forEachIndexed { index, dataPoint ->
                    val x = paddingLeftValue + index * xStep
                    if (chartData.size <= 7 || index % 2 == 0 || index == chartData.size - 1) {
                        canvas.drawText(dataPoint.label, x, height - paddingBottomValue + 18f * density, datePaint)
                    }
                }
            }
        }
    }

    private fun drawStatsSummary(canvas: Canvas, width: Float, height: Float) {
        val statsY = height - 6f * density
        val statsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 10f * density
            color = textSecondaryColor
            textAlign = Paint.Align.LEFT
        }

        val peakText = "峰值: ${formatCompactValue(maxTokens)}"
        val avgLabel = if (chartMode == ChartMode.HOURLY) "时均" else "日均"
        val avgText = "${avgLabel}: ${formatCompactValue(avgTokens)}"
        val countLabel = if (chartMode == ChartMode.HOURLY) "${chartData.size}小时" else "${chartData.size}天"

        val startX = paddingLeftValue
        val spacing = (width - startX - paddingRightValue) / 3

        canvas.drawText(peakText, startX, statsY, statsPaint)
        canvas.drawText(avgText, startX + spacing, statsY, statsPaint)
        canvas.drawText(countLabel, startX + spacing * 2, statsY, statsPaint)
    }

    private fun formatCompactValue(value: Long): String {
        return when {
            value >= 1_000_000 -> "${value / 1_000_000}M"
            value >= 1_000 -> "${value / 1_000}K"
            else -> value.toString()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredWidth = (280 * density).toInt()
        val desiredHeight = (220 * density).toInt()

        val width = resolveSize(desiredWidth, widthMeasureSpec)
        val height = resolveSize(desiredHeight, heightMeasureSpec)

        setMeasuredDimension(width, height)
    }
}