package com.example.chat.ui.calendar

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.NumberPicker
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.example.chat.R
import java.util.Calendar

/**
 * Custom wheel time picker with scrollable hours and minutes like native Android time picker
 */
@RequiresApi(Build.VERSION_CODES.Q)
class WheelTimePicker @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    private val hourPicker: NumberPicker
    private val minutePicker: NumberPicker

    private var onTimeChangedListener: ((hour: Int, minute: Int) -> Unit)? = null

    private val calendar = Calendar.getInstance()
    var hour: Int = calendar.get(Calendar.HOUR_OF_DAY)
        private set
    var minute: Int = calendar.get(Calendar.MINUTE)
        private set

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER

        // Hour picker with styling
        hourPicker = createNumberPicker(context, 0, 23)

        // Minute picker with styling
        minutePicker = createNumberPicker(context, 0, 59)

        addView(hourPicker, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(createDivider(context), LayoutParams(48, LayoutParams.WRAP_CONTENT))
        addView(minutePicker, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun createNumberPicker(context: Context, min: Int, max: Int): NumberPicker {
        return NumberPicker(context).apply {
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                gravity = Gravity.CENTER
            }
            this.minValue = min
            this.maxValue = max
            value = if (this == hourPicker) hour else minute

            setFormatter { value -> String.format("%02d", value) }
            setOnValueChangedListener { _, _, newVal ->
                if (this == hourPicker) {
                    hour = newVal
                } else {
                    minute = newVal
                }
                onTimeChangedListener?.invoke(hour, minute)
            }

            // Set text appearance
            setTextSize(28f)
            setTextColor(ContextCompat.getColor(context, R.color.miku_text))

            // Remove divider lines between items
            setDividerDrawable(null)

            // Apply internal padding for better visual
            setPadding(0, 16, 0, 16)
        }
    }

    private fun createDivider(context: Context): android.widget.TextView {
        return android.widget.TextView(context).apply {
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
            }
            text = ":"
            textSize = 32f
            setTextColor(ContextCompat.getColor(context, R.color.miku_primary))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(8, 0, 8, 0)
        }
    }

    fun setTime(hour: Int, minute: Int) {
        this.hour = hour.coerceIn(0, 23)
        this.minute = minute.coerceIn(0, 59)
        hourPicker.value = this.hour
        minutePicker.value = this.minute
    }

    fun setOnTimeChangedListener(listener: (hour: Int, minute: Int) -> Unit) {
        onTimeChangedListener = listener
    }
}
