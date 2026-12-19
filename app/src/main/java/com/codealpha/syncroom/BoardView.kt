package com.codealpha.syncroom

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import org.json.JSONObject

class BoardView(context: Context) : View(context) {
    private val strokes = mutableListOf<JSONObject>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    var erasing = false
    var onStroke: ((JSONObject) -> Unit)? = null
    private var lastX = 0f
    private var lastY = 0f
    private fun normalized(n: Float, size: Int) = (n / size.coerceAtLeast(1)).coerceIn(0f, 1f)
    fun add(stroke: JSONObject) { strokes.add(stroke); if (strokes.size > 5000) strokes.removeAt(0); invalidate() }
    fun clear() { strokes.clear(); invalidate() }
    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.rgb(245, 244, 255))
        for (s in strokes) {
            val a = s.optJSONArray("from") ?: continue; val b = s.optJSONArray("to") ?: continue
            val erase = s.optString("tool") == "erase"
            paint.color = if (erase) Color.rgb(245,244,255) else runCatching { Color.parseColor(s.optString("color")) }.getOrDefault(Color.rgb(101,88,232))
            paint.strokeWidth = if (erase) width * .03f else width * .004f
            canvas.drawLine((a.optDouble(0)*width).toFloat(), (a.optDouble(1)*height).toFloat(), (b.optDouble(0)*width).toFloat(), (b.optDouble(1)*height).toFloat(), paint)
        }
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = normalized(event.x, width); val y = normalized(event.y, height)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { lastX = x; lastY = y; parent?.requestDisallowInterceptTouchEvent(true); return true }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val s = JSONObject().put("tool", if (erasing) "erase" else "pen").put("color", "#6558e8")
                    .put("from", org.json.JSONArray().put(lastX.toDouble()).put(lastY.toDouble()))
                    .put("to", org.json.JSONArray().put(x.toDouble()).put(y.toDouble()))
                add(s); onStroke?.invoke(s); lastX = x; lastY = y
                if (event.actionMasked == MotionEvent.ACTION_UP) parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> { parent?.requestDisallowInterceptTouchEvent(false); return true }
        }
        return super.onTouchEvent(event)
    }
}
