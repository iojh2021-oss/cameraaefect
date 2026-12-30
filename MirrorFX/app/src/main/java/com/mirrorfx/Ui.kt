package com.mirrorfx

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View

/** Tick ruler with a cyan marker; drag to change the selected value. */
class Ruler(context: Context, private val onStep: (Int) -> Unit) : View(context) {
    private val paint = Paint()
    private var lastX = 0f
    private var moved = 0f
    private var shift = 0f
    override fun onDraw(c: Canvas) {
        paint.color = Color.GRAY; paint.strokeWidth = 3f
        var x = shift.mod(24f)
        while (x < width) { c.drawLine(x, height * .35f, x, height * .65f, paint); x += 24f }
        paint.color = Color.CYAN; paint.strokeWidth = 7f
        c.drawLine(width / 2f, height * .15f, width / 2f, height * .85f, paint)
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_MOVE) {
            val dx = e.x - lastX
            shift += dx; moved += dx
            if (kotlin.math.abs(moved) > 48f) { onStep(if (moved > 0) 1 else -1); moved = 0f }
            invalidate()
        }
        lastX = e.x
        return true
    }
}

/** Rule-of-thirds overlay. */
class Grid(context: Context) : View(context) {
    private val paint = Paint().apply { color = 0x55FFFFFF; strokeWidth = 2f }
    override fun onDraw(c: Canvas) {
        for (i in 1..2) {
            val x = width * i / 3f; val y = height * i / 3f
            c.drawLine(x, 0f, x, height.toFloat(), paint); c.drawLine(0f, y, width.toFloat(), y, paint)
        }
    }
}
