package me.rrmm.yinduo.pond

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 池子里一切会动的东西的纯逻辑状态 —— 逐行移植 iOS PondKit/Simulation/PondScene.swift。
 * 鱼 = 程序化脊柱（链式跟随 + Lighthill 行波）+ 游姿状态机；字 = 入水 → 漂沉 → 被鱼吃；粒子 = 水珠/气泡/泡沫圈。
 * 坐标单位：dp（和 iOS 的 pt 对应），原点池子左上。
 */
class PondScene(theme: PondTheme, seed: Long = 0x5EED) {
    class Splash(val x: Float, val y: Float, val radius: Float, val strength: Float)

    var sizeX = 1f; private set
    var sizeY = 1f; private set
    var theme: PondTheme = theme; private set
    val school = ArrayList<FishAgent>()
    val glyphs = ArrayList<FloatingGlyph>()
    val particles = ArrayList<Particle>()
    /** 本帧要注入波动模拟的扰动（dp），渲染器取走后清空。 */
    val pendingSplashes = ArrayList<Splash>()
    var energy = 0f
    var time = 0.0; private set
    /** 0…1 人声/中高频亮度（焦散变亮、流得快） */
    var beatGlow = 0f
    var waveCalm = 0f; private set
    var onEvent: ((PondEvent) -> Unit)? = null

    private val rng = SplitMix64(seed)
    private var ambientClock = 0f
    private var nextGlyphID = 1
    private val area get() = sqrt(sizeX * sizeY)
    private var calmClock = 0f
    private var lastDrag: FloatArray? = null
    private var lastDragAt = 0L

    fun resize(w: Float, h: Float) {
        val nx = max(w, 1f); val ny = max(h, 1f)
        if (nx == sizeX && ny == sizeY) return
        val ox = sizeX; val oy = sizeY
        sizeX = nx; sizeY = ny
        if (ox <= 1f) return
        val kx = nx / ox; val ky = ny / oy
        for (f in school) {
            f.px *= kx; f.py *= ky
            for (n in 0 until FishAgent.NODES) { f.sx[n] *= kx; f.sy[n] *= ky }
        }
        for (g in glyphs) { g.x *= kx; g.y *= ky }
    }

    fun setTheme(t: PondTheme) { theme = t }

    /** 换鱼：同种保留位置，新增的随机放进池子。 */
    fun setFish(species: List<FishSpecies>) {
        val pool = ArrayList(school)
        val kept = ArrayList<FishAgent>()
        for (sp in species) {
            val i = pool.indexOfFirst { it.species.id == sp.id }
            if (i >= 0) { val a = pool.removeAt(i); a.species = sp; kept.add(a) } else kept.add(spawn(sp, kept.size))
        }
        school.clear(); school.addAll(kept)
    }

    private fun spawn(sp: FishSpecies, index: Int): FishAgent {
        val px = rng.next(0.2f, 0.8f) * sizeX
        val py = rng.next(0.25f, 0.75f) * sizeY
        val a = FishAgent(sp, px, py)
        a.heading = rng.next(-PI.toFloat(), PI.toFloat())
        a.cruise = rng.next(sp.speedLo, sp.speedHi)
        a.maxSpeed = a.cruise * rng.next(1.6f, 1.95f)
        a.speed = a.cruise * rng.next(0.7f, 1.0f)
        a.turnStrength = rng.next(4.2f, 6.6f)
        a.wanderSeed = rng.next(0f, 100f)
        a.reactivity = rng.next(0.4f, 1f)
        a.swimPhase = rng.next(0f, 6.28f)
        a.depth = min(0.95f, max(0.05f, sp.depth + rng.next(-0.15f, 0.15f)))
        a.targetDepth = a.depth
        a.depthTimer = rng.next(3f, 9f)
        a.lengthScale = rng.next(0.92f, 1.08f)
        a.enter(FishAgent.State.GLIDE, rng)
        val L = a.length(sizeX, sizeY) / (FishAgent.NODES - 1)
        val bx = -cos(a.heading) * L; val by = -sin(a.heading) * L
        for (n in 0 until FishAgent.NODES) { a.sx[n] = px + bx * n; a.sy[n] = py + by * n }
        return a
    }

    // ---------------------------------------------------------------- 交互

    fun touch(x: Float, y: Float, strength: Float = 1f) {
        pendingSplashes.add(Splash(x, y, 11f, -14f * strength))
        spawnFoamRing(x, y, 16f, 0.35f)
        spawnDroplets(x, y, 4, 6f, 20f, 60f, 50f, 110f, 1.0f, 2.0f)
        spawnBubbles(x, y, 2, 8f)
        scare(x, y, strength)
        lastDrag = floatArrayOf(x, y); lastDragAt = System.nanoTime()
        onEvent?.invoke(PondEvent.Touch(normX(x), strength.coerceIn(0f, 1f)))
    }

    fun drag(x: Float, y: Float) {
        pendingSplashes.add(Splash(x, y, 7f, -3.5f))
        scare(x, y, 0.7f)
        val cb = onEvent ?: return
        val now = System.nanoTime()
        var speed = 0f
        lastDrag?.let { l ->
            val dt = max((now - lastDragAt) / 1e9f, 1f / 240)
            speed = hypot(x - l[0], y - l[1]) / dt / max(area, 1f)
        }
        lastDrag = floatArrayOf(x, y); lastDragAt = now
        cb(PondEvent.Drag(normX(x), speed))
    }

    private fun normX(x: Float) = (x / max(sizeX, 1f)).coerceIn(0f, 1f)

    // ---------------------------------------------------------------- 音乐节拍（只动水面，不吓鱼）
    private var lastPulseAt = -10.0
    private val pulseRng = SplitMix64(0xBEA7)

    fun pulse(strength: Float, radius: Float? = null): Boolean {
        val s = strength.coerceIn(0f, 1f)
        if (s <= 0.01f || sizeX <= 1f || time - lastPulseAt < 0.25) return false
        val r = (radius ?: (area * 0.055f)).coerceIn(14f, 48f)
        var qx = sizeX * 0.5f; var qy = sizeY * 0.5f
        if (clearance(qx, qy) < 0) {
            var best = 0f; var found = false
            repeat(24) {
                val cx = pulseRng.next(0.12f, 0.88f) * sizeX; val cy = pulseRng.next(0.15f, 0.85f) * sizeY
                val m = clearance(cx, cy)
                if (m >= best) { best = m; qx = cx; qy = cy; found = true }
            }
            if (!found) return false
        }
        lastPulseAt = time
        pendingSplashes.add(Splash(qx, qy, r, -11f * (0.3f + 0.7f * s)))
        for (f in school) {
            val L = f.length(sizeX, sizeY)
            val d = f.distanceTo(qx, qy)
            val reach = L * 2.4f
            if (d < reach) f.nudge(s * (1 - d / reach) + 0.15f * s)
        }
        return true
    }

    private fun clearance(x: Float, y: Float): Float {
        var best = Float.MAX_VALUE
        for (f in school) best = min(best, f.distanceTo(x, y) - f.length(sizeX, sizeY))
        return best
    }

    fun calm(seconds: Float = 1.5f) {
        if (time - lastPulseAt >= 3) return
        calmClock = max(calmClock, seconds.coerceIn(0.5f, 2f))
    }

    fun cancelCalm() { calmClock = 0f; waveCalm = 0f }

    private fun stepCalm(dt: Float) {
        if (calmClock > 0) {
            calmClock = max(0f, calmClock - dt)
            waveCalm = min(1f, waveCalm + dt / 0.25f)
            if (calmClock < 0.4f) waveCalm = min(waveCalm, calmClock / 0.4f)
            beatGlow *= exp(-dt * 3)
        } else waveCalm = max(0f, waveCalm - dt / 0.3f)
    }

    private fun scare(qx: Float, qy: Float, power: Float) {
        for (f in school) {
            val L = f.length(sizeX, sizeY)
            val d = f.distanceTo(qx, qy)
            val near = L * 0.9f * (0.8f + power * 0.4f)
            val far = L * 2.6f
            if (d >= far) continue
            if (d < near) f.startle(qx, qy, rng.next(0f, 0.05f), 1f, rng)
            else {
                val k = 1 - (d - near) / (far - near)
                if (rng.next(0f, 1f) < 0.35f + k * 0.6f)
                    f.startle(qx, qy, rng.next(0.12f, 0.35f) + (1 - f.reactivity) * 0.2f, 0.45f + k * 0.4f, rng)
            }
        }
    }

    /** 一个字在 (x,y) 入水：溅水花，然后边漂边沉；一部分是鱼食。 */
    fun land(text: String, x: Float, y: Float, fontSize: Float = 34f, color: Int = 0xFFFFFFFF.toInt(),
             rotation: Float = 0f): Int {
        val g = makeGlyph(text, fontSize, color)
        g.x = x; g.y = y
        g.rotation = rotation
        g.phase = FloatingGlyph.Phase.SINKING
        g.alpha = 1f
        glyphs.add(g)
        impact(g)
        return g.id
    }

    private fun makeGlyph(ch: String, fontSize: Float, color: Int): FloatingGlyph {
        val g = FloatingGlyph(ch, fontSize, color)
        g.id = nextGlyphID++
        g.spin = rng.next(-0.6f, 0.6f)
        g.seed = rng.next(0f, 100f)
        g.edible = rng.next(0f, 1f) < theme.feedRatio
        g.sinkTime = if (g.edible) rng.next(7f, 9.5f) else rng.next(4.5f, 6f)
        g.vx = rng.next(-9f, 9f); g.vy = rng.next(-6f, 6f)
        return g
    }

    // ---------------------------------------------------------------- 每帧

    fun step(rawDt: Double) {
        val dt = rawDt.coerceIn(0.0, 1.0 / 20).toFloat()
        time += dt
        stepAmbient(dt)
        stepCalm(dt)
        stepGlyphs(dt)
        stepFish(dt)
        stepParticles(dt)
    }

    private fun stepAmbient(dt: Float) {
        ambientClock += dt * theme.ambientRipples * (1 + energy * 1.5f)
        while (ambientClock > 1) {
            ambientClock -= 1
            pendingSplashes.add(Splash(rng.next(0.05f, 0.95f) * sizeX, rng.next(0.05f, 0.95f) * sizeY,
                rng.next(2.5f, 4f), rng.next(-2.5f, -1.2f)))
        }
    }

    private fun stepGlyphs(dt: Float) {
        for (g in glyphs) {
            when (g.phase) {
                FloatingGlyph.Phase.PENDING -> {
                    g.delay -= dt
                    if (g.delay <= 0) { g.phase = FloatingGlyph.Phase.SINKING; g.age = 0f; g.alpha = 1f; impact(g) }
                }
                FloatingGlyph.Phase.SINKING -> {
                    g.age += dt
                    val t = min(g.age / g.sinkTime, 1f)
                    val plunge = 0.14f * (1 - exp(-g.age * 7))
                    g.depth = min(1f, plunge + 0.86f * t.pow(1.15f))
                    g.alpha = 1 - smooth01((t - 0.72f) / 0.28f)
                    g.scale = 1 - g.depth * 0.22f + exp(-g.age * 6) * sin(g.age * 18) * 0.03f
                    g.x += (g.vx + sin(g.age * 1.3f + g.seed) * 5) * dt
                    g.y += (g.vy + cos(g.age * 0.9f + g.seed) * 3) * dt
                    val damp = exp(-0.7f * dt); g.vx *= damp; g.vy *= damp
                    g.rotation += g.spin * dt * exp(-g.age * 0.5f)
                    if (t >= 1) g.dead = true
                }
                FloatingGlyph.Phase.EATEN -> {
                    g.age += dt
                    val t = min(g.age / 0.13f, 1f)
                    g.alpha = 1 - t
                    g.scale = max(0.05f, g.scale * (1 - dt * 9))
                    if (t >= 1) g.dead = true
                }
            }
        }
        glyphs.removeAll { it.dead }
    }

    private fun impact(g: FloatingGlyph) {
        val s = g.fontSize
        onEvent?.invoke(PondEvent.GlyphImpact(normX(g.x), s))
        pendingSplashes.add(Splash(g.x, g.y, s * 0.13f, -6f))
        spawnFoamRing(g.x, g.y, s * 0.75f, 0.42f)
        spawnDroplets(g.x, g.y, rng.next(9f, 15f).toInt(), s * 0.22f, 35f, 125f, 120f, 260f, 1.1f, 3.0f)
        spawnBubbles(g.x, g.y, rng.next(3f, 7f).toInt(), s * 0.45f)
        for (o in glyphs) {
            if (o.phase != FloatingGlyph.Phase.SINKING || o.id == g.id || o.depth >= 0.4f) continue
            val dx = o.x - g.x; val dy = o.y - g.y
            val l = hypot(dx, dy)
            if (l < s * 2.2f && l > 0.1f) { val k = (1 - l / (s * 2.2f)) * 28 / l; o.vx += dx * k; o.vy += dy * k }
        }
        if (!g.edible) return
        for (f in school) {
            if (!f.species.eatsWords) continue
            val d = hypot(f.px - g.x, f.py - g.y) / max(area, 1f)
            val delay = 0.15f + d * 0.8f + rng.next(0f, 0.35f) + (1 - f.reactivity) * 0.4f
            f.hungerDelay = min(f.hungerDelay ?: Float.POSITIVE_INFINITY, delay)
        }
    }

    // ---------------------------------------------------------------- 鱼

    private fun keepOverlapOrder() {
        val n = school.size
        if (n < 2) return
        val gap = 0.06f
        repeat(2) {
            for (i in 0 until n) for (j in i + 1 until n) {
                val a = school[i]; val b = school[j]
                val r = (a.length(sizeX, sizeY) + b.length(sizeX, sizeY)) * 0.5f
                val dx = a.px - b.px; val dy = a.py - b.py
                if (dx * dx + dy * dy >= r * r) continue
                val aTop = if (a.drawDepth != b.drawDepth) a.drawDepth < b.drawDepth else a.depth < b.depth
                val top = if (aTop) a else b; val bot = if (aTop) b else a
                val d = bot.depth - top.depth
                if (d < gap) {
                    val push = (gap - d) * 0.5f
                    top.depth = max(0.02f, top.depth - push)
                    bot.depth = min(0.98f, bot.depth + push)
                }
            }
        }
        for (f in school) f.drawDepth = f.depth
    }

    private fun stepFish(dt: Float) {
        val t = time.toFloat()
        val a = area
        for ((i, f) in school.withIndex()) {
            val L = f.length(sizeX, sizeY)
            f.stateAge += dt
            f.fright = max(0f, f.fright - dt * 0.45f)
            f.gulp = max(0f, f.gulp - dt)
            f.pendingStartle?.let { ps ->
                ps[2] -= dt
                if (ps[2] <= 0) { f.beginFlee(ps[0], ps[1], ps[3], rng); f.pendingStartle = null }
            }
            f.hungerDelay = f.hungerDelay?.minus(dt)
            if (f.stateAge > f.stateDuration) f.nextNaturalState(rng)

            f.depthTimer -= dt
            if (f.depthTimer <= 0 && f.state != FishAgent.State.FEED && f.state != FishAgent.State.FLEE) {
                f.targetDepth = min(0.95f, max(0.05f, f.species.depth + rng.next(-0.3f, 0.25f)))
                f.depthTimer = rng.next(5f, 12f)
            }
            f.depth += (f.targetDepth - f.depth) * (1 - exp(-dt * (if (f.state == FishAgent.State.FLEE) 2.5f else 0.7f)))

            if (f.state != FishAgent.State.FLEE && f.fright < 0.25f && f.species.eatsWords && f.food == null &&
                ((f.hungerDelay ?: Float.POSITIVE_INFINITY) <= 0 || nearbyFood(f, L * 1.6f))) {
                val gi = pickFood(f)
                if (gi >= 0) {
                    glyphs[gi].claimedBy = i
                    f.food = glyphs[gi].id
                    f.enter(FishAgent.State.FEED, rng)
                    f.targetDepth = glyphs[gi].depth
                }
                f.hungerDelay = null
            }

            val fx = cos(f.heading); val fy = sin(f.heading)
            var stx = fx * 0.95f; var sty = fy * 0.95f
            var desired = f.cruise
            when (f.state) {
                FishAgent.State.PIVOT -> { stx = cos(f.pivotHeading) * 4.7f; sty = sin(f.pivotHeading) * 4.7f; desired = f.cruise * 0.16f }
                FishAgent.State.HOVER -> desired = 0f
                FishAgent.State.COAST -> desired = f.cruise * 0.3f
                FishAgent.State.BURST -> desired = f.maxSpeed * 1.08f
                FishAgent.State.FLEE -> {
                    val k = max(0f, 1 - f.stateAge / f.stateDuration)
                    stx = cos(f.pivotHeading) * 7; sty = sin(f.pivotHeading) * 7
                    desired = f.maxSpeed * (1.4f + 1.6f * k * f.fleeStrength)
                }
                else -> {}
            }
            if (f.state == FishAgent.State.GLIDE || f.state == FishAgent.State.COAST || f.state == FishAgent.State.BURST) {
                val w = sin(t * 0.29f + f.wanderSeed) * 0.7f + sin(t * 0.113f + f.wanderSeed * 1.73f) * 0.45f
                stx += cos(f.heading + w) * 0.62f; sty += sin(f.heading + w) * 0.62f
            }
            if (f.state == FishAgent.State.FEED) {
                var gi = glyphs.indexOfFirst { it.id == f.food }
                if (gi >= 0 && glyphs[gi].phase == FloatingGlyph.Phase.SINKING && glyphs[gi].depth < 0.85f) {
                    val ni = pickFood(f)
                    if (ni >= 0 && ni != gi &&
                        hypot(glyphs[ni].x - f.sx[0], glyphs[ni].y - f.sy[0]) < hypot(glyphs[gi].x - f.sx[0], glyphs[gi].y - f.sy[0]) * 0.6f) {
                        glyphs[gi].claimedBy = null
                        glyphs[ni].claimedBy = i
                        f.food = glyphs[ni].id
                        gi = ni
                    }
                    val g = glyphs[gi]
                    f.targetDepth = g.depth * 0.9f
                    val mx = f.sx[0] + fx * L * 0.02f; val my = f.sy[0] + fy * L * 0.02f
                    val tx = g.x - f.sx[0] + 1e-3f; val ty = g.y - f.sy[0]
                    val dist = hypot(tx, ty)
                    val nx = tx / max(dist, 1e-5f); val ny = ty / max(dist, 1e-5f)
                    stx = nx * 6 + fx * 0.3f; sty = ny * 6 + fy * 0.3f
                    val facing = nx * fx + ny * fy
                    desired = (if (dist > L * 0.6f) f.maxSpeed * 1.35f else f.cruise * (0.9f + dist / (L * 0.6f) * 1.2f)) *
                        (0.45f + 0.55f * max(0f, facing))
                    if (hypot(mx - g.x, my - g.y) < max(L * 0.21f, g.fontSize * 0.7f)) eat(gi, f, mx, my)
                } else {
                    f.food = null
                    f.enter(FishAgent.State.GLIDE, rng)
                    f.targetDepth = f.species.depth
                }
            }
            // 群体
            var sepx = 0f; var sepy = 0f; var cohx = 0f; var cohy = 0f; var alix = 0f; var aliy = 0f; var nb = 0f
            val mid = FishAgent.NODES / 3
            for ((j, o) in school.withIndex()) {
                if (j == i) continue
                val ox = f.sx[mid] - o.sx[mid]; val oy = f.sy[mid] - o.sy[mid]
                val d = hypot(ox, oy)
                if (d < L * 1.6f && d > 0.01f) {
                    nb += 1
                    cohx += o.px; cohy += o.py
                    alix += cos(o.heading); aliy += sin(o.heading)
                    if (d < L * 0.75f) { val k = (L * 0.75f - d) / (L * 0.75f) / d; sepx += ox * k; sepy += oy * k }
                }
            }
            if (nb > 0 && f.state != FishAgent.State.FLEE && f.state != FishAgent.State.FEED) {
                val cx = cohx / nb - f.px + 1e-3f; val cy = cohy / nb - f.py
                val cl = max(hypot(cx, cy), 1e-5f)
                stx += cx / cl * 0.22f; sty += cy / cl * 0.22f
                val al = max(hypot(alix + 1e-3f, aliy), 1e-5f)
                stx += (alix + 1e-3f) / al * 0.35f; sty += aliy / al * 0.35f
            }
            stx += sepx * 2.8f; sty += sepy * 2.8f
            val th = f.threat
            if (th != null && f.fright > 0.05f) {
                val ox = f.px - th[0]; val oy = f.py - th[1]
                val d = hypot(ox, oy)
                if (d < L * 2.5f && d > 0.01f) { val k = (1 - d / (L * 2.5f)) * 3 * f.fright / d; stx += ox * k; sty += oy * k }
            }
            val m = L * 0.85f
            var ex = 0f; var ey = 0f
            if (f.px < m) ex += (m - f.px) / m
            if (f.px > sizeX - m) ex -= (f.px - (sizeX - m)) / m
            if (f.py < m) ey += (m - f.py) / m
            if (f.py > sizeY - m) ey -= (f.py - (sizeY - m)) / m
            stx += ex * 4.8f; sty += ey * 4.8f

            // 积分
            val want = atan2(sty, stx)
            val err = remainder(want - f.heading)
            val pivoting = f.state == FishAgent.State.PIVOT || f.state == FishAgent.State.FLEE || f.state == FishAgent.State.FEED
            val turnMul = if (f.state == FishAgent.State.FLEE) 4.2f else if (pivoting) 2.65f else 1f
            val damp = if (pivoting) 2.15f else 3.8f
            f.angularVelocity += (err * f.turnStrength * turnMul - f.angularVelocity * damp) * dt
            val vPts = f.speed * a
            var maxTurn = min(2.4f, max(0.7f, vPts / (L * 0.55f)))
            if (f.state == FishAgent.State.PIVOT || f.state == FishAgent.State.FEED) maxTurn = max(maxTurn, 1.6f)
            if (f.state == FishAgent.State.FLEE) maxTurn = 5.2f
            f.angularVelocity = f.angularVelocity.coerceIn(-maxTurn, maxTurn)
            f.heading = remainder(f.heading + f.angularVelocity * dt)

            var response = 1.65f; var effort = 0.55f
            when (f.state) {
                FishAgent.State.COAST -> { response = 1.05f; effort = 0.14f }
                FishAgent.State.HOVER -> { response = 3.6f; effort = 0.05f }
                FishAgent.State.BURST -> { response = 6.4f; effort = 1.2f }
                FishAgent.State.PIVOT -> { response = 4.2f; effort = 1.0f }
                FishAgent.State.FLEE -> { response = 10f; effort = 1.9f }
                FishAgent.State.FEED -> { response = 3.2f; effort = 1.0f }
                else -> {}
            }
            desired *= 1 + energy * 0.25f
            f.speed += (desired - f.speed) * (1 - exp(-response * dt))
            f.tailEffort += (effort - f.tailEffort) * (1 - exp(-(if (f.state == FishAgent.State.FLEE) 14f else 4.5f) * dt))
            f.px += cos(f.heading) * f.speed * a * dt
            f.py += sin(f.heading) * f.speed * a * dt

            val hz = (0.35f + f.speed / max(f.maxSpeed, 1e-4f) * 1.9f + f.tailEffort * 0.9f) * f.species.tailFrequency / 1.4f
            f.swimPhase += 2 * PI.toFloat() * hz * dt
            f.followSpine(L, dt)

            if (f.depth < 0.18f && f.speed > f.cruise * 0.6f) {
                f.wakeClock += dt * (f.speed / max(f.cruise, 1e-4f)) * 6
                if (f.wakeClock > 1) {
                    f.wakeClock = 0f
                    pendingSplashes.add(Splash(f.sx[1], f.sy[1], 3.5f, -1.2f * (0.18f - f.depth) / 0.18f - 0.3f))
                }
            }
            if (f.depth < 0.35f) {
                for (g in glyphs) {
                    if (g.phase != FloatingGlyph.Phase.SINKING || g.depth >= 0.5f || g.id == f.food) continue
                    val dx = g.x - f.sx[2]; val dy = g.y - f.sy[2]
                    val l = hypot(dx, dy)
                    if (l < L * 0.3f && l > 0.1f) { val k = (1 - l / (L * 0.3f)) * 60 * dt / l; g.vx += dx * k; g.vy += dy * k }
                }
            }
        }
        keepOverlapOrder()
    }

    private fun edibleFree(g: FloatingGlyph) = g.edible && g.phase == FloatingGlyph.Phase.SINKING && g.depth < 0.8f && g.claimedBy == null

    private fun nearbyFood(f: FishAgent, r: Float) = glyphs.any { edibleFree(it) && hypot(it.x - f.px, it.y - f.py) < r }

    private fun pickFood(f: FishAgent): Int {
        var best = -1; var bd = Float.MAX_VALUE
        for ((i, g) in glyphs.withIndex()) {
            if (!edibleFree(g)) continue
            val d = hypot(g.x - f.sx[0], g.y - f.sy[0])
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    private fun eat(gi: Int, f: FishAgent, mx: Float, my: Float) {
        val g = glyphs[gi]
        g.phase = FloatingGlyph.Phase.EATEN
        g.age = 0f
        onEvent?.invoke(PondEvent.Eat(normX(mx)))
        if (g.depth < 0.25f) pendingSplashes.add(Splash(mx, my, 4f, -3f))
        spawnBubbles(mx, my, rng.next(1f, 4f).toInt(), 5f)
        f.gulp = 0.25f
        f.food = null
        if (rng.next(0f, 1f) < 0.5f) { f.hungerDelay = rng.next(0.2f, 0.8f); f.enter(FishAgent.State.COAST, rng) }
        else f.enter(FishAgent.State.GLIDE, rng)
        f.targetDepth = f.species.depth
    }

    // ---------------------------------------------------------------- 粒子

    private fun spawnDroplets(x: Float, y: Float, count: Int, spread: Float, sLo: Float, sHi: Float,
                              lLo: Float, lHi: Float, rLo: Float, rHi: Float) {
        repeat(count) {
            val ang = rng.next(0f, 2 * PI.toFloat())
            val dx = cos(ang); val dy = sin(ang)
            val r = rng.next(0f, spread)
            val q = Particle(Particle.DROPLET, x + dx * r, y + dy * r)
            val sp = rng.next(sLo, sHi)
            q.vx = dx * sp; q.vy = dy * sp
            q.vz = rng.next(lLo, lHi)
            q.z = 1f
            q.radius = rng.next(rLo, rHi)
            q.life = 3f
            q.seed = rng.next(0f, 1f)
            particles.add(q)
        }
    }

    private fun spawnBubbles(x: Float, y: Float, count: Int, spread: Float) {
        repeat(count) {
            val ang = rng.next(0f, 2 * PI.toFloat())
            val r = rng.next(0f, spread)
            val q = Particle(Particle.BUBBLE, x + cos(ang) * r, y + sin(ang) * r)
            val sp = rng.next(3f, 14f)
            q.vx = cos(ang) * sp; q.vy = sin(ang) * sp
            q.radius = rng.next(1.4f, 3.6f)
            q.life = rng.next(0.8f, 2.6f)
            q.seed = rng.next(0f, 1f)
            particles.add(q)
        }
    }

    private fun spawnFoamRing(x: Float, y: Float, radius: Float, life: Float) {
        val q = Particle(Particle.FOAM, x, y)
        q.radius = radius; q.life = life; q.seed = rng.next(0f, 1f)
        particles.add(q)
    }

    private fun stepParticles(dt: Float) {
        val landed = ArrayList<FloatArray>()
        for (q in particles) {
            q.age += dt
            when (q.kind) {
                Particle.DROPLET -> {
                    q.x += q.vx * dt; q.y += q.vy * dt
                    q.vz -= 900 * dt
                    q.z += q.vz * dt
                    if (q.z <= 0 && q.vz < 0) { q.dead = true; landed.add(floatArrayOf(q.x, q.y)) }
                }
                Particle.BUBBLE -> {
                    q.x += q.vx * dt; q.y += q.vy * dt
                    val k = exp(-2 * dt); q.vx *= k; q.vy *= k
                    if (q.age > q.life) { q.dead = true; if (q.radius > 2.4f) landed.add(floatArrayOf(q.x, q.y)) }
                }
                else -> if (q.age > q.life) q.dead = true
            }
            if (q.age > q.life + 3) q.dead = true
        }
        particles.removeAll { it.dead }
        for (p in landed) {
            pendingSplashes.add(Splash(p[0], p[1], 2.4f, -1.6f))
            if (rng.next(0f, 1f) < 0.25f) spawnBubbles(p[0], p[1], 1, 1f)
        }
        if (particles.size > 600) particles.subList(0, particles.size - 600).clear()
    }
}

sealed class PondEvent {
    data class GlyphImpact(val x: Float, val size: Float) : PondEvent()
    data class Touch(val x: Float, val strength: Float) : PondEvent()
    data class Drag(val x: Float, val speed: Float) : PondEvent()
    data class Eat(val x: Float) : PondEvent()
}

class FishAgent(var species: FishSpecies, var px: Float, var py: Float) {
    enum class State { GLIDE, COAST, HOVER, BURST, PIVOT, FLEE, FEED }

    companion object {
        const val NODES = 14
        /** 每个关节最大弯角：前 1/3 几乎是硬的，弯曲集中在后半身和尾柄 */
        val jointLimit = FloatArray(NODES) { n ->
            val t = n.toFloat() / (NODES - 1)
            val deg = if (t < 0.34f) 2.5f else if (t < 0.62f) 5.5f else 9.5f
            deg * PI.toFloat() / 180
        }
    }

    var heading = 0f
    var angularVelocity = 0f
    var speed = 0f
    var cruise = 0.06f
    var maxSpeed = 0.1f
    var turnStrength = 5f
    var swimPhase = 0f
    var tailEffort = 0.55f
    var depth = 0.5f
    var drawDepth = 0.5f
    var targetDepth = 0.5f
    var lengthScale = 1f
    var gulp = 0f
    var state = State.GLIDE; private set
    val sx = FloatArray(NODES)
    val sy = FloatArray(NODES)

    var stateAge = 0f
    var stateDuration = 2f
    var pivotHeading = 0f
    var wanderSeed = 0f
    var reactivity = 0.7f
    var depthTimer = 5f
    var fright = 0f
    var fleeStrength = 1f
    var threat: FloatArray? = null
    /** fromX, fromY, delay, strength */
    var pendingStartle: FloatArray? = null
    var hungerDelay: Float? = null
    var food: Int? = null
    var wakeClock = 0f

    fun length(w: Float, h: Float) = species.length * sqrt(w * h) * lengthScale

    fun distanceTo(x: Float, y: Float): Float {
        val m = NODES / 2; val t = NODES - 2
        return min(hypot(sx[0] - x, sy[0] - y), min(hypot(sx[m] - x, sy[m] - y), hypot(sx[t] - x, sy[t] - y)))
    }

    fun enter(s: State, rng: SplitMix64) {
        state = s
        stateAge = 0f
        stateDuration = when (s) {
            State.GLIDE -> rng.next(1.7f, 5.2f)
            State.COAST -> rng.next(0.7f, 2.1f)
            State.HOVER -> rng.next(0.65f, 3.1f)
            State.BURST -> rng.next(0.32f, 0.92f)
            State.PIVOT -> {
                pivotHeading = remainder(heading + (if (rng.next(0f, 1f) < 0.5f) -1 else 1) * rng.next(0.85f, 2.35f))
                rng.next(0.3f, 0.78f)
            }
            State.FLEE -> rng.next(0.75f, 1.3f)
            State.FEED -> 12f
        }
    }

    fun nextNaturalState(rng: SplitMix64) {
        val r = rng.next(0f, 1f)
        when (state) {
            State.GLIDE -> enter(when { r < 0.25f -> State.COAST; r < 0.43f -> State.HOVER; r < 0.61f -> State.PIVOT; r < 0.72f -> State.BURST; else -> State.GLIDE }, rng)
            State.COAST -> enter(when { r < 0.38f -> State.HOVER; r < 0.72f -> State.GLIDE; r < 0.9f -> State.PIVOT; else -> State.BURST }, rng)
            State.HOVER -> enter(when { r < 0.34f -> State.PIVOT; r < 0.55f -> State.BURST; else -> State.GLIDE }, rng)
            State.BURST -> enter(State.COAST, rng)
            State.PIVOT -> enter(if (r < 0.38f) State.BURST else State.GLIDE, rng)
            State.FLEE -> { enter(State.BURST, rng); stateDuration = rng.next(0.4f, 0.8f); targetDepth = species.depth }
            State.FEED -> enter(State.GLIDE, rng)
        }
    }

    fun startle(qx: Float, qy: Float, delay: Float, strength: Float, rng: SplitMix64) {
        if (state == State.FLEE && stateAge < 0.3f) return
        if (delay <= 0.01f) beginFlee(qx, qy, strength, rng) else pendingStartle = floatArrayOf(qx, qy, delay, strength)
    }

    fun nudge(k: Float) {
        if (state == State.FLEE || state == State.FEED) return
        val a = k.coerceIn(0f, 1f)
        if (a <= 0.02f) return
        tailEffort = max(tailEffort, 0.55f + 0.75f * a)
        speed = min(maxSpeed, speed + cruise * 0.3f * a)
    }

    fun beginFlee(qx: Float, qy: Float, strength: Float, rng: SplitMix64) {
        var dir = atan2(py - qy, px - qx)
        dir += rng.next(-0.5f, 0.5f)
        enter(State.FLEE, rng)
        pivotHeading = dir
        fleeStrength = strength
        val err = remainder(dir - heading)
        angularVelocity = (if (err >= 0) 1 else -1) * 5.2f * min(strength, 1f)
        tailEffort = 2.2f
        fright = 1f
        threat = floatArrayOf(qx, qy)
        targetDepth = min(0.95f, species.depth + 0.35f)
        food = null
        hungerDelay = null
    }

    /** 链式跟随（保长 + 逐关节弯角上限） */
    fun followSpine(L: Float, dt: Float) {
        sx[0] = px; sy[0] = py
        val spacing = L / (NODES - 1)
        val flex = if (state == State.FLEE) 1.45f else 1f
        var pdx = cos(heading); var pdy = sin(heading)
        for (n in 1 until NODES) {
            var dx = sx[n - 1] - sx[n]; var dy = sy[n - 1] - sy[n]
            val l = hypot(dx, dy)
            if (l > 1e-4f) { dx /= l; dy /= l } else { dx = pdx; dy = pdy }
            val lim = jointLimit[n] * flex
            val c = (dx * pdx + dy * pdy).coerceIn(-1f, 1f)
            val ang = acos(c)
            if (ang > lim) {
                val sgn = if (pdx * dy - pdy * dx >= 0) 1f else -1f
                val r = lim * sgn
                dx = pdx * cos(r) - pdy * sin(r); dy = pdx * sin(r) + pdy * cos(r)
            }
            val t = n.toFloat() / (NODES - 1)
            val st = min((1 - t) * 6 * dt, 0.6f)
            dx += (pdx - dx) * st; dy += (pdy - dy) * st
            val nl = max(hypot(dx, dy), 1e-6f); dx /= nl; dy /= nl
            sx[n] = sx[n - 1] - dx * spacing; sy[n] = sy[n - 1] - dy * spacing
            pdx = dx; pdy = dy
        }
    }

    /** 渲染用的脊柱：摆动几乎全在后 1/3，振幅沿体长二次增大，尾尖 ≈ 0.08L。out 长度 NODES*2 */
    fun renderSpine(w: Float, h: Float, out: FloatArray) {
        val L = length(w, h)
        val amp = L * 0.08f * (species.tailAmplitude / 0.09f)
        val effort = 0.35f + min(tailEffort, 1.8f) * 0.65f
        for (n in 0 until NODES) {
            val t = n.toFloat() / (NODES - 1)
            val p = max(0, n - 1); val q = min(NODES - 1, n + 1)
            var tx = sx[p] - sx[q]; var ty = sy[p] - sy[q]
            val l = hypot(tx, ty)
            if (l > 1e-4f) { tx /= l; ty /= l } else { tx = cos(heading); ty = sin(heading) }
            val env = max(0f, 0.04f - 0.16f * t + 1.12f * t * t)
            val wave = sin(swimPhase - t * 2 * PI.toFloat() * 0.95f) * amp * env * effort
            out[n * 2] = sx[n] + (-ty) * wave
            out[n * 2 + 1] = sy[n] + tx * wave
        }
    }
}

class FloatingGlyph(val text: String, val fontSize: Float, val color: Int) {
    enum class Phase { PENDING, SINKING, EATEN }
    var id = 0
    var phase = Phase.PENDING
    var x = 0f; var y = 0f
    var rotation = 0f
    var spin = 0f
    var seed = 0f
    var scale = 1f
    var alpha = 0f
    var depth = 0f
    var delay = 0f
    var age = 0f
    var sinkTime = 6f
    var vx = 0f; var vy = 0f
    var edible = false
    var claimedBy: Int? = null
    var dead = false
}

class Particle(val kind: Int, var x: Float, var y: Float) {
    companion object { const val DROPLET = 0; const val BUBBLE = 1; const val FOAM = 2 }
    var vx = 0f; var vy = 0f
    var z = 0f; var vz = 0f
    var radius = 2f
    var age = 0f
    var life = 1f
    var seed = 0f
    var dead = false
}

class SplitMix64(seed: Long) {
    private var state = seed
    fun nextLong(): Long {
        state += -0x61c8864680b583ebL
        var z = state
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }
    fun next(lo: Float, hi: Float): Float = lo + (hi - lo) * (nextLong() ushr 40).toFloat() / (1 shl 24).toFloat()
}

internal fun smooth01(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3 - 2 * t) }

/** IEEE remainder(x, 2π)：结果在 [-π, π] */
internal fun remainder(x: Float): Float {
    val tp = (2 * PI).toFloat()
    return (x - tp * Math.rint((x / tp).toDouble()).toFloat())
}

@Suppress("unused") private fun unusedAbs(x: Float) = abs(x)
