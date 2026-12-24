package me.rrmm.yinduo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import me.rrmm.yinduo.R

/** 池水色系：深青底 + 金鱼橙点缀，对齐 iOS 版默认主题。 */
object Pond {
    val deep = Color(0xFF0B1A1F)
    val water = Color(0xFF12303A)
    val surface = Color(0xFF173A45)
    val koi = Color(0xFFFF8A3D)
    val ink = Color(0xFFE8F1F2)
    val mist = Color(0xFF8FB3BA)
    val brush = FontFamily(Font(R.font.mashanzheng))
    val title = FontFamily(Font(R.font.zcoolxiaowei))
}

@Composable
fun YinDuoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Pond.koi, onPrimary = Color.Black,
            background = Pond.deep, onBackground = Pond.ink,
            surface = Pond.water, onSurface = Pond.ink,
            surfaceVariant = Pond.surface, onSurfaceVariant = Pond.mist,
            secondaryContainer = Pond.surface, onSecondaryContainer = Pond.ink,
        ),
        // Material 默认正文自带 24sp 行高和 0.5sp 字距，小字会被撑高、撑宽；iOS 是按字号自然行高、不加字距
        typography = Typography(bodyLarge = TextStyle(fontSize = 16.sp, letterSpacing = 0.sp)),
        content = content,
    )
}
