package me.rrmm.yinduo.pond

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * 池子控制器：持有场景、主题、鱼（对应 iOS PondController）。UI 线程调 land()/setTheme()，
 * 实际改动排进 GL 线程执行，场景只在 GL 线程上读写。
 */
class PondController(ctx: Context, themeId: String = "pebbles", fish: List<String>? = null) {
    val catalog = PondCatalog.load(ctx)
    var themeID: String = themeId; private set
    var fishIDs: List<String> = emptyList(); private set
    val scene: PondScene
    val cover = PondCoverAnimator()
    private val queue = java.util.concurrent.ConcurrentLinkedQueue<() -> Unit>()
    @Volatile var energy = 0f
    /** Compose 层每帧报上来的玻璃块（dp），GL 线程读 */
    @Volatile var glass: FloatArray = FloatArray(0)
    /** 整块停画（iOS controller.blackout）：听歌模式整屏盖住鱼池时不再算鱼、不再画水，省电。 */
    @Volatile var blackout = false
    /** 帧率上限（iOS fpsLimit，0 = 不限）：省电 30、面板拉开 15。 */
    @Volatile var fpsLimit = 0
    /** 已画帧数，只在 GL 线程加；测帧率用。 */
    @Volatile var frames = 0L; internal set
    var onTap: ((Float, Float) -> Unit)? = null

    init {
        val t = catalog.theme(themeId) ?: catalog.themes.firstOrNull() ?: PondTheme("empty", "空", "pond/Themes/empty")
        themeID = t.id
        scene = PondScene(t, System.currentTimeMillis())
        fishIDs = fish ?: t.defaultFish
        scene.setFish(fishIDs.mapNotNull { catalog.species(it) })
    }

    fun post(block: () -> Unit) { queue.add(block) }
    internal fun drain() { while (true) { val b = queue.poll() ?: break; b() } }

    /** 只换池底，不动鱼（同 iOS）。 */
    fun setTheme(id: String) { catalog.theme(id)?.let { setTheme(it) } }
    fun setTheme(t: PondTheme) { themeID = t.id; post { scene.setTheme(t) } }

    fun setFish(ids: List<String>) { fishIDs = ids; post { scene.setFish(ids.mapNotNull { catalog.species(it) }) } }

    /** 一个字从空中落到池子 (x,y)（池子坐标 dp）：溅水花，然后入水下沉。 */
    fun land(text: String, x: Float, y: Float, fontSize: Float, color: Int = 0xFFFFFFFF.toInt(), rotation: Float = 0f) =
        post { scene.land(text, x, y, fontSize, color, rotation) }

    fun pulse(strength: Float) = post { scene.pulse(strength) }
}

@SuppressLint("ViewConstructor")
class PondSurfaceView(context: Context, val controller: PondController, font: Typeface?,
                      /** 电视传自己的换算密度，同时降水下清晰度（1080p 实测 33 → 51 帧）；手机为空。 */
                      private val tvDensity: Float? = null) : GLSurfaceView(context) {
    /** 折叠机内外屏密度可能不同，切屏不重建 Activity，得跟着配置更新，不然玻璃和触点会按旧密度错位。 */
    @Volatile private var density = tvDensity ?: context.resources.displayMetrics.density
    private val gl = PondGL(context, font).also { it.coverAnimator = controller.cover; if (tvDensity != null) { it.underScale = 0.5f; it.causticScale = 0.25f } }
    @Volatile private var pxW = 1; @Volatile private var pxH = 1
    private var last = 0L
    private var tapStart: FloatArray? = null
    private var tapAt = 0L

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(object : Renderer {
            override fun onSurfaceCreated(g: GL10?, c: EGLConfig?) { gl.init() }
            override fun onSurfaceChanged(g: GL10?, w: Int, h: Int) { pxW = w; pxH = h }
            override fun onDrawFrame(g: GL10?) {
                if (controller.blackout) {
                    // 听歌模式：清成黑，10 帧空转（不步进场景、不跑着色器）
                    controller.drain()
                    android.opengl.GLES30.glClearColor(0f, 0f, 0f, 1f); android.opengl.GLES30.glClear(android.opengl.GLES30.GL_COLOR_BUFFER_BIT)
                    last = 0L
                    Thread.sleep(100)
                    return
                }
                val cap = controller.fpsLimit
                if (cap > 0 && last != 0L) { val wait = 1_000_000_000L / cap - (System.nanoTime() - last); if (wait > 1_000_000) Thread.sleep(wait / 1_000_000) }
                val now = System.nanoTime()
                val dt = if (last == 0L) 1.0 / 60 else ((now - last) / 1e9).coerceAtMost(0.25)   // 停过再接着画，别一步补完
                last = now
                val sx = pxW / density; val sy = pxH / density
                controller.drain()
                val s = controller.scene
                s.resize(sx, sy)
                s.energy = controller.energy
                PondBeat.tick(s, dt)
                s.step(dt)
                gl.glass = controller.glass
                gl.render(s, sx, sy, pxW, pxH, dt)
                controller.frames++
            }
        })
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (tvDensity == null && newConfig.densityDpi > 0) density = newConfig.densityDpi / 160f
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x / density; val y = e.y / density
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val px = e.getX(i) / density; val py = e.getY(i) / density
                controller.post { controller.scene.touch(px, py, 0.8f) }
                tapStart = if (e.pointerCount == 1) floatArrayOf(x, y) else null
                tapAt = System.currentTimeMillis()
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    val px = e.getX(i) / density; val py = e.getY(i) / density
                    controller.post { controller.scene.drag(px, py) }
                }
                tapStart?.let { if (kotlin.math.hypot(x - it[0], y - it[1]) > 12) tapStart = null }
            }
            MotionEvent.ACTION_UP -> {
                val t = tapStart
                if (t != null && System.currentTimeMillis() - tapAt < 400) controller.onTap?.invoke(t[0], t[1])
                tapStart = null
            }
            MotionEvent.ACTION_CANCEL -> tapStart = null
        }
        return true
    }
}
