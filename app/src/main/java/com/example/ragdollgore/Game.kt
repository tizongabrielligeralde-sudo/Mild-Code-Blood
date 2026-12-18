package com.example.ragdollgore

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

private const val STEP = 1f / 120f
private val TWO_PI = (2.0 * Math.PI).toFloat()
private fun rnd(a: Float, b: Float) = a + Random.nextFloat() * (b - a)

// =====================================================================
// SETTINGS
// =====================================================================
object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("rg", Context.MODE_PRIVATE)
    fun volume(c: Context) = p(c).getInt("vol", 80)
    fun setVolume(c: Context, v: Int) = p(c).edit().putInt("vol", v).apply()
    fun blood(c: Context) = p(c).getBoolean("blood", true)
    fun setBlood(c: Context, v: Boolean) = p(c).edit().putBoolean("blood", v).apply()
    fun gore(c: Context) = p(c).getInt("gore", 1)
    fun setGore(c: Context, v: Int) = p(c).edit().putInt("gore", v).apply()
}

// =====================================================================
// SOUNDS (generated in code, no audio files needed)
// =====================================================================
object SoundFx {
    enum class Kind { SCREAM, PAIN, COUGH, GRUNT, SPLAT }

    private const val SR = 22050
    private val cache = HashMap<Kind, ShortArray>()

    fun play(kind: Kind, volume: Int) {
        if (volume <= 0) return
        val data = synchronized(cache) { cache.getOrPut(kind) { gen(kind) } }
        Thread {
            try {
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SR)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(data.size * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(data, 0, data.size)
                track.setVolume(volume / 100f)
                track.play()
                Thread.sleep(data.size * 1000L / SR + 150)
                track.release()
            } catch (e: Exception) {
            }
        }.start()
    }

    private fun saw(p: Double): Float {
        val x = (p / (2.0 * PI)) % 1.0
        return (x * 2.0 - 1.0).toFloat()
    }

    private fun gen(k: Kind): ShortArray {
        val dur = when (k) {
            Kind.SCREAM -> 1.3f
            Kind.PAIN -> 0.9f
            Kind.COUGH -> 0.45f
            Kind.GRUNT -> 0.28f
            Kind.SPLAT -> 0.25f
        }
        val n = (SR * dur).toInt()
        val out = ShortArray(n)
        val r = Random(k.ordinal + 7)
        val twoPi = 2f * PI.toFloat()
        var ph = 0.0
        var lp = 0f
        for (i in 0 until n) {
            val t = i / SR.toFloat()
            val u = t / dur
            val nz = r.nextFloat() * 2f - 1f
            val atk = min(1f, t / 0.03f)
            var s = 0f
            when (k) {
                Kind.SCREAM -> {
                    val f = 620f + 380f * sin(PI.toFloat() * u) + 35f * sin(twoPi * 9f * t)
                    ph += 2.0 * PI * f / SR
                    s = (saw(ph) * 0.55f + sin(ph * 2.0).toFloat() * 0.25f + nz * 0.15f) * atk * (1f - u * u)
                }
                Kind.PAIN -> {
                    val f = 260f - 110f * u + 15f * sin(twoPi * 6f * t)
                    ph += 2.0 * PI * f / SR
                    s = (saw(ph) * 0.6f + nz * 0.1f) * atk * (1f - u) * (0.8f + 0.2f * sin(twoPi * 12f * t))
                }
                Kind.COUGH -> {
                    lp += 0.25f * (nz - lp)
                    val a = if (u < 0.35f) exp(-u * 14f)
                    else if (u > 0.5f && u < 0.9f) 0.7f * exp(-(u - 0.5f) * 12f)
                    else 0f
                    s = lp * a * 2.2f
                }
                Kind.GRUNT -> {
                    val f = 120f - 40f * u
                    ph += 2.0 * PI * f / SR
                    s = (saw(ph) * 0.5f + nz * 0.15f) * atk * (1f - u)
                }
                Kind.SPLAT -> {
                    lp += 0.2f * (nz - lp)
                    s = lp * 2.5f * exp(-u * 9f)
                }
            }
            out[i] = (s.coerceIn(-1f, 1f) * 0.8f * 32767f).toInt().toShort()
        }
        return out
    }
}

// =====================================================================
// MODEL: rooms, ragdoll skeleton, shapes
// =====================================================================
class Poly(val xy: FloatArray, val color: Int)

enum class Weapon { NONE, KNIFE, SWORD }

class Room(
    val name: String, val blurb: String,
    val wall: Int, val floor: Int, val line: Int,
    val pattern: Int, val gravity: Float
)

val ROOMS = listOf(
    Room("Baseplate", "Plain gray test room", Color.rgb(34, 36, 48), Color.rgb(100, 100, 106), Color.rgb(78, 78, 84), 0, 1f),
    Room("Butcher Shop", "Tiles and meat hooks", Color.rgb(205, 205, 200), Color.rgb(110, 35, 35), Color.rgb(165, 165, 160), 1, 1f),
    Room("Dungeon", "Stone walls and torches", Color.rgb(52, 44, 42), Color.rgb(64, 60, 57), Color.rgb(30, 26, 25), 2, 1f),
    Room("Moon Base", "Low gravity, bodies float", Color.rgb(8, 8, 22), Color.rgb(125, 130, 145), Color.rgb(98, 103, 118), 3, 0.35f)
)

/** Body points. A ragdoll is points joined by rods. */
object Pt {
    const val HEAD = 0; const val NECK = 1; const val CHEST = 2; const val PELVIS = 3
    const val EL_L = 4; const val HA_L = 5; const val EL_R = 6; const val HA_R = 7
    const val KN_L = 8; const val FT_L = 9; const val KN_R = 10; const val FT_R = 11
    const val COUNT = 12
    // Standing pose (hands on hips), units relative to pelvis, y down.
    val POSE_X = floatArrayOf(0f, 0f, 0f, 0f, -38f, -18f, 38f, 18f, -11f, -13f, 11f, 13f)
    val POSE_Y = floatArrayOf(-86f, -62f, -30f, 0f, -36f, -4f, -36f, -4f, 38f, 76f, 38f, 76f)
}

/** Bones = rods between two points. Cutting a bone makes separate pieces. */
object Bone {
    const val NECK = 0; const val UT = 1; const val LT = 2
    const val AL_U = 3; const val AL_L = 4; const val AR_U = 5; const val AR_L = 6
    const val LL_U = 7; const val LL_L = 8; const val LR_U = 9; const val LR_L = 10
    const val S_HEAD = 11; const val S_NP = 12; const val S_KNEES = 13
    const val COUNT = 14

    val P = intArrayOf(
        Pt.HEAD, Pt.NECK, Pt.CHEST, Pt.NECK, Pt.EL_L, Pt.NECK, Pt.EL_R,
        Pt.PELVIS, Pt.KN_L, Pt.PELVIS, Pt.KN_R, Pt.HEAD, Pt.NECK, Pt.KN_L
    )
    val Q = intArrayOf(
        Pt.NECK, Pt.CHEST, Pt.PELVIS, Pt.EL_L, Pt.HA_L, Pt.EL_R, Pt.HA_R,
        Pt.KN_L, Pt.FT_L, Pt.KN_R, Pt.FT_R, Pt.CHEST, Pt.PELVIS, Pt.KN_R
    )
    /** Drawn thickness in units. 0 = invisible support rod. */
    val W = floatArrayOf(10f, 32f, 30f, 13f, 12f, 13f, 12f, 16f, 14f, 16f, 14f, 0f, 0f, 0f)
    val MIN = BooleanArray(COUNT) { it == S_KNEES }
}

object Shapes {
    private val steel = Color.rgb(200, 205, 210)
    private val wood = Color.rgb(90, 50, 25)

    val weapons: Map<Weapon, List<Poly>> = mapOf(
        Weapon.KNIFE to listOf(
            Poly(floatArrayOf(0f, -6f, 40f, -6f, 50f, 0f, 40f, 8f, 0f, 8f), steel),
            Poly(floatArrayOf(-22f, -4f, 0f, -4f, 0f, 6f, -22f, 6f), wood)
        ),
        Weapon.SWORD to listOf(
            Poly(floatArrayOf(0f, -3f, 90f, -3f, 102f, 1f, 90f, 5f, 0f, 5f), steel),
            Poly(floatArrayOf(-4f, -9f, 2f, -9f, 2f, 13f, -4f, 13f), Color.rgb(170, 140, 40)),
            Poly(floatArrayOf(-24f, -2f, -4f, -2f, -4f, 4f, -24f, 4f), wood)
        )
    )
}

class Bleeder(val pt: Int, var t: Float, val rate: Float, val spread: Float)
class Mark(val pt: Int, val ox: Float, val oy: Float, val r: Float, val color: Int)

class Human(val S: Float, cx: Float, floorY: Float) {
    val x = FloatArray(Pt.COUNT)
    val y = FloatArray(Pt.COUNT)
    val px = FloatArray(Pt.COUNT)
    val py = FloatArray(Pt.COUNT)
    val len = FloatArray(Bone.COUNT)
    val alive = BooleanArray(Bone.COUNT) { true }
    val bleeders = ArrayList<Bleeder>()
    val marks = ArrayList<Mark>()
    var hp = 100f
    var dead = false
    var limp = 0f
    var slit = false
    var wanderX = cx
    var dir = 0
    var dirT = 0f
    var sway = Random.nextFloat() * 6f

    init {
        val pelvisY = floorY - 76f * S
        for (i in 0 until Pt.COUNT) {
            x[i] = cx + Pt.POSE_X[i] * S
            y[i] = pelvisY + Pt.POSE_Y[i] * S
            px[i] = x[i]; py[i] = y[i]
        }
        for (b in 0 until Bone.COUNT) {
            val dx = x[Bone.Q[b]] - x[Bone.P[b]]
            val dy = y[Bone.Q[b]] - y[Bone.P[b]]
            len[b] = sqrt(dx * dx + dy * dy)
        }
    }

    /** Is this point still connected to the main body? */
    fun attached(i: Int): Boolean = when (i) {
        Pt.HEAD -> alive[Bone.NECK]
        Pt.EL_L -> alive[Bone.AL_U]
        Pt.HA_L -> alive[Bone.AL_U] && alive[Bone.AL_L]
        Pt.EL_R -> alive[Bone.AR_U]
        Pt.HA_R -> alive[Bone.AR_U] && alive[Bone.AR_L]
        Pt.KN_L -> alive[Bone.LL_U]
        Pt.FT_L -> alive[Bone.LL_U] && alive[Bone.LL_L]
        Pt.KN_R -> alive[Bone.LR_U]
        Pt.FT_R -> alive[Bone.LR_U] && alive[Bone.LR_L]
        else -> true
    }

    fun intact() = alive[Bone.NECK] && alive[Bone.UT] && alive[Bone.LT] &&
        alive[Bone.LL_U] && alive[Bone.LL_L] && alive[Bone.LR_U] && alive[Bone.LR_L]

    fun swayOffset() = sin(sway) * 3f
}

class Blood(var x: Float, var y: Float, var vx: Float, var vy: Float, val r: Float, val fy: Float)

// =====================================================================
// WORLD: physics + gore
// =====================================================================
class World(ctx: Context, val room: Room) {
    var W = 0f; var H = 0f; var S = 1f; var floorY = 0f
    @Volatile var ready = false

    val humans = ArrayList<Human>()
    val blood = ArrayList<Blood>()
    var stain: Bitmap? = null
    private var stainCanvas: Canvas? = null
    private val stainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private val bloodOn = Prefs.blood(ctx)
    private val goreMul = when (Prefs.gore(ctx)) { 0 -> 0.4f; 2 -> 2.2f; else -> 1f }
    private val volume = Prefs.volume(ctx)

    var weapon = Weapon.NONE
    var knifeOnTable = true
    var swordOnTable = true

    var grabH: Human? = null
    var grabPt = -1
    var grabId = -1
    var fx = 0f; var fy = 0f
    private var downT = 0L
    private var downX = 0f; private var downY = 0f

    var sel: Human? = null
    var selPt = 0
    var selT = 0f

    var slashT = 0f
    val slash = FloatArray(4)

    private var acc = 0f
    private val red = Color.rgb(140, 0, 0)

    val tableX get() = W * 0.5f
    val tableTop get() = floorY - 80f * S
    fun slotX(w: Weapon) = if (w == Weapon.KNIFE) tableX - 55f * S else tableX + 50f * S

    fun resize(w: Int, h: Int) {
        W = w.toFloat(); H = h.toFloat(); S = H / 540f; floorY = H * 0.78f
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        stain = bmp
        stainCanvas = Canvas(bmp)
        if (!ready) { spawnStart(); ready = true }
    }

    private fun spawnStart() {
        addHuman(W * 0.14f); addHuman(W * 0.80f); addHuman(W * 0.92f)
    }

    fun addHuman(x: Float = rnd(60f * S, W - 60f * S)) {
        if (humans.size >= 12) {
            val old = humans.firstOrNull { it.dead && it !== grabH } ?: return
            humans.remove(old)
            if (sel === old) sel = null
        }
        humans.add(Human(S, x, floorY))
    }

    fun reset() {
        humans.clear(); blood.clear()
        stain?.eraseColor(Color.TRANSPARENT)
        grabH = null; grabId = -1; sel = null
        spawnStart()
    }

    private fun sound(k: SoundFx.Kind) = SoundFx.play(k, volume)
    private fun fy() = floorY + Random.nextFloat() * (H - floorY) * 0.55f

    // ---------- blood ----------
    private fun emit(x: Float, y: Float, count: Float, speed: Float) {
        if (!bloodOn) return
        val cf = count * goreMul
        var n = cf.toInt()
        if (Random.nextFloat() < cf - n) n++
        repeat(n) {
            if (blood.size < 1500) {
                val a = -1.5708f + (Random.nextFloat() - 0.5f) * 2.4f
                val sp = speed * S * (0.3f + Random.nextFloat())
                blood.add(Blood(x, y, cos(a) * sp, sin(a) * sp, rnd(2f, 5f) * S, fy()))
            }
        }
    }

    private fun burst(x: Float, y: Float, n: Int) {
        if (!bloodOn) return
        repeat((n * goreMul).toInt()) {
            if (blood.size < 1500) {
                val a = Random.nextFloat() * TWO_PI
                val sp = rnd(80f, 450f) * S
                blood.add(Blood(x, y, cos(a) * sp, sin(a) * sp - 100f * S, rnd(2f, 5.5f) * S, fy()))
            }
        }
    }

    private fun stainAt(b: Blood) {
        val c = stainCanvas ?: return
        stainPaint.color = Color.argb(120 + Random.nextInt(80), 110 + Random.nextInt(70), 0, 0)
        rect.set(b.x - b.r * 1.8f, b.y - b.r * 0.8f, b.x + b.r * 1.8f, b.y + b.r * 0.8f)
        c.drawOval(rect, stainPaint)
    }

    // ---------- finger input ----------
    fun tryGrab(id: Int, x: Float, y: Float): Boolean {
        if (grabH != null) return false
        var best: Human? = null
        var bp = -1
        var bd = 48f * S * 48f * S
        for (h in humans) {
            for (i in 0 until Pt.COUNT) {
                val dx = h.x[i] - x; val dy = h.y[i] - y
                val d = dx * dx + dy * dy
                if (d < bd) { bd = d; best = h; bp = i }
            }
        }
        val h = best ?: return false
        grabH = h; grabPt = bp; grabId = id
        fx = x; fy = y; downX = x; downY = y
        downT = System.nanoTime()
        sel = h; selPt = bp; selT = 6f
        return true
    }

    fun moveFinger(id: Int, x: Float, y: Float) {
        if (id == grabId) { fx = x; fy = y }
    }

    fun release(id: Int) {
        val h = grabH ?: return
        if (id != grabId) return
        val dt = (System.nanoTime() - downT) / 1e9f
        val moved = hypot(fx - downX, fy - downY)
        if (dt < 0.2f && moved < 25f * S) punchAt(h, grabPt)
        grabH = null; grabId = -1
        selT = 6f
    }

    private fun kick(h: Human, i: Int, vx: Float, vy: Float) {
        h.px[i] = h.x[i] - vx * STEP
        h.py[i] = h.y[i] - vy * STEP
    }

    private fun punchAt(h: Human, pt: Int) {
        sound(SoundFx.Kind.GRUNT)
        val dir = if (Random.nextBoolean()) 1f else -1f
        kick(h, pt, dir * 700f * S, -300f * S)
        h.hp -= 15f
        burst(h.x[pt], h.y[pt], 8)
        h.limp = 0.8f
    }

    // ---------- weapons on the table ----------
    fun tapTable(x: Float, y: Float): Boolean {
        if (weapon != Weapon.NONE) return false
        val top = tableTop
        if (y < top - 50f * S || y > top + 10f * S) return false
        if (knifeOnTable && abs(x - slotX(Weapon.KNIFE)) < 45f * S) { weapon = Weapon.KNIFE; knifeOnTable = false; return true }
        if (swordOnTable && abs(x - slotX(Weapon.SWORD)) < 65f * S) { weapon = Weapon.SWORD; swordOnTable = false; return true }
        return false
    }

    fun putBack() {
        when (weapon) {
            Weapon.KNIFE -> knifeOnTable = true
            Weapon.SWORD -> swordOnTable = true
            else -> {}
        }
        weapon = Weapon.NONE
    }

    // ---------- gore ----------
    fun options(): List<Pair<String, String>> {
        if (sel == null) return emptyList()
        val l = ArrayList<Pair<String, String>>()
        when (weapon) {
            Weapon.NONE -> {
                l.add("ripArm" to "Rip Arm")
                l.add("split" to "Split in Half")
                l.add("ripHead" to "Rip Head Off")
            }
            Weapon.KNIFE -> {
                l.add("chop" to "Chop")
                l.add("slit" to "Slit Throat")
            }
            Weapon.SWORD -> {
                l.add("slice" to "Slice")
                l.add("stab" to "Stab")
            }
        }
        l.add("done" to "Done")
        return l
    }

    /** Cuts one bone: the pieces on each side become separate ragdolls. */
    private fun cut(h: Human, b: Int, power: Float) {
        if (!h.alive[b]) return
        h.alive[b] = false
        val a = Bone.P[b]; val c = Bone.Q[b]
        var dx = h.x[c] - h.x[a]; var dy = h.y[c] - h.y[a]
        val d = max(1f, sqrt(dx * dx + dy * dy))
        dx /= d; dy /= d
        kick(h, c, dx * power * S, dy * power * S - 200f * S)
        kick(h, a, -dx * power * 0.4f * S, -dy * power * 0.4f * S)
        burst(h.x[a], h.y[a], 25)
        burst(h.x[c], h.y[c], 25)
        h.bleeders.add(Bleeder(a, 4f, 12f, 3f))
        h.bleeders.add(Bleeder(c, 4f, 0f, 3f))
        val oyA = if (a == Pt.HEAD) 14f else 0f
        h.marks.add(Mark(a, 0f, oyA, 5f, red))
        h.marks.add(Mark(c, 0f, 0f, 5f, red))
    }

    private fun slashFx(h: Human) {
        val cx = h.x[Pt.CHEST]; val cy = h.y[Pt.CHEST]
        slash[0] = cx - 60f * S; slash[1] = cy - 45f * S
        slash[2] = cx + 60f * S; slash[3] = cy + 45f * S
        slashT = 0.18f
    }

    fun act(id: String) {
        val h = sel ?: return
        if (id == "done") { if (grabH == null) sel = null; return }
        when (id) {
            "ripArm" -> {
                val arms = listOf(Bone.AL_U, Bone.AR_U).filter { h.alive[it] }
                if (arms.isNotEmpty()) { cut(h, arms.random(), 500f); sound(SoundFx.Kind.SCREAM) }
            }
            "split" -> {
                h.alive[Bone.S_NP] = false
                cut(h, Bone.LT, 450f)
                sound(SoundFx.Kind.PAIN)
            }
            "ripHead" -> {
                h.alive[Bone.S_HEAD] = false
                cut(h, Bone.NECK, 700f)
                sound(SoundFx.Kind.PAIN)
            }
            "chop" -> {
                val limbs = (Bone.AL_U..Bone.LR_L).filter { h.alive[it] }
                if (limbs.isEmpty()) {
                    h.alive[Bone.S_HEAD] = false
                    cut(h, Bone.NECK, 600f)
                } else {
                    val px = h.x[selPt]; val py = h.y[selPt]
                    var best = limbs[0]; var bd = Float.MAX_VALUE
                    for (b in limbs) {
                        val mx = (h.x[Bone.P[b]] + h.x[Bone.Q[b]]) / 2f - px
                        val my = (h.y[Bone.P[b]] + h.y[Bone.Q[b]]) / 2f - py
                        val d = mx * mx + my * my
                        if (d < bd) { bd = d; best = b }
                    }
                    cut(h, best, 400f)
                }
                slashFx(h)
                sound(SoundFx.Kind.SCREAM)
            }
            "slit" -> {
                h.slit = true
                h.bleeders.add(Bleeder(Pt.NECK, 4f, 45f, 10f))
                burst(h.x[Pt.NECK], h.y[Pt.NECK], 25)
                slashFx(h)
                sound(SoundFx.Kind.COUGH)
            }
            "slice" -> {
                h.alive[Bone.S_NP] = false
                if (Random.nextBoolean()) {
                    h.alive[Bone.S_HEAD] = false
                    cut(h, Bone.UT, 500f)
                } else {
                    cut(h, Bone.LT, 500f)
                }
                slashFx(h)
                sound(SoundFx.Kind.COUGH)
            }
            "stab" -> {
                h.marks.add(Mark(Pt.CHEST, rnd(-5f, 5f), rnd(-6f, 6f), 4f, red))
                h.bleeders.add(Bleeder(Pt.CHEST, 5f, 22f, 4f))
                h.hp -= 20f
                kick(h, Pt.CHEST, (if (Random.nextBoolean()) 200f else -200f) * S, 0f)
                burst(h.x[Pt.CHEST], h.y[Pt.CHEST], 20)
                slashFx(h)
                sound(SoundFx.Kind.COUGH)
            }
        }
        sound(SoundFx.Kind.SPLAT)
        selT = max(selT, 6f)
    }

    // ---------- simulation ----------
    private fun phys(h: Human) {
        val g = 1800f * S * room.gravity
        val standing = !h.dead && h.intact() && h.limp <= 0f && h !== grabH
        val damp = if (standing) 0.9f else 0.998f
        for (i in 0 until Pt.COUNT) {
            val vx = (h.x[i] - h.px[i]) * damp
            val vy = (h.y[i] - h.py[i]) * damp
            h.px[i] = h.x[i]; h.py[i] = h.y[i]
            h.x[i] += vx
            h.y[i] += vy + g * STEP * STEP
        }
        if (standing) {
            h.x[Pt.PELVIS] += (h.wanderX - h.x[Pt.PELVIS]) * 0.05f
            h.y[Pt.PELVIS] += (floorY - 76f * S - h.y[Pt.PELVIS]) * 0.2f
            val sw = h.swayOffset()
            for (i in 0 until Pt.COUNT) {
                if (i == Pt.PELVIS || !h.attached(i)) continue
                val k = if (i in 4..7) 0.1f else 0.12f
                val sx = if (i < 3) sw * (3 - i) / 3f else 0f
                val tx = h.x[Pt.PELVIS] + (Pt.POSE_X[i] + sx) * S
                val ty = h.y[Pt.PELVIS] + Pt.POSE_Y[i] * S
                h.x[i] += (tx - h.x[i]) * k
                h.y[i] += (ty - h.y[i]) * k
            }
        }
        if (h === grabH) {
            val p = grabPt
            h.x[p] += (fx - h.x[p]) * 0.4f
            h.y[p] += (fy - h.y[p]) * 0.4f
        }
        repeat(6) {
            for (b in 0 until Bone.COUNT) {
                if (!h.alive[b]) continue
                val a = Bone.P[b]; val c = Bone.Q[b]
                val dx = h.x[c] - h.x[a]; val dy = h.y[c] - h.y[a]
                val d = sqrt(dx * dx + dy * dy)
                if (d < 1e-4f) continue
                if (Bone.MIN[b] && d >= h.len[b]) continue
                val k = (d - h.len[b]) / d * 0.5f
                h.x[a] += dx * k; h.y[a] += dy * k
                h.x[c] -= dx * k; h.y[c] -= dy * k
            }
            for (i in 0 until Pt.COUNT) {
                if (h.y[i] > floorY) h.y[i] = floorY
                if (h.x[i] < 8f * S) h.x[i] = 8f * S
                else if (h.x[i] > W - 8f * S) h.x[i] = W - 8f * S
            }
        }
        for (i in 0 until Pt.COUNT) {
            if (h.y[i] >= floorY - 0.5f) {
                h.px[i] = h.x[i] - (h.x[i] - h.px[i]) * 0.7f
                val vy = h.y[i] - h.py[i]
                if (vy > 0f) h.py[i] = h.y[i] + vy * 0.15f
            }
        }
    }

    private fun gameplay(dt: Float) {
        for (h in humans) {
            h.sway += dt * 1.5f
            h.limp = if (h === grabH) 1f else max(0f, h.limp - dt)
            val standing = !h.dead && h.intact() && h.limp <= 0f
            if (standing) {
                h.dirT -= dt
                if (h.dirT <= 0f) { h.dirT = 1f + Random.nextFloat() * 3f; h.dir = Random.nextInt(-1, 2) }
                h.wanderX = (h.wanderX + h.dir * 20f * S * dt).coerceIn(40f * S, W - 40f * S)
            } else {
                h.wanderX = h.x[Pt.PELVIS]
            }
            val bi = h.bleeders.iterator()
            while (bi.hasNext()) {
                val b = bi.next()
                b.t -= dt
                if (b.t <= 0f) { bi.remove(); continue }
                val wx = h.x[b.pt] + (Random.nextFloat() - 0.5f) * 2f * b.spread * S
                emit(wx, h.y[b.pt], 70f * dt, 200f)
                if (!h.dead) h.hp -= b.rate * dt
            }
            if (!h.dead && (h.hp <= 0f || !h.intact())) {
                if (h.hp <= 0f && h.intact()) sound(SoundFx.Kind.PAIN)
                h.dead = true
            }
        }
    }

    fun update(dt: Float) {
        if (!ready) return
        slashT = max(0f, slashT - dt)
        if (grabH == null) {
            selT -= dt
            if (selT <= 0f) sel = null
        }
        acc = min(acc + dt, 0.05f)
        while (acc >= STEP) {
            for (h in humans) phys(h)
            acc -= STEP
        }
        gameplay(dt)

        val it2 = blood.iterator()
        while (it2.hasNext()) {
            val b = it2.next()
            b.vy += 1400f * S * room.gravity * dt
            b.x += b.vx * dt
            b.y += b.vy * dt
            if (b.y >= b.fy) { stainAt(b); it2.remove() }
            else if (b.x < -50f || b.x > W + 50f) it2.remove()
        }
    }
}

// =====================================================================
// GAME VIEW: drawing + touch
// =====================================================================
class GameView(ctx: Context, room: Room, private val onMenu: () -> Unit) :
    SurfaceView(ctx), SurfaceHolder.Callback, Runnable {

    private val world = World(ctx, room)
    private val lock = Any()
    @Volatile private var running = false
    private var thread: Thread? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    private val menuR = RectF(); private val addR = RectF()
    private val resetR = RectF(); private val putR = RectF()
    private var stars = FloatArray(0)

    private val outline = Color.rgb(150, 150, 165)
    private val base = Color.rgb(236, 236, 242)
    private val legBones = intArrayOf(Bone.LL_U, Bone.LL_L, Bone.LR_U, Bone.LR_L)
    private val bodyBones = intArrayOf(Bone.LT, Bone.UT, Bone.NECK)
    private val armBones = intArrayOf(Bone.AL_U, Bone.AL_L, Bone.AR_U, Bone.AR_L)

    init { holder.addCallback(this) }

    // ---------- surface / loop ----------
    override fun surfaceCreated(h: SurfaceHolder) {
        running = true
        thread = Thread(this).also { it.start() }
    }

    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hh: Int) {
        synchronized(lock) {
            world.resize(w, hh)
            layoutUi()
        }
    }

    override fun surfaceDestroyed(h: SurfaceHolder) {
        running = false
        try { thread?.join() } catch (e: InterruptedException) { }
        thread = null
    }

    override fun run() {
        var last = System.nanoTime()
        while (running) {
            if (!world.ready) { Thread.sleep(16); continue }
            val c: Canvas? = try { holder.lockCanvas() } catch (e: Exception) { null }
            if (c == null) { Thread.sleep(16); continue }
            val now = System.nanoTime()
            val dt = min(0.033f, (now - last) / 1e9f)
            last = now
            try {
                synchronized(lock) { world.update(dt); drawAll(c) }
            } finally {
                holder.unlockCanvasAndPost(c)
            }
            val spent = (System.nanoTime() - now) / 1_000_000L
            if (spent < 14L) Thread.sleep(14L - spent)
        }
    }

    // ---------- input ----------
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!world.ready) return true
        synchronized(lock) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                    val i = e.actionIndex
                    val x = e.getX(i); val y = e.getY(i)
                    if (!uiTap(x, y)) world.tryGrab(e.getPointerId(i), x, y)
                }
                MotionEvent.ACTION_MOVE -> {
                    for (i in 0 until e.pointerCount) world.moveFinger(e.getPointerId(i), e.getX(i), e.getY(i))
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> world.release(e.getPointerId(e.actionIndex))
                MotionEvent.ACTION_CANCEL -> world.release(world.grabId)
            }
        }
        return true
    }

    private fun layoutUi() {
        val s = world.S; val m = 18f * s
        menuR.set(m, m, m + 100f * s, m + 46f * s)
        addR.set(menuR.right + m, m, menuR.right + m + 150f * s, m + 46f * s)
        resetR.set(addR.right + m, m, addR.right + m + 110f * s, m + 46f * s)
        putR.set(m, world.H - m - 56f * s, m + 170f * s, world.H - m)
        val rng = java.util.Random(9)
        stars = FloatArray(160) { rng.nextFloat() }
    }

    private fun optRect(i: Int): RectF {
        val s = world.S; val m = 18f * s; val w = 230f * s; val h = 54f * s
        val top = world.H * 0.16f + i * (h + 10f * s)
        return RectF(world.W - m - w, top, world.W - m, top + h)
    }

    private fun uiTap(x: Float, y: Float): Boolean {
        when {
            menuR.contains(x, y) -> { post { onMenu() }; return true }
            addR.contains(x, y) -> { world.addHuman(); return true }
            resetR.contains(x, y) -> { world.reset(); return true }
            putR.contains(x, y) && world.weapon != Weapon.NONE -> { world.putBack(); return true }
        }
        val opts = world.options()
        for (i in opts.indices) {
            if (optRect(i).contains(x, y)) { world.act(opts[i].first); return true }
        }
        return world.tapTable(x, y)
    }

    // ---------- drawing helpers ----------
    private fun drawPolys(c: Canvas, polys: List<Poly>) {
        for (p in polys) {
            path.reset()
            path.moveTo(p.xy[0], p.xy[1])
            var i = 2
            while (i < p.xy.size) { path.lineTo(p.xy[i], p.xy[i + 1]); i += 2 }
            path.close()
            paint.style = Paint.Style.FILL
            paint.color = p.color
            c.drawPath(path, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f
            paint.color = Color.rgb(20, 10, 10)
            c.drawPath(path, paint)
        }
    }

    private fun weaponAt(c: Canvas, w: Weapon, x: Float, top: Float) {
        val s = world.S
        c.save()
        c.translate(x, top - 8f * s)
        c.scale(s, s)
        drawPolys(c, Shapes.weapons.getValue(w))
        c.restore()
    }

    private fun button(c: Canvas, r: RectF, label: String, alpha: Int = 200) {
        val s = world.S
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(alpha, 40, 40, 50)
        c.drawRoundRect(r, 14f, 14f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f
        paint.color = Color.argb(alpha, 200, 60, 60)
        c.drawRoundRect(r, 14f, 14f, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(min(255, alpha + 40), 255, 255, 255)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 18f * s
        c.drawText(label, r.centerX(), r.centerY() + paint.textSize * 0.35f, paint)
    }

    // ---------- rooms ----------
    private fun drawRoom(c: Canvas, w: World) {
        val r = w.room; val s = w.S
        val tm = System.nanoTime() / 1e9f
        c.drawColor(r.wall)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        when (r.pattern) {
            0 -> {
                paint.color = Color.argb(35, 255, 255, 255)
                var gx = 0f
                while (gx < w.W) { c.drawLine(gx, 0f, gx, w.floorY, paint); gx += 90f * s }
                var gy = 0f
                while (gy < w.floorY) { c.drawLine(0f, gy, w.W, gy, paint); gy += 90f * s }
            }
            1 -> {
                paint.color = r.line
                var gx = 0f
                while (gx < w.W) { c.drawLine(gx, 0f, gx, w.floorY, paint); gx += 60f * s }
                var gy = 0f
                while (gy < w.floorY) { c.drawLine(0f, gy, w.W, gy, paint); gy += 60f * s }
                val xs = floatArrayOf(0.15f, 0.35f, 0.65f, 0.85f)
                for (f in xs) {
                    val hx = w.W * f
                    paint.style = Paint.Style.STROKE
                    paint.color = Color.rgb(90, 90, 95)
                    paint.strokeWidth = 5f * s
                    c.drawLine(hx, 0f, hx, 90f * s, paint)
                    rect.set(hx - 14f * s, 78f * s, hx + 14f * s, 120f * s)
                    c.drawArc(rect, 270f, 200f, false, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = Color.rgb(150, 30, 30)
                    c.drawRoundRect(hx - 22f * s, 118f * s, hx + 22f * s, 190f * s, 18f, 18f, paint)
                    paint.color = Color.rgb(235, 220, 210)
                    c.drawRect(hx - 4f * s, 124f * s, hx + 4f * s, 180f * s, paint)
                }
            }
            2 -> {
                paint.color = r.line
                var row = 0
                var gy = 0f
                while (gy < w.floorY) {
                    c.drawLine(0f, gy, w.W, gy, paint)
                    var gx = if (row % 2 == 0) 0f else 36f * s
                    while (gx < w.W) { c.drawLine(gx, gy, gx, min(gy + 36f * s, w.floorY), paint); gx += 72f * s }
                    gy += 36f * s
                    row++
                }
                paint.style = Paint.Style.FILL
                for (f in floatArrayOf(0.2f, 0.8f)) {
                    val tx = w.W * f
                    val fl = 14f * s + sin(tm * 9f + f * 10f) * 3f * s
                    paint.color = Color.argb(30, 255, 150, 40)
                    c.drawCircle(tx, 150f * s, 120f * s, paint)
                    paint.color = Color.rgb(80, 55, 35)
                    c.drawRect(tx - 4f * s, 160f * s, tx + 4f * s, 210f * s, paint)
                    paint.color = Color.rgb(255, 140, 30)
                    c.drawCircle(tx, 145f * s, fl, paint)
                    paint.color = Color.rgb(255, 220, 90)
                    c.drawCircle(tx, 148f * s, fl * 0.55f, paint)
                }
            }
            else -> {
                paint.style = Paint.Style.FILL
                paint.color = Color.WHITE
                var i = 0
                while (i + 1 < stars.size) {
                    c.drawCircle(stars[i] * w.W, stars[i + 1] * w.floorY, 1.5f * s, paint)
                    i += 2
                }
                paint.color = Color.rgb(60, 110, 200)
                c.drawCircle(w.W * 0.8f, w.H * 0.2f, 55f * s, paint)
                paint.color = Color.rgb(70, 160, 90)
                c.drawCircle(w.W * 0.8f - 15f * s, w.H * 0.2f - 5f * s, 18f * s, paint)
            }
        }

        paint.style = Paint.Style.FILL
        paint.color = r.floor
        c.drawRect(0f, w.floorY, w.W, w.H, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.color = r.line
        when (r.pattern) {
            0, 1 -> {
                var gx = 0f
                while (gx < w.W) { c.drawLine(gx, w.floorY, gx, w.H, paint); gx += 80f * s }
                for (k in 1..3) {
                    val y = w.floorY + (w.H - w.floorY) * k / 4f
                    c.drawLine(0f, y, w.W, y, paint)
                }
            }
            2 -> {
                for (k in 1..3) {
                    val y = w.floorY + (w.H - w.floorY) * k / 4f
                    c.drawLine(0f, y, w.W, y, paint)
                }
                var gx = 0f
                var row = 0
                while (gx < w.W) {
                    val xx = gx + (row % 2) * 40f * s
                    c.drawLine(xx, w.floorY, xx, w.H, paint)
                    gx += 110f * s
                    row++
                }
            }
            else -> {
                paint.style = Paint.Style.FILL
                paint.color = Color.rgb(100, 105, 120)
                val fr = floatArrayOf(0.12f, 0.4f, 0.7f, 0.9f)
                for (k in fr.indices) {
                    val cx = w.W * fr[k]
                    val cy = w.floorY + (w.H - w.floorY) * (0.35f + 0.2f * (k % 2))
                    rect.set(cx - 60f * s, cy - 14f * s, cx + 60f * s, cy + 14f * s)
                    c.drawOval(rect, paint)
                }
            }
        }
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(70, 0, 0, 0)
        c.drawRect(0f, w.floorY - 3f * s, w.W, w.floorY + 3f * s, paint)
    }

    // ---------- mannequin ragdoll ----------
    private fun stick(c: Canvas, h: Human, b: Int, s: Float) {
        if (!h.alive[b] || Bone.W[b] <= 0f) return
        val x1 = h.x[Bone.P[b]]; val y1 = h.y[Bone.P[b]]
        val x2 = h.x[Bone.Q[b]]; val y2 = h.y[Bone.Q[b]]
        val w = Bone.W[b] * s
        paint.color = outline
        paint.strokeWidth = w + 3f * s
        c.drawLine(x1, y1, x2, y2, paint)
        paint.color = base
        paint.strokeWidth = w
        c.drawLine(x1, y1, x2, y2, paint)
        val o = w * 0.25f
        paint.strokeWidth = w * 0.35f
        paint.color = Color.argb(60, 90, 90, 120)
        c.drawLine(x1 + o, y1 + o, x2 + o, y2 + o, paint)
        paint.color = Color.argb(210, 255, 255, 255)
        c.drawLine(x1 - o, y1 - o, x2 - o, y2 - o, paint)
    }

    private fun shoe(c: Canvas, h: Human, foot: Int, knee: Int, s: Float) {
        val dx = h.x[foot] - h.x[knee]
        val dy = h.y[foot] - h.y[knee]
        c.save()
        c.translate(h.x[foot], h.y[foot])
        c.rotate(Math.toDegrees(atan2(dy, dx).toDouble()).toFloat() - 90f)
        paint.style = Paint.Style.FILL
        paint.color = outline
        rect.set(-15.5f * s, -12.5f * s, 15.5f * s, 3f * s)
        c.drawOval(rect, paint)
        paint.color = base
        rect.set(-14f * s, -11f * s, 14f * s, 1.5f * s)
        c.drawOval(rect, paint)
        paint.color = Color.argb(210, 255, 255, 255)
        rect.set(-9f * s, -9f * s, 3f * s, -4f * s)
        c.drawOval(rect, paint)
        c.restore()
        paint.style = Paint.Style.STROKE
    }

    private fun drawHuman(c: Canvas, h: Human, s: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        for (b in legBones) stick(c, h, b, s)
        shoe(c, h, Pt.FT_L, Pt.KN_L, s)
        shoe(c, h, Pt.FT_R, Pt.KN_R, s)
        for (b in bodyBones) stick(c, h, b, s)

        // head: shaded white sphere
        val hx = h.x[Pt.HEAD]; val hy = h.y[Pt.HEAD]; val hr = 17f * s
        paint.style = Paint.Style.FILL
        paint.color = outline
        c.drawCircle(hx, hy, hr + 1.5f * s, paint)
        headPaint.shader = RadialGradient(
            hx - 6f * s, hy - 7f * s, hr * 1.6f,
            intArrayOf(Color.WHITE, Color.rgb(228, 228, 235), Color.rgb(160, 160, 175)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(hx, hy, hr, headPaint)

        paint.style = Paint.Style.STROKE
        for (b in armBones) stick(c, h, b, s)

        paint.style = Paint.Style.FILL
        for (m in h.marks) {
            paint.color = m.color
            c.drawCircle(h.x[m.pt] + m.ox * s, h.y[m.pt] + m.oy * s, m.r * s, paint)
        }
        if (h.slit) {
            val dx = h.x[Pt.NECK] - h.x[Pt.HEAD]; val dy = h.y[Pt.NECK] - h.y[Pt.HEAD]
            val d = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
            val nx = -dy / d; val ny = dx / d
            val cx = h.x[Pt.NECK] - dx * 0.65f; val cy = h.y[Pt.NECK] - dy * 0.65f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * s
            paint.color = Color.rgb(160, 0, 0)
            c.drawLine(cx - nx * 9f * s, cy - ny * 9f * s, cx + nx * 9f * s, cy + ny * 9f * s, paint)
        }
        paint.strokeCap = Paint.Cap.BUTT
    }

    private fun drawAll(c: Canvas) {
        val w = world
        val s = w.S
        drawRoom(c, w)
        w.stain?.let { c.drawBitmap(it, 0f, 0f, null) }

        val tx = w.tableX; val top = w.tableTop
        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(120, 80, 45)
        c.drawRect(tx - 125f * s, top, tx + 125f * s, top + 14f * s, paint)
        paint.color = Color.rgb(95, 62, 35)
        c.drawRect(tx - 115f * s, top + 14f * s, tx - 101f * s, w.floorY, paint)
        c.drawRect(tx + 101f * s, top + 14f * s, tx + 115f * s, w.floorY, paint)
        if (w.knifeOnTable) weaponAt(c, Weapon.KNIFE, w.slotX(Weapon.KNIFE) - 13f * s, top)
        if (w.swordOnTable) weaponAt(c, Weapon.SWORD, w.slotX(Weapon.SWORD) - 39f * s, top)

        for (h in w.humans) if (h.dead) drawHuman(c, h, s)
        for (h in w.humans) if (!h.dead) drawHuman(c, h, s)

        paint.style = Paint.Style.FILL
        paint.color = Color.rgb(170, 0, 0)
        for (b in w.blood) c.drawCircle(b.x, b.y, b.r, paint)

        if (w.slashT > 0f) {
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 6f * s
            paint.color = Color.argb((w.slashT / 0.18f * 255f).toInt().coerceIn(0, 255), 255, 255, 255)
            c.drawLine(w.slash[0], w.slash[1], w.slash[2], w.slash[3], paint)
            paint.strokeCap = Paint.Cap.BUTT
        }

        if (w.grabH != null) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            paint.color = Color.argb(160, 255, 255, 255)
            c.drawCircle(w.fx, w.fy, 26f * s, paint)
        }

        button(c, menuR, "MENU")
        button(c, addR, "+ HUMAN")
        button(c, resetR, "RESET")
        if (w.weapon != Weapon.NONE) button(c, putR, "PUT BACK")
        val opts = w.options()
        for (i in opts.indices) button(c, optRect(i), opts[i].second, 230)

        val wname = when (w.weapon) {
            Weapon.KNIFE -> "Butcher Knife"
            Weapon.SWORD -> "Sword"
            else -> "Bare hands"
        }
        val status = when {
            w.grabH != null -> "Holding - tap an action with another finger"
            w.sel != null -> "Pick an action ($wname)"
            else -> "Drag a human to grab. Tap = punch. Tap a weapon on the table. ($wname)"
        }
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(220, 255, 255, 255)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 16f * s
        c.drawText(status, w.W * 0.6f, 44f * s, paint)
    }
}

// =====================================================================
// SCREENS
// =====================================================================
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER
        root.setBackgroundColor(Color.rgb(20, 0, 0))

        val title = TextView(this)
        title.text = "RAGDOLL GORE"
        title.textSize = 38f
        title.setTextColor(Color.rgb(210, 25, 25))
        title.gravity = Gravity.CENTER
        title.setPadding(0, 0, 0, 30)
        root.addView(title)

        root.addView(menuButton("PLAY") {
            startActivity(Intent(this@MainActivity, RoomActivity::class.java))
        })
        root.addView(menuButton("SETTINGS") {
            startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
        })
        root.addView(menuButton("QUIT") { finish() })

        val warn = TextView(this)
        warn.text = "Mature content: gore and violence (18+)"
        warn.setTextColor(Color.GRAY)
        warn.gravity = Gravity.CENTER
        warn.setPadding(0, 30, 0, 0)
        root.addView(warn)

        setContentView(root)
    }

    private fun menuButton(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.layoutParams = LinearLayout.LayoutParams(600, LinearLayout.LayoutParams.WRAP_CONTENT)
        b.setOnClickListener { onClick() }
        return b
    }
}

class RoomActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER_HORIZONTAL
        root.setPadding(40, 30, 40, 30)
        root.setBackgroundColor(Color.rgb(20, 0, 0))

        val title = TextView(this)
        title.text = "CHOOSE A ROOM"
        title.textSize = 28f
        title.setTextColor(Color.rgb(210, 25, 25))
        title.gravity = Gravity.CENTER
        title.setPadding(0, 0, 0, 20)
        root.addView(title)

        for (i in ROOMS.indices) {
            val b = Button(this)
            b.text = ROOMS[i].name + "  -  " + ROOMS[i].blurb
            b.layoutParams = LinearLayout.LayoutParams(900, LinearLayout.LayoutParams.WRAP_CONTENT)
            b.setOnClickListener {
                val intent = Intent(this@RoomActivity, GameActivity::class.java)
                intent.putExtra("room", i)
                startActivity(intent)
            }
            root.addView(b)
        }
        val back = Button(this)
        back.text = "BACK"
        back.layoutParams = LinearLayout.LayoutParams(900, LinearLayout.LayoutParams.WRAP_CONTENT)
        back.setOnClickListener { finish() }
        root.addView(back)

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.rgb(20, 0, 0))
        scroll.addView(root)
        setContentView(scroll)
    }
}

class SettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ctx = this
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(80, 40, 80, 40)
        root.setBackgroundColor(Color.rgb(20, 0, 0))

        fun label(t: String): TextView {
            val tv = TextView(ctx)
            tv.text = t
            tv.setTextColor(Color.WHITE)
            tv.textSize = 18f
            tv.setPadding(0, 20, 0, 6)
            return tv
        }

        root.addView(label("Volume"))
        val vol = SeekBar(this)
        vol.max = 100
        vol.progress = Prefs.volume(this)
        vol.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { Prefs.setVolume(ctx, p) }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        root.addView(vol)

        val blood = Switch(this)
        blood.text = "Blood"
        blood.setTextColor(Color.WHITE)
        blood.isChecked = Prefs.blood(this)
        blood.setOnCheckedChangeListener { _, v -> Prefs.setBlood(ctx, v) }
        root.addView(blood)

        val names = arrayOf("Low", "Medium", "Extreme")
        val goreLabel = label("Gore level: " + names[Prefs.gore(this)])
        root.addView(goreLabel)
        val gore = SeekBar(this)
        gore.max = 2
        gore.progress = Prefs.gore(this)
        gore.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                Prefs.setGore(ctx, p)
                goreLabel.text = "Gore level: " + names[p]
            }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        root.addView(gore)

        val back = Button(this)
        back.text = "BACK"
        back.setOnClickListener { finish() }
        root.addView(back)

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.rgb(20, 0, 0))
        scroll.addView(root)
        setContentView(scroll)
    }
}

class GameActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val idx = intent.getIntExtra("room", 0).coerceIn(0, ROOMS.size - 1)
        setContentView(GameView(this, ROOMS[idx]) { finish() })
    }

    @Suppress("DEPRECATION")
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }
}
