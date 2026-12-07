package app.gamenative.externaldisplay.gw2

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.sin

/**
 * Simple line symbols drawn in code for the pad's buttons (no game artwork).
 * Each symbol is drawn inside a square of side [s] centred at (cx, cy).
 */
object Gw2Icons {

    enum class Symbol {
        SWORD, HEART, BOLT, STAR, SPARK, DODGE, SWAP, FLARE, TARGET, ALLY, TURN, ZOOM_IN, ZOOM_OUT,
        EYE, CAMERA, RECORD, COINS, USERS, SHIELD, BOOK, PAW, GEAR, CHAT, EXIT, TROPHY, SWORDS, VAULT, MOUNT, RUN, HAND, BAG, USER, MAIL, MAP, JUMP, WALK, HOOK, BOAT, GEM, RADAR, WING, DOOR,
        M_ARROW, M_CIRCLE, M_HEART, M_SQUARE, M_STAR, M_SPIRAL, M_TRIANGLE, M_X,
    }

    /** Which symbol a pad button shows, by its id. */
    fun symbolFor(id: String): Symbol = when {
        id.startsWith("weapon") -> Symbol.SWORD
        id == "heal" -> Symbol.HEART
        id.startsWith("utility") -> Symbol.BOLT
        id == "elite" -> Symbol.STAR
        id.startsWith("prof") -> Symbol.SPARK
        id == "dodge" -> Symbol.DODGE
        id == "swap" -> Symbol.SWAP
        id == "special" -> Symbol.FLARE
        id == "enemy" || id == "nextenemy" || id == "prevenemy" -> Symbol.TARGET
        id == "ally" -> Symbol.ALLY
        id == "aboutface" -> Symbol.TURN
        id == "zoomin" -> Symbol.ZOOM_IN
        id == "zoomout" -> Symbol.ZOOM_OUT
        id == "hideui" -> Symbol.EYE
        id == "record" -> Symbol.RECORD
        id == "menu_hero" -> Symbol.USER
        id == "menu_inventory" -> Symbol.BAG
        id == "menu_vault" -> Symbol.VAULT
        id == "menu_pet" -> Symbol.PAW
        id == "menu_contacts" -> Symbol.BOOK
        id == "menu_party" -> Symbol.USERS
        id == "menu_guild" -> Symbol.SHIELD
        id == "menu_mail" -> Symbol.MAIL
        id == "menu_trading" -> Symbol.COINS
        id == "menu_map" -> Symbol.MAP
        id == "menu_wvw" -> Symbol.SWORDS
        id == "menu_pvp" -> Symbol.TROPHY
        id == "menu_options" -> Symbol.GEAR
        id == "menu_chat" -> Symbol.CHAT
        id == "menu_logout" -> Symbol.EXIT
        id == "screenshot" || id == "actioncam" || id == "mainactioncam" -> Symbol.CAMERA
        id.startsWith("mount") || id == "mainmount" -> Symbol.MOUNT
        id == "autorun" -> Symbol.RUN
        id == "interact" || id == "maininteract" -> Symbol.HAND
        id == "inventory" || id == "maininventory" -> Symbol.BAG
        id == "hero" || id == "mainhero" -> Symbol.USER
        id == "mail" -> Symbol.MAIL
        id == "fullmap" || id == "worldmap" -> Symbol.MAP
        id == "jump" -> Symbol.JUMP
        id == "walk" -> Symbol.WALK
        id == "fishing" -> Symbol.HOOK
        id == "skiff" -> Symbol.BOAT
        id == "jadebot" -> Symbol.GEM
        id == "rift" -> Symbol.RADAR
        id == "skyscale" -> Symbol.WING
        id == "doorway" -> Symbol.DOOR
        id == "marker_arrow" -> Symbol.M_ARROW
        id == "marker_circle" -> Symbol.M_CIRCLE
        id == "marker_heart" -> Symbol.M_HEART
        id == "marker_square" -> Symbol.M_SQUARE
        id == "marker_star" -> Symbol.M_STAR
        id == "marker_spiral" -> Symbol.M_SPIRAL
        id == "marker_triangle" -> Symbol.M_TRIANGLE
        id == "marker_x" -> Symbol.M_X
        else -> Symbol.SPARK
    }

    private val path = Path()
    private val oval = RectF()

    /** Draw [symbol] with [stroke] (a STROKE paint) and [fill] (a FILL paint of the same colour). */
    fun draw(canvas: Canvas, symbol: Symbol, cx: Float, cy: Float, s: Float, stroke: Paint, fill: Paint) {
        val h = s / 2
        path.reset()
        when (symbol) {
            Symbol.SWORD -> {
                line(canvas, cx - h * 0.7f, cy + h * 0.7f, cx + h * 0.75f, cy - h * 0.75f, stroke)
                line(canvas, cx - h * 0.75f, cy + h * 0.25f, cx - h * 0.25f, cy + h * 0.75f, stroke)
                line(canvas, cx - h * 0.95f, cy + h * 0.95f, cx - h * 0.7f, cy + h * 0.7f, stroke)
            }
            Symbol.HEART -> heart(canvas, cx, cy, h, fill)
            Symbol.BOLT -> {
                path.moveTo(cx + h * 0.15f, cy - h * 0.95f)
                path.lineTo(cx - h * 0.55f, cy + h * 0.1f)
                path.lineTo(cx, cy + h * 0.1f)
                path.lineTo(cx - h * 0.15f, cy + h * 0.95f)
                path.lineTo(cx + h * 0.55f, cy - h * 0.15f)
                path.lineTo(cx, cy - h * 0.15f)
                path.close()
                canvas.drawPath(path, fill)
            }
            Symbol.STAR, Symbol.M_STAR -> star(canvas, cx, cy, h, if (symbol == Symbol.STAR) fill else stroke)
            Symbol.SPARK -> {
                path.moveTo(cx, cy - h)
                path.quadTo(cx + h * 0.12f, cy - h * 0.12f, cx + h, cy)
                path.quadTo(cx + h * 0.12f, cy + h * 0.12f, cx, cy + h)
                path.quadTo(cx - h * 0.12f, cy + h * 0.12f, cx - h, cy)
                path.quadTo(cx - h * 0.12f, cy - h * 0.12f, cx, cy - h)
                canvas.drawPath(path, fill)
            }
            Symbol.DODGE -> {
                chevron(canvas, cx - h * 0.35f, cy, h * 0.55f, stroke)
                chevron(canvas, cx + h * 0.25f, cy, h * 0.55f, stroke)
            }
            Symbol.SWAP -> {
                line(canvas, cx - h * 0.8f, cy - h * 0.35f, cx + h * 0.8f, cy - h * 0.35f, stroke)
                line(canvas, cx + h * 0.45f, cy - h * 0.7f, cx + h * 0.8f, cy - h * 0.35f, stroke)
                line(canvas, cx + h * 0.8f, cy + h * 0.35f, cx - h * 0.8f, cy + h * 0.35f, stroke)
                line(canvas, cx - h * 0.45f, cy + h * 0.7f, cx - h * 0.8f, cy + h * 0.35f, stroke)
            }
            Symbol.FLARE -> {
                canvas.drawCircle(cx, cy, h * 0.3f, fill)
                for (i in 0 until 8) {
                    val a = i * Math.PI / 4
                    line(canvas, cx + cos(a).toFloat() * h * 0.5f, cy + sin(a).toFloat() * h * 0.5f,
                        cx + cos(a).toFloat() * h * 0.9f, cy + sin(a).toFloat() * h * 0.9f, stroke)
                }
            }
            Symbol.TARGET -> {
                canvas.drawCircle(cx, cy, h * 0.75f, stroke)
                canvas.drawCircle(cx, cy, h * 0.3f, stroke)
                line(canvas, cx, cy - h, cx, cy - h * 0.5f, stroke)
                line(canvas, cx, cy + h * 0.5f, cx, cy + h, stroke)
                line(canvas, cx - h, cy, cx - h * 0.5f, cy, stroke)
                line(canvas, cx + h * 0.5f, cy, cx + h, cy, stroke)
            }
            Symbol.ALLY -> {
                canvas.drawCircle(cx - h * 0.35f, cy - h * 0.3f, h * 0.28f, stroke)
                canvas.drawCircle(cx + h * 0.4f, cy - h * 0.3f, h * 0.28f, stroke)
                arcUp(canvas, cx - h * 0.35f, cy + h * 0.6f, h * 0.5f, stroke)
                arcUp(canvas, cx + h * 0.4f, cy + h * 0.6f, h * 0.5f, stroke)
            }
            Symbol.TURN -> {
                oval.set(cx - h * 0.7f, cy - h * 0.7f, cx + h * 0.7f, cy + h * 0.7f)
                canvas.drawArc(oval, -60f, 270f, false, stroke)
                line(canvas, cx + h * 0.35f, cy - h * 0.95f, cx + h * 0.35f, cy - h * 0.5f, stroke)
                line(canvas, cx + h * 0.35f, cy - h * 0.5f, cx + h * 0.8f, cy - h * 0.5f, stroke)
            }
            Symbol.ZOOM_IN, Symbol.ZOOM_OUT -> {
                canvas.drawCircle(cx - h * 0.15f, cy - h * 0.15f, h * 0.6f, stroke)
                line(canvas, cx + h * 0.3f, cy + h * 0.3f, cx + h * 0.9f, cy + h * 0.9f, stroke)
                line(canvas, cx - h * 0.45f, cy - h * 0.15f, cx + h * 0.15f, cy - h * 0.15f, stroke)
                if (symbol == Symbol.ZOOM_IN) line(canvas, cx - h * 0.15f, cy - h * 0.45f, cx - h * 0.15f, cy + h * 0.15f, stroke)
            }
            Symbol.EYE -> {
                path.moveTo(cx - h, cy)
                path.quadTo(cx, cy - h * 1.1f, cx + h, cy)
                path.quadTo(cx, cy + h * 1.1f, cx - h, cy)
                canvas.drawPath(path, stroke)
                canvas.drawCircle(cx, cy, h * 0.28f, fill)
            }
            Symbol.RECORD -> {
                canvas.drawCircle(cx, cy, h * 0.8f, stroke)
                canvas.drawCircle(cx, cy, h * 0.45f, fill)
            }
            Symbol.CAMERA -> {
                oval.set(cx - h * 0.9f, cy - h * 0.45f, cx + h * 0.9f, cy + h * 0.65f)
                canvas.drawRoundRect(oval, h * 0.15f, h * 0.15f, stroke)
                canvas.drawCircle(cx, cy + h * 0.1f, h * 0.3f, stroke)
                line(canvas, cx - h * 0.3f, cy - h * 0.45f, cx - h * 0.15f, cy - h * 0.7f, stroke)
                line(canvas, cx - h * 0.15f, cy - h * 0.7f, cx + h * 0.3f, cy - h * 0.7f, stroke)
                line(canvas, cx + h * 0.3f, cy - h * 0.7f, cx + h * 0.45f, cy - h * 0.45f, stroke)
            }
            Symbol.MOUNT -> {
                // Horseshoe.
                oval.set(cx - h * 0.7f, cy - h * 0.8f, cx + h * 0.7f, cy + h * 0.6f)
                canvas.drawArc(oval, 150f, 240f, false, stroke)
                line(canvas, cx - h * 0.6f, cy + h * 0.25f, cx - h * 0.45f, cy + h * 0.85f, stroke)
                line(canvas, cx + h * 0.6f, cy + h * 0.25f, cx + h * 0.45f, cy + h * 0.85f, stroke)
            }
            Symbol.RUN -> {
                chevron(canvas, cx - h * 0.45f, cy, h * 0.5f, stroke)
                chevron(canvas, cx + h * 0.05f, cy, h * 0.5f, stroke)
                chevron(canvas, cx + h * 0.55f, cy, h * 0.5f, stroke)
            }
            Symbol.HAND -> {
                canvas.drawCircle(cx, cy, h * 0.8f, stroke)
                canvas.drawCircle(cx, cy, h * 0.22f, fill)
            }
            Symbol.COINS -> {
                oval.set(cx - h * 0.8f, cy - h * 0.1f, cx + h * 0.4f, cy + h * 0.35f)
                canvas.drawOval(oval, stroke)
                oval.set(cx - h * 0.8f, cy + h * 0.25f, cx + h * 0.4f, cy + h * 0.7f)
                canvas.drawOval(oval, stroke)
                canvas.drawCircle(cx + h * 0.35f, cy - h * 0.45f, h * 0.45f, stroke)
            }
            Symbol.USERS -> {
                canvas.drawCircle(cx - h * 0.35f, cy - h * 0.35f, h * 0.3f, stroke)
                arcUp(canvas, cx - h * 0.35f, cy + h * 0.8f, h * 0.6f, stroke)
                canvas.drawCircle(cx + h * 0.4f, cy - h * 0.45f, h * 0.27f, stroke)
                arcUp(canvas, cx + h * 0.4f, cy + h * 0.6f, h * 0.5f, stroke)
            }
            Symbol.SHIELD -> {
                path.moveTo(cx, cy - h * 0.9f)
                path.lineTo(cx + h * 0.75f, cy - h * 0.6f)
                path.quadTo(cx + h * 0.75f, cy + h * 0.55f, cx, cy + h * 0.95f)
                path.quadTo(cx - h * 0.75f, cy + h * 0.55f, cx - h * 0.75f, cy - h * 0.6f)
                path.close()
                canvas.drawPath(path, stroke)
            }
            Symbol.BOOK -> {
                oval.set(cx - h * 0.65f, cy - h * 0.85f, cx + h * 0.65f, cy + h * 0.85f)
                canvas.drawRoundRect(oval, h * 0.12f, h * 0.12f, stroke)
                canvas.drawCircle(cx, cy - h * 0.2f, h * 0.22f, stroke)
                line(canvas, cx - h * 0.35f, cy + h * 0.45f, cx + h * 0.35f, cy + h * 0.45f, stroke)
            }
            Symbol.PAW -> {
                oval.set(cx - h * 0.45f, cy, cx + h * 0.45f, cy + h * 0.8f)
                canvas.drawOval(oval, fill)
                canvas.drawCircle(cx - h * 0.6f, cy - h * 0.2f, h * 0.17f, fill)
                canvas.drawCircle(cx - h * 0.22f, cy - h * 0.55f, h * 0.17f, fill)
                canvas.drawCircle(cx + h * 0.22f, cy - h * 0.55f, h * 0.17f, fill)
                canvas.drawCircle(cx + h * 0.6f, cy - h * 0.2f, h * 0.17f, fill)
            }
            Symbol.GEAR -> {
                canvas.drawCircle(cx, cy, h * 0.3f, stroke)
                for (k in 0 until 8) {
                    val a = Math.PI * k / 4
                    line(
                        canvas,
                        cx + (Math.cos(a) * h * 0.55f).toFloat(), cy + (Math.sin(a) * h * 0.55f).toFloat(),
                        cx + (Math.cos(a) * h * 0.9f).toFloat(), cy + (Math.sin(a) * h * 0.9f).toFloat(), stroke,
                    )
                }
                canvas.drawCircle(cx, cy, h * 0.6f, stroke)
            }
            Symbol.CHAT -> {
                oval.set(cx - h * 0.9f, cy - h * 0.7f, cx + h * 0.9f, cy + h * 0.4f)
                canvas.drawRoundRect(oval, h * 0.25f, h * 0.25f, stroke)
                line(canvas, cx - h * 0.4f, cy + h * 0.4f, cx - h * 0.6f, cy + h * 0.85f, stroke)
                line(canvas, cx - h * 0.6f, cy + h * 0.85f, cx, cy + h * 0.4f, stroke)
            }
            Symbol.EXIT -> {
                path.moveTo(cx + h * 0.1f, cy - h * 0.85f)
                path.lineTo(cx - h * 0.75f, cy - h * 0.85f)
                path.lineTo(cx - h * 0.75f, cy + h * 0.85f)
                path.lineTo(cx + h * 0.1f, cy + h * 0.85f)
                canvas.drawPath(path, stroke)
                line(canvas, cx - h * 0.25f, cy, cx + h * 0.9f, cy, stroke)
                line(canvas, cx + h * 0.55f, cy - h * 0.35f, cx + h * 0.9f, cy, stroke)
                line(canvas, cx + h * 0.55f, cy + h * 0.35f, cx + h * 0.9f, cy, stroke)
            }
            Symbol.TROPHY -> {
                path.moveTo(cx - h * 0.55f, cy - h * 0.85f)
                path.lineTo(cx + h * 0.55f, cy - h * 0.85f)
                path.quadTo(cx + h * 0.55f, cy + h * 0.15f, cx, cy + h * 0.2f)
                path.quadTo(cx - h * 0.55f, cy + h * 0.15f, cx - h * 0.55f, cy - h * 0.85f)
                canvas.drawPath(path, stroke)
                line(canvas, cx, cy + h * 0.2f, cx, cy + h * 0.65f, stroke)
                line(canvas, cx - h * 0.45f, cy + h * 0.85f, cx + h * 0.45f, cy + h * 0.85f, stroke)
            }
            Symbol.SWORDS -> {
                line(canvas, cx - h * 0.8f, cy - h * 0.8f, cx + h * 0.7f, cy + h * 0.7f, stroke)
                line(canvas, cx + h * 0.8f, cy - h * 0.8f, cx - h * 0.7f, cy + h * 0.7f, stroke)
                line(canvas, cx + h * 0.3f, cy + h * 0.75f, cx + h * 0.75f, cy + h * 0.3f, stroke)
                line(canvas, cx - h * 0.3f, cy + h * 0.75f, cx - h * 0.75f, cy + h * 0.3f, stroke)
            }
            Symbol.VAULT -> {
                oval.set(cx - h * 0.85f, cy - h * 0.7f, cx + h * 0.85f, cy + h * 0.8f)
                canvas.drawRoundRect(oval, h * 0.15f, h * 0.15f, stroke)
                canvas.drawCircle(cx, cy + h * 0.05f, h * 0.35f, stroke)
                star(canvas, cx, cy + h * 0.05f, h * 0.2f, fill)
            }
            Symbol.BAG -> {
                oval.set(cx - h * 0.75f, cy - h * 0.35f, cx + h * 0.75f, cy + h * 0.9f)
                canvas.drawRoundRect(oval, h * 0.2f, h * 0.2f, stroke)
                oval.set(cx - h * 0.35f, cy - h * 0.85f, cx + h * 0.35f, cy - h * 0.1f)
                canvas.drawArc(oval, 180f, 180f, false, stroke)
            }
            Symbol.USER -> {
                canvas.drawCircle(cx, cy - h * 0.35f, h * 0.38f, stroke)
                arcUp(canvas, cx, cy + h * 0.9f, h * 0.8f, stroke)
            }
            Symbol.MAIL -> {
                oval.set(cx - h * 0.9f, cy - h * 0.6f, cx + h * 0.9f, cy + h * 0.6f)
                canvas.drawRect(oval, stroke)
                line(canvas, cx - h * 0.9f, cy - h * 0.6f, cx, cy + h * 0.1f, stroke)
                line(canvas, cx, cy + h * 0.1f, cx + h * 0.9f, cy - h * 0.6f, stroke)
            }
            Symbol.MAP -> {
                path.moveTo(cx - h * 0.9f, cy - h * 0.6f)
                path.lineTo(cx - h * 0.3f, cy - h * 0.85f)
                path.lineTo(cx + h * 0.3f, cy - h * 0.6f)
                path.lineTo(cx + h * 0.9f, cy - h * 0.85f)
                path.lineTo(cx + h * 0.9f, cy + h * 0.6f)
                path.lineTo(cx + h * 0.3f, cy + h * 0.85f)
                path.lineTo(cx - h * 0.3f, cy + h * 0.6f)
                path.lineTo(cx - h * 0.9f, cy + h * 0.85f)
                path.close()
                canvas.drawPath(path, stroke)
                line(canvas, cx - h * 0.3f, cy - h * 0.85f, cx - h * 0.3f, cy + h * 0.6f, stroke)
                line(canvas, cx + h * 0.3f, cy - h * 0.6f, cx + h * 0.3f, cy + h * 0.85f, stroke)
            }
            Symbol.JUMP -> {
                line(canvas, cx, cy + h * 0.9f, cx, cy - h * 0.8f, stroke)
                line(canvas, cx - h * 0.55f, cy - h * 0.25f, cx, cy - h * 0.8f, stroke)
                line(canvas, cx + h * 0.55f, cy - h * 0.25f, cx, cy - h * 0.8f, stroke)
                line(canvas, cx - h * 0.7f, cy + h * 0.9f, cx + h * 0.7f, cy + h * 0.9f, stroke)
            }
            Symbol.WALK -> {
                chevron(canvas, cx - h * 0.1f, cy, h * 0.55f, stroke)
                canvas.drawCircle(cx + h * 0.6f, cy, h * 0.12f, fill)
            }
            Symbol.HOOK -> {
                line(canvas, cx + h * 0.2f, cy - h * 0.9f, cx + h * 0.2f, cy + h * 0.3f, stroke)
                oval.set(cx - h * 0.6f, cy - h * 0.1f, cx + h * 0.2f, cy + h * 0.7f)
                canvas.drawArc(oval, 0f, 180f, false, stroke)
                line(canvas, cx - h * 0.6f, cy + h * 0.3f, cx - h * 0.4f, cy + h * 0.05f, stroke)
            }
            Symbol.BOAT -> {
                path.moveTo(cx - h * 0.95f, cy + h * 0.2f)
                path.lineTo(cx + h * 0.95f, cy + h * 0.2f)
                path.lineTo(cx + h * 0.6f, cy + h * 0.7f)
                path.lineTo(cx - h * 0.6f, cy + h * 0.7f)
                path.close()
                canvas.drawPath(path, fill)
                line(canvas, cx, cy + h * 0.2f, cx, cy - h * 0.9f, stroke)
                line(canvas, cx, cy - h * 0.9f, cx + h * 0.6f, cy - h * 0.05f, stroke)
            }
            Symbol.GEM -> {
                path.moveTo(cx, cy - h * 0.9f)
                path.lineTo(cx + h * 0.8f, cy - h * 0.2f)
                path.lineTo(cx, cy + h * 0.9f)
                path.lineTo(cx - h * 0.8f, cy - h * 0.2f)
                path.close()
                canvas.drawPath(path, stroke)
                line(canvas, cx - h * 0.8f, cy - h * 0.2f, cx + h * 0.8f, cy - h * 0.2f, stroke)
            }
            Symbol.RADAR -> {
                canvas.drawCircle(cx, cy, h * 0.15f, fill)
                for (r in listOf(0.45f, 0.85f)) {
                    oval.set(cx - h * r, cy - h * r, cx + h * r, cy + h * r)
                    canvas.drawArc(oval, -135f, 90f, false, stroke)
                    canvas.drawArc(oval, 45f, 90f, false, stroke)
                }
            }
            Symbol.WING -> {
                path.moveTo(cx - h * 0.9f, cy + h * 0.5f)
                path.quadTo(cx - h * 0.2f, cy - h * 1.1f, cx + h * 0.9f, cy - h * 0.6f)
                path.quadTo(cx + h * 0.2f, cy - h * 0.2f, cx + h * 0.6f, cy)
                path.quadTo(cx, cy + h * 0.1f, cx + h * 0.2f, cy + h * 0.4f)
                path.quadTo(cx - h * 0.3f, cy + h * 0.3f, cx - h * 0.9f, cy + h * 0.5f)
                canvas.drawPath(path, fill)
            }
            Symbol.DOOR -> {
                oval.set(cx - h * 0.55f, cy - h * 0.9f, cx + h * 0.55f, cy + h * 0.9f)
                canvas.drawRect(oval, stroke)
                canvas.drawCircle(cx + h * 0.25f, cy + h * 0.05f, h * 0.1f, fill)
            }
            Symbol.M_ARROW -> {
                path.moveTo(cx, cy + h * 0.9f)
                path.lineTo(cx + h * 0.8f, cy - h * 0.6f)
                path.lineTo(cx, cy - h * 0.2f)
                path.lineTo(cx - h * 0.8f, cy - h * 0.6f)
                path.close()
                canvas.drawPath(path, fill)
            }
            Symbol.M_CIRCLE -> canvas.drawCircle(cx, cy, h * 0.75f, fill)
            Symbol.M_HEART -> heart(canvas, cx, cy, h, fill)
            Symbol.M_SQUARE -> {
                oval.set(cx - h * 0.7f, cy - h * 0.7f, cx + h * 0.7f, cy + h * 0.7f)
                canvas.drawRect(oval, fill)
            }
            Symbol.M_SPIRAL -> {
                path.moveTo(cx, cy)
                for (i in 0..60) {
                    val t = i / 60f
                    val a = t * 4 * Math.PI
                    path.lineTo(cx + cos(a).toFloat() * h * 0.9f * t, cy + sin(a).toFloat() * h * 0.9f * t)
                }
                canvas.drawPath(path, stroke)
            }
            Symbol.M_TRIANGLE -> {
                path.moveTo(cx, cy - h * 0.85f)
                path.lineTo(cx + h * 0.9f, cy + h * 0.7f)
                path.lineTo(cx - h * 0.9f, cy + h * 0.7f)
                path.close()
                canvas.drawPath(path, fill)
            }
            Symbol.M_X -> {
                line(canvas, cx - h * 0.75f, cy - h * 0.75f, cx + h * 0.75f, cy + h * 0.75f, stroke)
                line(canvas, cx + h * 0.75f, cy - h * 0.75f, cx - h * 0.75f, cy + h * 0.75f, stroke)
            }
        }
    }

    private fun line(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, p: Paint) = c.drawLine(x0, y0, x1, y1, p)

    private fun chevron(c: Canvas, cx: Float, cy: Float, h: Float, p: Paint) {
        c.drawLine(cx - h * 0.4f, cy - h, cx + h * 0.4f, cy, p)
        c.drawLine(cx + h * 0.4f, cy, cx - h * 0.4f, cy + h, p)
    }

    private fun arcUp(c: Canvas, cx: Float, baseY: Float, r: Float, p: Paint) {
        oval.set(cx - r, baseY - r, cx + r, baseY + r)
        c.drawArc(oval, 180f, 180f, false, p)
    }

    private fun heart(c: Canvas, cx: Float, cy: Float, h: Float, p: Paint) {
        path.reset()
        path.moveTo(cx, cy + h * 0.85f)
        path.cubicTo(cx - h * 1.3f, cy - h * 0.1f, cx - h * 0.6f, cy - h * 1.1f, cx, cy - h * 0.4f)
        path.cubicTo(cx + h * 0.6f, cy - h * 1.1f, cx + h * 1.3f, cy - h * 0.1f, cx, cy + h * 0.85f)
        c.drawPath(path, p)
    }

    private fun star(c: Canvas, cx: Float, cy: Float, h: Float, p: Paint) {
        path.reset()
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) h * 0.95f else h * 0.4f
            val a = -Math.PI / 2 + i * Math.PI / 5
            val x = cx + cos(a).toFloat() * r
            val y = cy + sin(a).toFloat() * r
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        c.drawPath(path, p)
    }
}
