package me.rrmm.yinduo.data

/** 点爱心后的提示（iOS AggPlayback.summary）：「已收藏：QQ、网易云 · 酷狗没有这首 · 波点失败：…」，每家结果都报。 */
fun likeSummary(liked: Boolean, ok: List<String>, missing: List<String>, failed: Map<String, String>, short: (String) -> String): String {
    val parts = buildList {
        if (ok.isNotEmpty()) add((if (liked) "已收藏：" else "已取消：") + ok.joinToString("、", transform = short))
        if (missing.isNotEmpty()) add(missing.joinToString("、", transform = short) + "没有这首")
        failed.toSortedMap().forEach { (p, why) -> add("${short(p)}失败：$why") }
    }
    return if (parts.isEmpty()) "没有已登录的平台" else parts.joinToString(" · ")
}
