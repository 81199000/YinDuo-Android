package me.rrmm.yinduo.ui2

import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import me.rrmm.yinduo.qishui.QishuiVerifyScript
import org.json.JSONTokener
import kotlin.coroutines.resume

private val CardC = Color(0xFF1C1C1E)

private suspend fun WebView.eval(js: String): Any? = suspendCancellableCoroutine { k ->
    evaluateJavascript(js) { v -> if (k.isActive) k.resume(runCatching { JSONTokener(v).nextValue() }.getOrNull()) }
}

/**
 * 汽水安全验证（iOS QishuiVerifyView）：发码、填码是原生控件，官方组件在底下照常运行；
 * 滑块这类没法原生化的步骤直接露出官方页面。点空白处不关，只有「取消」和返回键才取消验证。
 */
@Composable
fun QishuiVerifyDialog(web: WebView, onCancel: () -> Unit, onUsePhone: (() -> Unit)? = null) = key(web) {
    Dialog(onCancel, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        var snap by remember { mutableStateOf(QishuiVerifyScript.Snapshot()) }
        var code by remember { mutableStateOf("") }
        var showWeb by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var notice by remember { mutableStateOf("") }
        val scope = rememberCoroutineScope()
        val focus = remember { FocusRequester() }
        val step = snap.step
        val webShown = showWeb || step == QishuiVerifyScript.Step.WEB
        LaunchedEffect(Unit) {
            while (true) {
                (web.eval(QishuiVerifyScript.SNAPSHOT) as? String)?.let(QishuiVerifyScript::parse)?.let { snap = it }
                delay(400)
            }
        }
        LaunchedEffect(step) {
            notice = ""
            if (step == QishuiVerifyScript.Step.CODE) { delay(100); runCatching { focus.requestFocus() } } else code = ""
        }
        fun send() {
            if (busy) return
            scope.launch {
                busy = true; notice = ""
                val before = snap
                val ok = web.eval(QishuiVerifyScript.SEND) == true
                delay(2000)
                if (!ok || snap == before) notice = "没有反应的话，点右上角「官方页面」操作"
                busy = false
            }
        }
        fun submit() {
            if (busy || code.length < 4) return
            scope.launch {
                busy = true; notice = ""
                web.eval(QishuiVerifyScript.submit(code))
                delay(3000)   // 通过时整个弹窗会自动关掉
                if (snap.error.isEmpty()) notice = "还没通过的话，点右上角「官方页面」看提示"
                busy = false
            }
        }
        Column(Modifier.padding(16.dp).widthIn(max = 440.dp).fillMaxWidth().heightIn(max = if (webShown) 620.dp else 340.dp)
            .background(CardC, RoundedCornerShape(24.dp)).padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth().height(28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("汽水安全验证", fontSize = pt(16f), fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, modifier = Modifier.weight(1f))
                if (onUsePhone != null) Text("改用手机号", fontSize = pt(14f), color = CyanC, modifier = Modifier.tap(onUsePhone))
                if (step == QishuiVerifyScript.Step.SEND || step == QishuiVerifyScript.Step.CODE)
                    Text(if (webShown) "验证码" else "官方页面", fontSize = pt(14f), color = CyanC, modifier = Modifier.tap { showWeb = !showWeb })
                Text("取消", fontSize = pt(14f), color = CyanC, modifier = Modifier.tap(onCancel))
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                // 官方组件一直留在界面里保持运行，原生表单只是盖在上面
                AndroidView({ (web.parent as? ViewGroup)?.removeView(web); web }, Modifier.fillMaxSize().clip(RoundedCornerShape(14.dp)).background(Color.White))
                if (!webShown) Column(Modifier.fillMaxSize().background(CardC).swallowTaps(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
                    when (step) {
                        QishuiVerifyScript.Step.SEND -> {
                            Hint(snap.hint.ifEmpty { "汽水要求短信验证后才能登录" })
                            MainKey(if (busy) "正在发送…" else "发送短信验证码", !busy, ::send)
                        }
                        QishuiVerifyScript.Step.CODE -> {
                            Hint(snap.hint.ifEmpty { "输入收到的短信验证码" })
                            BasicTextField(code, { v -> code = v.filter { it.isDigit() }.take(snap.length) }, singleLine = true, cursorBrush = SolidColor(CyanC),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                textStyle = TextStyle(color = Color.White, fontSize = pt(26f), fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
                                modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "短信验证码" }
                                    .background(w(0.08f), RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 10.dp))
                            MainKey(if (busy) "正在验证…" else "验证", !busy && code.length >= 4, ::submit)
                            if (snap.resend.isNotEmpty()) Text(snap.resend, fontSize = pt(13f), color = if (snap.canResend && !busy) CyanC else w(0.4f),
                                modifier = Modifier.tap { if (snap.canResend) send() })
                        }
                        else -> { CircularProgressIndicator(color = CyanC); Hint("正在打开验证…") }
                    }
                    snap.error.ifEmpty { notice }.takeIf { it.isNotEmpty() }?.let { Text(it, fontSize = pt(13f), color = RedC, textAlign = TextAlign.Center) }
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) = Text(text, fontSize = pt(14f), color = w(0.65f), textAlign = TextAlign.Center)

@Composable
private fun MainKey(title: String, enabled: Boolean, onTap: () -> Unit) =
    Box(Modifier.fillMaxWidth().height(40.dp).background(CyanC.copy(alpha = if (enabled) 1f else 0.35f), RoundedCornerShape(10.dp))
        .tap { if (enabled) onTap() }, Alignment.Center) {
        Text(title, fontSize = pt(15f), fontWeight = FontWeight.SemiBold, color = Color.Black)
    }
