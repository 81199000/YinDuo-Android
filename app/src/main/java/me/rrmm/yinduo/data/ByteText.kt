package me.rrmm.yinduo.data

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * 容量文字，照 iOS `ByteCountFormatter(countStyle: .file)`：1000 进位，KB 不留小数、MB 最多 1 位、GB 最多 2 位，末尾的 0 去掉。
 * 储存空间页和反馈附件用；下载页 iOS 用的是另一套（`YDDownload.sizeText`，1024 进位），对应 `Downloads.sizeText`。
 */
object ByteText {
    private val units = listOf(Triple("KB", 1_000L, 0), Triple("MB", 1_000_000L, 1), Triple("GB", 1_000_000_000L, 2))

    fun file(bytes: Long): String {
        if (bytes <= 0) return "Zero KB"
        if (bytes == 1L) return "1 byte"
        if (bytes < 1000) return "$bytes bytes"
        for ((i, u) in units.withIndex()) {
            val v = BigDecimal(bytes).divide(BigDecimal(u.second)).setScale(u.third, RoundingMode.HALF_EVEN)
            // 四舍五入后满 1000 就进到下一档（999999 → 1 MB）
            if (v < BigDecimal(1000) || i == units.lastIndex) return "${v.stripTrailingZeros().toPlainString()} ${u.first}"
        }
        return ""
    }
}
