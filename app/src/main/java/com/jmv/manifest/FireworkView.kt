package com.jmv.manifest

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class FireworkView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var alpha: Int,
        var radius: Float,
        val color: Int
    )

    private val particles = mutableListOf<Particle>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var running = false
    private var frameCount = 0

    private val colors = intArrayOf(
        Color.parseColor("#FF1744"),
        Color.parseColor("#FFD600"),
        Color.parseColor("#00E676"),
        Color.parseColor("#00E5FF"),
        Color.parseColor("#FF9100"),
        Color.parseColor("#E040FB"),
        Color.parseColor("#FFFFFF")
    )

    fun startFireworks() {
        running = true
        particles.clear()
        frameCount = 0
        invalidate()
    }

    fun stopFireworks() {
        running = false
        particles.clear()
    }

    private fun spawnBurst() {
        if (width <= 0 || height <= 0) return
        val cx = Random.nextFloat() * width * 0.7f + width * 0.15f
        val cy = Random.nextFloat() * height * 0.55f + height * 0.15f
        val count = 42
        for (i in 0 until count) {
            val angle = (2.0 * Math.PI * i / count) + Random.nextDouble(-0.15, 0.15)
            val speed = Random.nextFloat() * 10f + 3f
            particles.add(
                Particle(
                    x = cx,
                    y = cy,
                    vx = (cos(angle) * speed).toFloat(),
                    vy = (sin(angle) * speed).toFloat(),
                    alpha = 255,
                    radius = Random.nextFloat() * 5f + 3f,
                    color = colors[Random.nextInt(colors.size)]
                )
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!running) return

        if (frameCount % 16 == 0) {
            spawnBurst()
        }
        frameCount++

        val iterator = particles.iterator()
        while (iterator.hasNext()) {
            val p = iterator.next()
            p.x += p.vx
            p.y += p.vy
            p.vy += 0.14f
            p.vx *= 0.985f
            p.alpha -= 4
            if (p.alpha <= 0) {
                iterator.remove()
            } else {
                paint.color = p.color
                paint.alpha = p.alpha
                canvas.drawCircle(p.x, p.y, p.radius, paint)
            }
        }
        postInvalidateOnAnimation()
    }
}
