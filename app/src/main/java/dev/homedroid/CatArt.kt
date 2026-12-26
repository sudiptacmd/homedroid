package dev.homedroid

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.util.IdentityHashMap

/**
 * Draws a [CatScene] on a Canvas in its own 210 x 210 space (the caller scales and positions it).
 * No allocation per frame: paths are built once per shape and the paints are reused.
 */
class CatArt {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD); textAlign = Paint.Align.LEFT }
    private val rect = RectF()
    private val paths = HashMap<CatScene.Shape, Path>()
    private val clips = IdentityHashMap<CatScene.Clip, Path>()

    private fun pathOf(s: CatScene.Shape): Path = paths.getOrPut(s) {
        Path().also { p ->
            when (s) {
                is CatScene.Oval -> { rect.set(s.cx - s.rx, s.cy - s.ry, s.cx + s.rx, s.cy + s.ry); p.addOval(rect, Path.Direction.CW) }
                is CatScene.Rect -> { rect.set(s.x, s.y, s.x + s.w, s.y + s.h); p.addRoundRect(rect, s.r, s.r, Path.Direction.CW) }
                is CatScene.PathShape -> for (seg in SvgPathCore.parse(s.d)) {
                    val v = seg.v
                    when (seg.op) {
                        'M' -> p.moveTo(v[0], v[1])
                        'L' -> p.lineTo(v[0], v[1])
                        'Q' -> p.quadTo(v[0], v[1], v[2], v[3])
                        'C' -> p.cubicTo(v[0], v[1], v[2], v[3], v[4], v[5])
                        'Z' -> p.close()
                    }
                }
            }
        }
    }

    /** The union of a clip's shapes. Path.op avoids the holes that overlapping outlines of opposite direction would leave. */
    private fun clipOf(c: CatScene.Clip): Path = clips.getOrPut(c) {
        Path().also { u -> for (s in c.clip) { if (u.isEmpty) u.set(pathOf(s)) else u.op(pathOf(s), Path.Op.UNION) } }
    }

    private fun color(palette: Map<String, Int>, key: String, alpha: Float): Int {
        val c = palette[key] ?: 0
        val a = (((c ushr 24) and 0xFF) * alpha).toInt().coerceIn(0, 255)
        return (a shl 24) or (c and 0xFFFFFF)
    }

    /** Draws [nodes] with [palette] at animation time [t] seconds. */
    fun draw(canvas: Canvas, nodes: List<CatScene.Node>, palette: Map<String, Int>, t: Double) {
        for (n in nodes) node(canvas, n, palette, t)
    }

    private fun node(canvas: Canvas, n: CatScene.Node, palette: Map<String, Int>, t: Double) {
        when (n) {
            is CatScene.Draw -> {
                val path = pathOf(n.shape)
                n.fill?.let { fillPaint.color = color(palette, it, n.alpha); canvas.drawPath(path, fillPaint) }
                n.stroke?.let {
                    strokePaint.color = color(palette, it, n.alpha)
                    strokePaint.strokeWidth = n.width
                    strokePaint.strokeJoin = if (n.roundJoin) Paint.Join.ROUND else Paint.Join.MITER
                    canvas.drawPath(path, strokePaint)
                }
            }
            is CatScene.Clip -> {
                canvas.save()
                canvas.clipPath(clipOf(n))
                draw(canvas, n.children, palette, t)
                canvas.restore()
            }
            is CatScene.Group -> {
                canvas.save()
                when (n.anim) {
                    CatScene.Anim.BREATH -> scaleY(canvas, n, PetCore.breath(t))
                    CatScene.Anim.BLINK -> scaleY(canvas, n, PetCore.blink(t))
                    CatScene.Anim.TAIL -> canvas.rotate(PetCore.tail(t).toFloat(), n.px, n.py)
                    CatScene.Anim.NONE -> {}
                }
                draw(canvas, n.children, palette, t)
                canvas.restore()
            }
            is CatScene.Zed -> {
                textPaint.textSize = n.size
                textPaint.color = color(palette, "z", PetCore.zAlpha(t, n.n).toFloat())
                canvas.drawText("Z", n.x, n.y, textPaint)
            }
        }
    }

    private fun scaleY(canvas: Canvas, g: CatScene.Group, s: Double) {
        if (s == 1.0) return
        canvas.translate(g.px, g.py); canvas.scale(1f, s.toFloat()); canvas.translate(-g.px, -g.py)
    }
}
