package me.rrmm.yinduo

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import me.rrmm.yinduo.pond.PondController
import me.rrmm.yinduo.ui2.PondHost
import me.rrmm.yinduo.ui.RootScreen
import me.rrmm.yinduo.ui2.YinDuoRoot
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import me.rrmm.yinduo.ui.YinDuoTheme

class MainActivity : ComponentActivity() {
    override fun onResume() { super.onResume(); me.rrmm.yinduo.net.AppForeground.active = true; onForeground?.invoke() }
    override fun onPause() { me.rrmm.yinduo.net.AppForeground.active = false; super.onPause() }

    companion object {
        /** 回前台回调（iOS scenePhase == .active → checkLogins）。 */
        var onForeground: (() -> Unit)? = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // iOS：statusBarHidden + persistentSystemOverlays(.hidden)——全屏鱼池，系统栏收起（从边缘划出临时显示）
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val pondOnly = intent?.getBooleanExtra("pondOnly", false) == true
        val legacy = intent?.getBooleanExtra("legacy", false) == true
        setContent {
            YinDuoTheme {
                if (pondOnly) {
                    val c = remember { PondController(this) }
                    PondHost(c, Modifier.fillMaxSize())
                } else if (legacy) RootScreen() else YinDuoRoot()
            }
        }
    }
}
