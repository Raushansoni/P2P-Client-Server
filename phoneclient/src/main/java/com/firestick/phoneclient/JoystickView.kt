package com.firestick.phoneclient

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class JoystickView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onDirectionMaskChanged(mask: Int)
    }

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#172638")
        style = Paint.Style.FILL
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A4E67")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#75EEFF")
        style = Paint.Style.FILL
    }

    private val deadzoneRatio = 0.24f
    private var listener: Listener? = null

    private var centerX = 0f
    private var centerY = 0f
    private var baseRadius = 0f
    private var knobRadius = 0f

    private var knobX = 0f
    private var knobY = 0f

    private var directionMask: Int = 0

    fun setListener(listener: Listener?) {
        this.listener = listener
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val size = min(w, h).toFloat()
        centerX = w / 2f
        centerY = h / 2f
        baseRadius = size * 0.46f
        knobRadius = size * 0.16f
        knobX = centerX
        knobY = centerY
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawCircle(centerX, centerY, baseRadius, basePaint)
        canvas.drawCircle(centerX, centerY, baseRadius * 0.68f, ringPaint)
        canvas.drawCircle(knobX, knobY, knobRadius, knobPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN,
            MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP -> {
                updateKnob(event.x, event.y)
            }

            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                resetKnob()
            }
        }
        return true
    }

    private fun updateKnob(x: Float, y: Float) {
        val dx = x - centerX
        val dy = y - centerY
        val distance = sqrt((dx * dx) + (dy * dy))
        val maxDistance = baseRadius - knobRadius

        if (distance <= maxDistance) {
            knobX = x
            knobY = y
        } else {
            val angle = atan2(dy, dx)
            knobX = centerX + (cos(angle) * maxDistance)
            knobY = centerY + (sin(angle) * maxDistance)
        }

        val newMask = resolveDirectionMask(knobX - centerX, knobY - centerY, maxDistance)
        if (newMask != directionMask) {
            directionMask = newMask
            listener?.onDirectionMaskChanged(directionMask)
        }
        invalidate()
    }

    private fun resetKnob() {
        knobX = centerX
        knobY = centerY
        if (directionMask != 0) {
            directionMask = 0
            listener?.onDirectionMaskChanged(0)
        }
        invalidate()
    }

    private fun resolveDirectionMask(dx: Float, dy: Float, maxDistance: Float): Int {
        val normalizedDistance = sqrt((dx * dx) + (dy * dy)) / maxDistance
        if (normalizedDistance < deadzoneRatio) {
            return 0
        }

        // Map to 8 sectors with diagonals enabled and y-axis inverted for screen coordinates.
        val angle = Math.toDegrees(atan2(-dy, dx).toDouble())
        val normalizedAngle = if (angle < 0.0) angle + 360.0 else angle

        return when {
            normalizedAngle >= 337.5 || normalizedAngle < 22.5 -> ControlBits.DPAD_RIGHT
            normalizedAngle < 67.5 -> ControlBits.DPAD_RIGHT or ControlBits.DPAD_UP
            normalizedAngle < 112.5 -> ControlBits.DPAD_UP
            normalizedAngle < 157.5 -> ControlBits.DPAD_LEFT or ControlBits.DPAD_UP
            normalizedAngle < 202.5 -> ControlBits.DPAD_LEFT
            normalizedAngle < 247.5 -> ControlBits.DPAD_LEFT or ControlBits.DPAD_DOWN
            normalizedAngle < 292.5 -> ControlBits.DPAD_DOWN
            else -> ControlBits.DPAD_RIGHT or ControlBits.DPAD_DOWN
        }
    }
}
