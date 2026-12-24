package me.rrmm.yinduo.pond

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.opengl.GLES30.*
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 鱼池 GL 渲染器 —— 对应 iOS PondKit/Rendering/PondRenderer.swift，pass 顺序一致：
 * 波动模拟 → 水面场 → 焦散(半分辨率) → 水下层(池底+焦散+封面 / 字影 / 深字 / 鱼影 / 鱼 / 浅字 / 气泡) → 水面合成(+泡沫/水珠)。
 * 必须在 GL 线程调用。
 */
class PondGL(private val ctx: Context, private val glyphFont: Typeface?) {
    private val TAG = "PondGL"

    var cellSize = 4f
    var underScale = 0.75f
    var causticScale = 0.5f
    var surfaceGlare = 0.45f      // iOS CoverSink.defaultGlare
    var coverRipple = 0.3f        // iOS CoverSink.defaultRipple
    var fishSheen = true
    var coverAnimator: PondCoverAnimator? = null
    /** 玻璃块（dp），每块 8 个 float：x,y,w,h, 圆角, 种类, 不透明度, 0（见 SURFACE_FS） */
    @Volatile var glass: FloatArray = FloatArray(0)

    // programs
    private var pWave = 0; private var pField = 0; private var pCaustic = 0; private var pBed = 0
    private var pFish = 0; private var pFishShadow = 0; private var pGlyph = 0; private var pPart = 0; private var pSurface = 0
    private val locCache = HashMap<Int, HashMap<String, Int>>()
    private var vao = 0
    private var partVbo = 0

    // textures / fbos
    private val simTex = IntArray(2); private val simFbo = IntArray(2)
    private var simW = 0; private var simH = 0; private var simIndex = 0; private var simAccumulator = 0.0
    private var simInternal = GL_RG32F; private var simType = GL_FLOAT
    private var fieldTex = 0; private var fieldFbo = 0
    private var causTex = 0; private var causFbo = 0; private var causW = 0; private var causH = 0
    private var underTex = 0; private var underFbo = 0; private var underW = 0; private var underH = 0
    private var bedTex = 0; private var bedAspect = 1.5f; private var bedKey = ""
    private var skyTex = 0; private var skyKey = ""
    private var placeholder = 0; private var flatMaterial = 0
    private val fishTex = HashMap<String, Pair<Int, Float>>()
    private val fishMat = HashMap<String, Int>()
    private val fishMatPending = HashSet<String>()
    private val fishMatReady = HashMap<String, FishMaterial.Result>()
    private val bg = Executors.newSingleThreadExecutor()
    private val glyphTex = LinkedHashMap<String, IntArray>()   // key -> [tex, w, h]
    private var coverTex = 0; private var coverKey = ""
    private var capTex = 0; private var capKey = ""

    private var causticClock = 0f
    private var beatGlow = 0f
    private var ready = false

    private val u = HashMap<String, FloatArray>()

    fun init() {
        val ext = glGetString(GL_EXTENSIONS) ?: ""
        val floatLinear = ext.contains("GL_OES_texture_float_linear")
        val cbFloat = ext.contains("GL_EXT_color_buffer_float")
        if (!(floatLinear && cbFloat)) { simInternal = GL_RG16F; simType = GL_HALF_FLOAT }
        Log.i(TAG, "sim format=${if (simInternal == GL_RG32F) "RG32F" else "RG16F"}")
        pWave = program(PondShaders.FULLSCREEN_VS, PondShaders.WAVE_FS, "wave")
        pField = program(PondShaders.FULLSCREEN_VS, PondShaders.FIELD_FS, "field")
        pCaustic = program(PondShaders.FULLSCREEN_VS, PondShaders.CAUSTIC_FS, "caustic")
        pBed = program(PondShaders.FULLSCREEN_VS, PondShaders.BED_FS, "bed")
        pSurface = program(PondShaders.FULLSCREEN_VS, PondShaders.SURFACE_FS, "surface")
        pFish = program(PondShaders.FISH_VS, PondShaders.FISH_FS, "fish")
        pFishShadow = program(PondShaders.FISH_VS, PondShaders.FISH_SHADOW_FS, "fishShadow")
        pGlyph = program(PondShaders.GLYPH_VS, PondShaders.GLYPH_FS, "glyph")
        pPart = program(PondShaders.PARTICLE_VS, PondShaders.PARTICLE_FS, "particle")
        val a = IntArray(1)
        glGenVertexArrays(1, a, 0); vao = a[0]
        glGenBuffers(1, a, 0); partVbo = a[0]
        placeholder = texFromBytes(1, 1, byteArrayOf(0, 0, 0, 0), false)
        flatMaterial = texFromBytes(1, 1, byteArrayOf(128.toByte(), 128.toByte(), 0, 0), false)
        ready = pWave != 0 && pBed != 0 && pSurface != 0 && pFish != 0
    }

    // ------------------------------------------------------------------ GL 工具

    private fun shader(type: Int, src: String, name: String): Int {
        val s = glCreateShader(type)
        glShaderSource(s, src)
        glCompileShader(s)
        val ok = IntArray(1)
        glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) { Log.e(TAG, "shader $name 编译失败: ${glGetShaderInfoLog(s)}"); glDeleteShader(s); return 0 }
        return s
    }

    private fun program(vs: String, fs: String, name: String): Int {
        val v = shader(GL_VERTEX_SHADER, vs, "$name.vs"); val f = shader(GL_FRAGMENT_SHADER, fs, "$name.fs")
        if (v == 0 || f == 0) return 0
        val p = glCreateProgram()
        glAttachShader(p, v); glAttachShader(p, f)
        glBindAttribLocation(p, 1, "aA"); glBindAttribLocation(p, 2, "aB")
        glLinkProgram(p)
        val ok = IntArray(1)
        glGetProgramiv(p, GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) { Log.e(TAG, "program $name 链接失败: ${glGetProgramInfoLog(p)}"); return 0 }
        Log.i(TAG, "program $name ok")
        return p
    }

    private fun loc(p: Int, n: String): Int = locCache.getOrPut(p) { HashMap() }.getOrPut(n) { glGetUniformLocation(p, n) }

    private fun texUnit(p: Int, name: String, unit: Int, tex: Int) {
        glActiveTexture(GL_TEXTURE0 + unit)
        glBindTexture(GL_TEXTURE_2D, if (tex == 0) placeholder else tex)
        glUniform1i(loc(p, name), unit)
    }

    private fun newTex(w: Int, h: Int, internal: Int, format: Int, type: Int, filter: Int, wrap: Int = GL_CLAMP_TO_EDGE): Int {
        val a = IntArray(1)
        glGenTextures(1, a, 0)
        glBindTexture(GL_TEXTURE_2D, a[0])
        glTexImage2D(GL_TEXTURE_2D, 0, internal, w, h, 0, format, type, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrap)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, wrap)
        return a[0]
    }

    private fun fboFor(tex: Int): Int {
        val a = IntArray(1)
        glGenFramebuffers(1, a, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, a[0])
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
        val st = glCheckFramebufferStatus(GL_FRAMEBUFFER)
        if (st != GL_FRAMEBUFFER_COMPLETE) Log.e(TAG, "FBO 不完整 0x${Integer.toHexString(st)}")
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        return a[0]
    }

    private fun del(tex: Int, fbo: Int) {
        if (tex != 0) glDeleteTextures(1, intArrayOf(tex), 0)
        if (fbo != 0) glDeleteFramebuffers(1, intArrayOf(fbo), 0)
    }

    /** RGBA8 字节（首行 = 图像顶行）→ 纹理 */
    private fun texFromBytes(w: Int, h: Int, px: ByteArray, mip: Boolean, wrap: Int = GL_CLAMP_TO_EDGE): Int {
        val buf = ByteBuffer.allocateDirect(px.size).order(ByteOrder.nativeOrder()).put(px)
        buf.position(0)
        val a = IntArray(1)
        glGenTextures(1, a, 0)
        glBindTexture(GL_TEXTURE_2D, a[0])
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1)
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, buf)
        if (mip) glGenerateMipmap(GL_TEXTURE_2D)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, if (mip) GL_LINEAR_MIPMAP_LINEAR else GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrap)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, wrap)
        return a[0]
    }

    /** 直通 alpha 上传（不预乘），和 MTKTextureLoader 行为一致 */
    private fun texFromBitmap(b: Bitmap, mip: Boolean, wrap: Int = GL_CLAMP_TO_EDGE): Int {
        val bm = if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false)
        val px = ByteArray(bm.width * bm.height * 4)
        val ints = IntArray(bm.width * bm.height)
        bm.getPixels(ints, 0, bm.width, 0, 0, bm.width, bm.height)   // getPixels 返回非预乘 ARGB
        for (i in ints.indices) {
            val c = ints[i]
            px[i * 4] = (c ushr 16).toByte(); px[i * 4 + 1] = (c ushr 8).toByte()
            px[i * 4 + 2] = c.toByte(); px[i * 4 + 3] = (c ushr 24).toByte()
        }
        return texFromBytes(bm.width, bm.height, px, mip, wrap)
    }

    private fun asset(path: String): Bitmap? = runCatching {
        (if (path.startsWith("/")) java.io.File(path).inputStream() else ctx.assets.open(path)).use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPremultiplied = false }) }
    }.getOrNull()

    // ------------------------------------------------------------------ 资源

    private fun prepareTheme(t: PondTheme) {
        if (bedKey != t.bedPath) {
            bedKey = t.bedPath
            if (bedTex != 0) glDeleteTextures(1, intArrayOf(bedTex), 0)
            val b = asset(t.bedPath)
            bedTex = if (b != null) texFromBitmap(b, true, GL_MIRRORED_REPEAT) else 0
            if (b != null) bedAspect = b.width.toFloat() / max(b.height, 1)
        }
        if (skyKey != t.skyPath) {
            skyKey = t.skyPath
            if (skyTex != 0) glDeleteTextures(1, intArrayOf(skyTex), 0)
            skyTex = asset(t.skyPath)?.let { texFromBitmap(it, true) } ?: 0
        }
    }

    private fun fishTexture(sp: FishSpecies): Pair<Int, Float>? {
        val key = sp.id + "|" + sp.sprite
        fishTex[key]?.let { return it }
        val b = asset(sp.spritePath) ?: return null
        val e = texFromBitmap(b, true) to (b.height.toFloat() / max(b.width, 1))
        fishTex[key] = e
        return e
    }

    private fun fishMaterial(sp: FishSpecies): Int {
        val key = sp.id + "|" + sp.sprite
        fishMat[key]?.let { return it }
        val r = synchronized(fishMatReady) { fishMatReady.remove(key) }
        if (r != null) {
            val t = texFromBytes(r.width, r.height, r.pixels, true)
            fishMat[key] = t
            return t
        }
        if (fishMatPending.add(key)) {
            bg.execute {
                val b = asset(sp.spritePath) ?: return@execute
                val m = FishMaterial.build(b, sp.headRight) ?: return@execute
                synchronized(fishMatReady) { fishMatReady[key] = m }
            }
        }
        return flatMaterial
    }

    private fun glyphTexture(text: String, fontSize: Float): IntArray? {
        val bucket = max(8, (fontSize.toInt() + 3) / 4 * 4)
        val key = "$text#$bucket"
        glyphTex[key]?.let { return it }
        val px = bucket * GLYPH_SCALE
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = px; color = 0xFFFFFFFF.toInt(); typeface = glyphFont ?: Typeface.DEFAULT_BOLD
        }
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        val pad = px * 0.35f
        val w = ceil(max(bounds.width().toFloat(), px * 0.5f) + pad * 2).toInt()
        val h = ceil(px + pad * 2).toInt()
        val pw = 1 shl ceil(ln(max(w, h).toDouble()) / ln(2.0)).toInt()
        val bmp = Bitmap.createBitmap(pw, pw, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawText(text, (pw - bounds.width()) / 2f - bounds.left, (pw - bounds.height()) / 2f - bounds.top, paint)
        val t = texFromBitmap(bmp, true)
        bmp.recycle()
        if (glyphTex.size > 400) {
            for (v in glyphTex.values) glDeleteTextures(1, intArrayOf(v[0]), 0)
            glyphTex.clear()
        }
        val e = intArrayOf(t, pw, pw)
        glyphTex[key] = e
        return e
    }

    private fun coverTexture(b: Bitmap, key: String): Int {
        if (key == coverKey && coverTex != 0) return coverTex
        if (coverTex != 0) glDeleteTextures(1, intArrayOf(coverTex), 0)
        coverTex = texFromBitmap(b, true); coverKey = key
        return coverTex
    }

    private fun captionTexture(b: Bitmap, key: String): Int {
        if (key == capKey && capTex != 0) return capTex
        if (capTex != 0) glDeleteTextures(1, intArrayOf(capTex), 0)
        capTex = texFromBitmap(b, true); capKey = key
        return capTex
    }

    private fun ensureSim(sx: Float, sy: Float) {
        val w = max(16, (sx / cellSize).toInt()); val h = max(16, (sy / cellSize).toInt())
        if (w == simW && h == simH) return
        for (i in 0..1) { del(simTex[i], simFbo[i]) }
        del(fieldTex, fieldFbo)
        simW = w; simH = h
        for (i in 0..1) {
            simTex[i] = newTex(w, h, simInternal, GL_RG, simType, GL_LINEAR)
            simFbo[i] = fboFor(simTex[i])
            glBindFramebuffer(GL_FRAMEBUFFER, simFbo[i])
            glViewport(0, 0, w, h)
            glClearColor(0f, 0f, 0f, 0f); glClear(GL_COLOR_BUFFER_BIT)
        }
        fieldTex = newTex(w, h, GL_RGBA16F, GL_RGBA, GL_HALF_FLOAT, GL_LINEAR)
        fieldFbo = fboFor(fieldTex)
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
    }

    private fun ensureUnder(w: Int, h: Int) {
        if (w == underW && h == underH) return
        del(underTex, underFbo); del(causTex, causFbo)
        underW = w; underH = h
        underTex = newTex(w, h, GL_RGBA8, GL_RGBA, GL_UNSIGNED_BYTE, GL_LINEAR)
        underFbo = fboFor(underTex)
        causW = max(1, (w * causticScale).toInt()); causH = max(1, (h * causticScale).toInt())
        causTex = newTex(causW, causH, GL_RG16F, GL_RG, GL_HALF_FLOAT, GL_LINEAR)
        causFbo = fboFor(causTex)
    }

    // ------------------------------------------------------------------ 每帧

    /** sx, sy = 池子 dp 尺寸；pw, ph = 屏幕像素 */
    fun render(scene: PondScene, sx: Float, sy: Float, pw: Int, ph: Int, dt: Double) {
        if (!ready) { glClearColor(0f, 0f, 0f, 1f); glClear(GL_COLOR_BUFFER_BIT); return }
        val theme = scene.theme
        prepareTheme(theme)
        ensureSim(sx, sy)
        ensureUnder(max(1, (pw * underScale).toInt()), max(1, (ph * underScale).toInt()))
        glBindVertexArray(vao)
        glDisable(GL_DEPTH_TEST); glDisable(GL_CULL_FACE)

        // 0. 水底封面
        var coverFrame: PondCoverFrame? = null
        coverAnimator?.let { a ->
            if (a.step(dt.toFloat())) {
                val r = a.rect
                val cx = r.centerX(); val cy = r.centerY(); val hx = r.width() * 0.5f; val hy = r.height() * 0.5f
                scene.pendingSplashes.add(PondScene.Splash(cx, cy, min(r.width(), r.height()) * 0.32f, -9f))
                for (e in arrayOf(floatArrayOf(-hx, 0f), floatArrayOf(hx, 0f), floatArrayOf(0f, -hy), floatArrayOf(0f, hy)))
                    scene.pendingSplashes.add(PondScene.Splash(cx + e[0], cy + e[1], 10f, -5f))
            }
            coverFrame = a.frame(theme.lightDirection)
        }

        // 0.5 音乐
        beatGlow = scene.beatGlow.coerceIn(0f, 1f)
        causticClock += dt.toFloat() * 0.7f * (1 + beatGlow * 0.8f)
        if (causticClock > 10_000) causticClock -= 10_000

        // 1. 波动模拟
        simAccumulator += dt * theme.waveSpeed
        var steps = simAccumulator.toInt()
        simAccumulator -= steps
        steps = min(steps, 3)
        val splashes = ArrayList(scene.pendingSplashes)
        scene.pendingSplashes.clear()
        if (steps == 0 && splashes.isNotEmpty()) steps = 1
        glDisable(GL_BLEND)
        glUseProgram(pWave)
        glViewport(0, 0, simW, simH)
        val damping = theme.damping - (theme.damping - 0.95f) * scene.waveCalm
        glUniform1f(loc(pWave, "damping"), damping)
        glUniform1f(loc(pWave, "uFlip"), 0f)
        for (i in 0 until steps) {
            val src = simIndex; val dst = 1 - simIndex
            glBindFramebuffer(GL_FRAMEBUFFER, simFbo[dst])
            texUnit(pWave, "src", 0, simTex[src])
            val batch = if (i == 0) splashes.take(32) else emptyList()
            glUniform1i(loc(pWave, "dropCount"), batch.size)
            if (batch.isNotEmpty()) {
                val arr = FloatArray(batch.size * 4)
                batch.forEachIndexed { k, s ->
                    arr[k * 4] = s.x / cellSize; arr[k * 4 + 1] = s.y / cellSize
                    arr[k * 4 + 2] = max(s.radius / cellSize, 1.5f); arr[k * 4 + 3] = s.strength
                }
                glUniform4fv(loc(pWave, "drops"), batch.size, arr, 0)
            }
            glDrawArrays(GL_TRIANGLES, 0, 3)
            simIndex = dst
        }
        val height = simTex[simIndex]

        fillUniforms(theme, sx, sy, scene.time.toFloat(), scene.energy)
        val cf = coverFrame
        var cTex = 0
        if (cf != null) {
            cTex = coverTexture(cf.image, cf.key)
            u["coverRect"] = cf.rect
            u["coverA"] = floatArrayOf(cf.alpha, cf.radius, cf.blur, cf.lift)
            u["coverB"] = floatArrayOf(cf.shadowX, cf.shadowY, cf.bright, coverRipple.coerceIn(0f, 1f))
            if (cf.caption != null && cf.captionAlpha > 0.001f) {
                capTexCur = captionTexture(cf.caption, cf.captionKey)
                u["capRect"] = cf.captionRect
                u["capA"] = floatArrayOf(cf.captionAlpha, 0.5f * (1 + cf.lift * 1.5f), 0.45f, 0f)
            } else capTexCur = 0
        } else capTexCur = 0

        // 1.5 水面场
        glBindFramebuffer(GL_FRAMEBUFFER, fieldFbo)
        glViewport(0, 0, simW, simH)
        use(pField, false)
        texUnit(pField, "hm", 0, height)
        glDrawArrays(GL_TRIANGLES, 0, 3)

        // 1.6 焦散
        glBindFramebuffer(GL_FRAMEBUFFER, causFbo)
        glViewport(0, 0, causW, causH)
        use(pCaustic, false)
        texUnit(pCaustic, "field", 0, fieldTex)
        glDrawArrays(GL_TRIANGLES, 0, 3)

        // 2. 水下
        glBindFramebuffer(GL_FRAMEBUFFER, underFbo)
        glViewport(0, 0, underW, underH)
        use(pBed, false)
        texUnit(pBed, "bed", 0, bedTex)
        texUnit(pBed, "caus", 1, causTex)
        texUnit(pBed, "field", 2, fieldTex)
        texUnit(pBed, "cover", 3, cTex)
        texUnit(pBed, "caption", 4, capTexCur)
        glDrawArrays(GL_TRIANGLES, 0, 3)

        glEnable(GL_BLEND)
        blendPremul()
        drawGlyphs(scene.glyphs.filter { it.phase == FloatingGlyph.Phase.SINKING && it.depth < 0.35f }, true, theme, 0f)
        drawGlyphs(scene.glyphs.filter { it.phase == FloatingGlyph.Phase.SINKING && it.depth > 0.5f }, false, theme, 0f)

        val fish = scene.school.mapNotNull { a ->
            val (tex, aspect) = fishTexture(a.species) ?: return@mapNotNull null
            Triple(a, tex, aspect)
        }
        val verts = (FISH_SEG + 1) * 2
        val spine = FloatArray(FishAgent.NODES * 2)
        // 鱼影：只混颜色不动 alpha
        glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ZERO, GL_ONE)
        use(pFishShadow, false)
        glUniform1f(loc(pFishShadow, "uShadow"), 1f)
        for ((a, tex, aspect) in fish) {
            fishUniforms(pFishShadow, a, aspect, sx, sy, theme, spine)
            texUnit(pFishShadow, "tex", 0, tex)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, verts)
        }
        blendPremul()
        use(pFish, false)
        glUniform1f(loc(pFish, "uShadow"), 0f)
        texUnit(pFish, "caus", 1, causTex)
        for ((a, tex, aspect) in fish.sortedByDescending { it.first.depth }) {
            fishUniforms(pFish, a, aspect, sx, sy, theme, spine)
            texUnit(pFish, "tex", 0, tex)
            texUnit(pFish, "mat", 2, if (fishSheen) fishMaterial(a.species) else flatMaterial)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, verts)
        }
        drawGlyphs(scene.glyphs.filter { (it.phase == FloatingGlyph.Phase.SINKING && it.depth <= 0.5f) || it.phase == FloatingGlyph.Phase.EATEN }, false, theme, 0f)
        drawParticles(scene.particles.filter { it.kind == Particle.BUBBLE }, 0f)

        // 3. 水面
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, pw, ph)
        glDisable(GL_BLEND)
        use(pSurface, true)
        // 玻璃要读 under 的模糊版：每帧补一套 mipmap（iOS 液态玻璃是系统在合成层做的高斯模糊）
        glBindTexture(GL_TEXTURE_2D, underTex)
        if ((glass.size) >= 8) {
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
            glGenerateMipmap(GL_TEXTURE_2D)
        } else glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        texUnit(pSurface, "under", 0, underTex)
        texUnit(pSurface, "sky", 1, skyTex)
        texUnit(pSurface, "field", 2, fieldTex)
        val gs = glass
        val gn = min(8, gs.size / 8)
        glUniform1i(loc(pSurface, "glassN"), gn)
        if (gn > 0) {
            val rects = FloatArray(gn * 4); val ps = FloatArray(gn * 4)
            for (i in 0 until gn) { for (k in 0 until 4) { rects[i * 4 + k] = gs[i * 8 + k]; ps[i * 4 + k] = gs[i * 8 + 4 + k] } }
            glUniform4fv(loc(pSurface, "glassRect"), gn, rects, 0)
            glUniform4fv(loc(pSurface, "glassP"), gn, ps, 0)
        }
        glDrawArrays(GL_TRIANGLES, 0, 3)
        glEnable(GL_BLEND)
        blendPremul()
        drawParticles(scene.particles.filter { it.kind == Particle.FOAM }, 1f)
        drawParticles(scene.particles.filter { it.kind == Particle.DROPLET }, 1f)
        glDisable(GL_BLEND)
    }

    private var capTexCur = 0

    private fun blendPremul() = glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA)

    private val uniformNames = arrayOf("u0", "tint", "deep", "skyTop", "skyBottom", "light", "lightDir", "bedXform",
        "misc", "extra", "coverRect", "coverA", "coverB", "beat", "capRect", "capA", "look")

    private fun use(p: Int, flip: Boolean) {
        glUseProgram(p)
        for (n in uniformNames) {
            val l = loc(p, n)
            if (l >= 0) glUniform4fv(l, 1, u[n] ?: ZERO4, 0)
        }
        val f = loc(p, "uFlip")
        if (f >= 0) glUniform1f(f, if (flip) 1f else 0f)
    }

    private fun fillUniforms(t: PondTheme, sx: Float, sy: Float, time: Float, energy: Float) {
        val va = sx / sy
        var scx: Float; var scy: Float
        if (va > bedAspect) { scx = 1f; scy = bedAspect / va } else { scx = va / bedAspect; scy = 1f }
        val bs = max(t.bedScale, 0.1f); scx /= bs; scy /= bs
        val ox = (1 - scx) * 0.5f
        val oy = if (t.bedAlign == "top") 0f else (1 - scy) * 0.5f
        fun v(a: FloatArray, w: Float) = floatArrayOf(a[0], a[1], a[2], w)
        u["u0"] = floatArrayOf(sx, sy, time, t.refraction)
        u["tint"] = v(t.waterTint, t.caustics)
        u["deep"] = v(t.deepColor, t.causticScale)
        u["skyTop"] = v(t.skyTop, t.specular)
        u["skyBottom"] = v(t.skyBottom, t.edgeShadow)
        u["light"] = v(t.lightColor, t.brightness)
        u["lightDir"] = v(t.lightDirection, t.breeze)
        u["bedXform"] = floatArrayOf(scx, scy, ox, oy)
        u["misc"] = floatArrayOf(1f / simW, 1f / simH, energy, cellSize)
        u["extra"] = floatArrayOf(t.reflection, if (skyTex != 0) 1f else 0f, 1f, t.night)
        u["coverRect"] = ZERO4; u["coverA"] = ZERO4; u["coverB"] = ZERO4
        u["capRect"] = ZERO4; u["capA"] = ZERO4
        u["beat"] = floatArrayOf(beatGlow, causticClock, 0f, 0f)
        u["look"] = floatArrayOf(surfaceGlare.coerceIn(0f, 1.5f), if (fishSheen) 1f else 0f, 0f, 0f)
    }

    private fun fishUniforms(p: Int, a: FishAgent, aspect: Float, sx: Float, sy: Float, theme: PondTheme, spine: FloatArray) {
        val L = a.length(sx, sy)
        val depth = a.depth
        val ld = theme.lightDirection
        val ll = max(hypot(hypot(ld[0], ld[1]), ld[2]), 1e-5f)
        val lx = ld[0] / ll; val ly = ld[1] / ll
        val lift = (1 - depth) * theme.fishDepth
        val shX = -lx * L * (0.05f + 0.22f * lift)
        val shY = -ly * L * (0.05f + 0.22f * lift) + L * 0.06f * lift
        val m = FishAgent.NODES / 2
        val dEdge = min(min(a.sx[m], sx - a.sx[m]), min(a.sy[m], sy - a.sy[m]))
        val margin = L * 0.4f
        val alpha = ((dEdge + margin) / margin).coerceIn(0f, 1f)
        a.renderSpine(sx, sy, spine)
        glUniform4f(loc(p, "fa"), L, L * aspect, if (a.species.headRight) 1f else -1f, alpha)
        glUniform4f(loc(p, "fb"), depth, a.gulp, shX, shY)
        val bank = (a.angularVelocity / 2.4f).coerceIn(-1f, 1f) * 0.45f
        val rest = (1 - a.speed / max(a.cruise * 0.7f, 1e-4f)).coerceIn(0f, 1f)
        glUniform4f(loc(p, "fc"), bank, rest, a.wanderSeed, 0f)
        glUniform2fv(loc(p, "spine"), FishAgent.NODES, spine, 0)
    }

    private fun drawGlyphs(gs: List<FloatingGlyph>, shadow: Boolean, theme: PondTheme, flip: Float) {
        if (gs.isEmpty()) return
        use(pGlyph, flip > 0.5f)
        val ld = theme.lightDirection
        val ll = max(hypot(hypot(ld[0], ld[1]), ld[2]), 1e-5f)
        for (g in gs) {
            if (g.alpha <= 0.01f) continue
            val t = glyphTexture(g.text, g.fontSize) ?: continue
            val bucket = max(8, (g.fontSize.toInt() + 3) / 4 * 4).toFloat()
            val k = g.fontSize / bucket
            val w = t[1] / GLYPH_SCALE * g.scale * k
            val h = t[2] / GLYPH_SCALE * g.scale * k
            var px = g.x; var py = g.y
            var col = floatArrayOf(((g.color shr 16) and 0xFF) / 255f, ((g.color shr 8) and 0xFF) / 255f, (g.color and 0xFF) / 255f, ((g.color ushr 24) and 0xFF) / 255f)
            var blur = g.depth * 3.2f
            var alpha = g.alpha
            if (shadow) {
                px += -ld[0] / ll * (6 + g.depth * 30); py += -ld[1] / ll * (6 + g.depth * 30) + 6
                col = floatArrayOf(0f, 0f, 0f, 0.3f)
                blur = 3.2f
                alpha *= 1 - g.depth / 0.35f
            }
            glUniform4f(loc(pGlyph, "ga"), px, py, w, h)
            glUniform4f(loc(pGlyph, "gb"), g.rotation, alpha, blur, if (shadow) 0f else g.depth)
            glUniform4fv(loc(pGlyph, "gcolor"), 1, col, 0)
            texUnit(pGlyph, "tex", 0, t[0])
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }
    }

    private var partBuf: FloatBuffer = ByteBuffer.allocateDirect(8 * 4 * 700).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private fun drawParticles(ps: List<Particle>, flip: Float) {
        if (ps.isEmpty()) return
        if (partBuf.capacity() < ps.size * 8) partBuf = ByteBuffer.allocateDirect(ps.size * 8 * 4 * 2).order(ByteOrder.nativeOrder()).asFloatBuffer()
        partBuf.clear()
        for (p in ps) {
            partBuf.put(p.x); partBuf.put(p.y); partBuf.put(p.radius); partBuf.put(p.kind.toFloat())
            partBuf.put(min(p.age / max(p.life, 1e-3f), 1f)); partBuf.put(p.z); partBuf.put(p.seed); partBuf.put(0f)
        }
        partBuf.flip()
        use(pPart, flip > 0.5f)
        texUnit(pPart, "sky", 0, skyTex)
        glBindBuffer(GL_ARRAY_BUFFER, partVbo)
        glBufferData(GL_ARRAY_BUFFER, ps.size * 32, partBuf, GL_STREAM_DRAW)
        glEnableVertexAttribArray(1); glEnableVertexAttribArray(2)
        glVertexAttribPointer(1, 4, GL_FLOAT, false, 32, 0)
        glVertexAttribPointer(2, 4, GL_FLOAT, false, 32, 16)
        glVertexAttribDivisor(1, 1); glVertexAttribDivisor(2, 1)
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, ps.size)
        glDisableVertexAttribArray(1); glDisableVertexAttribArray(2)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
    }

    companion object {
        const val FISH_SEG = 40
        const val GLYPH_SCALE = 2.5f
        val ZERO4 = FloatArray(4)
        @Suppress("unused") private fun p(x: Float) = x.pow(1)
    }
}
