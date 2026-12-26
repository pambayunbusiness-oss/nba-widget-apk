package com.pambayun.nbawidget.ui

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Lightweight horizontal stats strip that does not use [android.widget.HorizontalScrollView].
 * Avoids nested-scroll measure/layout of every Box Score row while still allowing
 * synchronized left/right panning of stat columns.
 */
class SyncedStatsScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    fun interface OnOffsetChangeListener {
        fun onOffsetChanged(view: SyncedStatsScrollView, offsetX: Int)
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var offsetX: Int = 0
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var lastX: Float = 0f
    private var dragging: Boolean = false
    private var listener: OnOffsetChangeListener? = null

    init {
        isClickable = true
        clipChildren = true
        clipToPadding = true
    }

    fun setOnOffsetChangeListener(listener: OnOffsetChangeListener?) {
        this.listener = listener
    }

    fun currentOffsetX(): Int = offsetX

    fun scrollToOffset(x: Int) {
        val max = maxOffset()
        val next = x.coerceIn(0, max)
        if (next == offsetX && childOrNull()?.translationX == -next.toFloat()) return
        offsetX = next
        applyOffset()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val child = childOrNull()
        if (child == null) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val childWidthSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        child.measure(childWidthSpec, heightMeasureSpec)
        val height = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            MeasureSpec.AT_MOST -> child.measuredHeight.coerceAtMost(MeasureSpec.getSize(heightMeasureSpec))
            else -> child.measuredHeight
        }
        setMeasuredDimension(width, height + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val child = childOrNull() ?: return
        val childLeft = paddingLeft
        val childTop = paddingTop
        child.layout(
            childLeft,
            childTop,
            childLeft + child.measuredWidth,
            childTop + child.measuredHeight
        )
        val max = maxOffset()
        if (offsetX > max) offsetX = max
        applyOffset()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(ev.x - downX)
                val dy = abs(ev.y - downY)
                if (dx > touchSlop && dx > dy) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastX = event.x
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dxTotal = abs(event.x - downX)
                val dyTotal = abs(event.y - downY)
                if (!dragging && dxTotal > touchSlop && dxTotal > dyTotal) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) {
                    val delta = (lastX - event.x).toInt()
                    lastX = event.x
                    val next = (offsetX + delta).coerceIn(0, maxOffset())
                    if (next != offsetX) {
                        offsetX = next
                        applyOffset()
                        listener?.onOffsetChanged(this, offsetX)
                    }
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    private fun applyOffset() {
        childOrNull()?.translationX = -offsetX.toFloat()
    }

    private fun maxOffset(): Int {
        val child = childOrNull() ?: return 0
        val viewport = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        return (child.measuredWidth - viewport).coerceAtLeast(0)
    }

    private fun childOrNull(): View? = if (childCount > 0) getChildAt(0) else null
}
