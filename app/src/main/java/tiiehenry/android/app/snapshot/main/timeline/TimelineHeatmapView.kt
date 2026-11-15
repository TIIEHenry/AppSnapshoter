package tiiehenry.android.app.snapshot.main.timeline

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import tiiehenry.android.app.snapshot.R
import java.time.LocalDate
import java.time.ZoneId

class TimelineHeatmapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class DayData(val date: LocalDate, val count: Int)

    private var days: List<DayData> = emptyList()
    private var maxCount = 1
    private var onDayClickListener: ((LocalDate) -> Unit)? = null
    private var pendingClickDay: LocalDate? = null

    private val cellSize = 24f
    private val cellGap = 3f
    private val cornerRadius = 4f
    private val labelHeight = 20f
    private val topPadding = 8f

    private val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 18f
        textAlign = Paint.Align.CENTER
    }

    private val colorEmpty = ContextCompat.getColor(context, R.color.timeline_heatmap_empty)
    private val colorLow = ContextCompat.getColor(context, R.color.timeline_heatmap_low)
    private val colorMedium = ContextCompat.getColor(context, R.color.timeline_heatmap_medium)
    private val colorHigh = ContextCompat.getColor(context, R.color.timeline_heatmap_high)
    private val colorMax = ContextCompat.getColor(context, R.color.timeline_heatmap_max)

    private val dateFormatter =
        TimelineDateFormats.formatter(context, TimelineDateFormats.SKELETON_MONTH_DAY)
    private val monthFormatter =
        TimelineDateFormats.formatter(context, TimelineDateFormats.SKELETON_MONTH)

    fun setOnDayClickListener(listener: ((LocalDate) -> Unit)?) {
        onDayClickListener = listener
        syncClickable()
    }

    private fun syncClickable() {
        isClickable = onDayClickListener != null && days.isNotEmpty()
    }

    fun setData(entries: List<TimelineEntry>, startDate: LocalDate, endDate: LocalDate) {
        val zone = ZoneId.systemDefault()
        val countByDay = mutableMapOf<LocalDate, Int>()
        var current = startDate
        while (!current.isAfter(endDate)) {
            countByDay[current] = 0
            current = current.plusDays(1)
        }
        for (entry in entries) {
            for (time in entry.matchingArchiveTimes) {
                val day = java.time.Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
                if (day in countByDay) {
                    countByDay[day] = (countByDay[day] ?: 0) + 1
                }
            }
        }
        days = countByDay.entries.sortedBy { it.key }.map { DayData(it.key, it.value) }
        maxCount = days.maxOfOrNull { it.count }?.coerceAtLeast(1) ?: 1
        syncClickable()
        requestLayout()
        invalidate()
    }

    fun clear() {
        days = emptyList()
        pendingClickDay = null
        syncClickable()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val dayCount = days.size.coerceAtLeast(1)
        val totalCellWidth = cellSize + cellGap
        val contentWidth = (dayCount * totalCellWidth - cellGap).toInt() + paddingLeft + paddingRight
        val width = resolveSize(contentWidth, widthMeasureSpec)
        val totalHeight = (topPadding + cellSize + cellGap + labelHeight + 8f).toInt()
        setMeasuredDimension(width, resolveSize(totalHeight, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (days.isEmpty()) return

        labelPaint.color = ContextCompat.getColor(context, R.color.timeline_heatmap_label)
        val totalCellWidth = cellSize + cellGap
        val startX = paddingLeft.toFloat()

        var lastMonthLabel: Int? = null
        for ((i, day) in days.withIndex()) {
            val x = startX + i * totalCellWidth
            val y = topPadding

            cellPaint.color = getColorForCount(day.count)
            rect.set(x, y, x + cellSize, y + cellSize)
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, cellPaint)

            val month = day.date.monthValue
            val showLabel = i == 0 || i == days.size - 1 ||
                day.date.dayOfMonth == 1 ||
                lastMonthLabel != month
            if (showLabel) {
                lastMonthLabel = month
                val label = if (day.date.dayOfMonth == 1 && i > 0) {
                    day.date.format(monthFormatter)
                } else {
                    day.date.format(dateFormatter)
                }
                canvas.drawText(
                    label,
                    x + cellSize / 2,
                    y + cellSize + cellGap + 14f,
                    labelPaint
                )
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (onDayClickListener == null || days.isEmpty()) {
            pendingClickDay = null
            return super.onTouchEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL -> pendingClickDay = null
            MotionEvent.ACTION_UP -> {
                val index = heatmapDayIndex(
                    x = event.x,
                    paddingLeft = paddingLeft,
                    cellSize = cellSize,
                    cellGap = cellGap,
                    dayCount = days.size,
                )
                pendingClickDay = index?.let { days[it].date }
            }
        }
        val handled = super.onTouchEvent(event)
        // 这次抬起没有形成点击（按下态已清掉）时，View 不会再调用 performClick。
        if (event.actionMasked == MotionEvent.ACTION_UP && !isPressed) {
            pendingClickDay = null
        }
        return handled
    }

    override fun performClick(): Boolean {
        val day = pendingClickDay
        pendingClickDay = null
        val clicked = super.performClick()
        if (day != null) {
            onDayClickListener?.invoke(day)
            return true
        }
        return clicked
    }

    private fun getColorForCount(count: Int): Int {
        if (count == 0) return colorEmpty
        val ratio = count.toFloat() / maxCount
        return when {
            ratio < 0.25f -> colorLow
            ratio < 0.5f -> colorMedium
            ratio < 0.75f -> colorHigh
            else -> colorMax
        }
    }
}

/**
 * 把触点横坐标换成日期格下标。每格占 [cellSize] + [cellGap]，格后的空隙仍算这一格。
 * 首格左侧，以及最后一格槽位的右侧，返回 null。
 */
internal fun heatmapDayIndex(
    x: Float,
    paddingLeft: Int,
    cellSize: Float,
    cellGap: Float,
    dayCount: Int,
): Int? {
    if (dayCount <= 0) return null
    val slot = cellSize + cellGap
    if (slot <= 0f) return null
    val relative = x - paddingLeft
    if (relative < 0f) return null
    val index = (relative / slot).toInt()
    if (index !in 0 until dayCount) return null
    return index
}
