package me.rrmm.yinduo.qishui

/** 汽水短信登录的表单（iOS YDLoginForms）。纯计算，QishuiSmsTest 直接测。 */
object QishuiSms {
    /** passport 的 mix_mode=1：每个字节与 5 异或，写成两位小写十六进制。 */
    fun xor5(text: String) = text.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format((it.toInt() and 0xFF) xor 5) }

    /** 大陆手机号 → 「+86 1xxxxxxxxxx」；不是 1 开头的 11 位数字返回 null。 */
    fun mobile(phone: String): String? = phone.filter { it in '0'..'9' }.takeIf { it.length == 11 && it[0] == '1' }?.let { "+86 $it" }

    fun code(text: String): String? = text.filter { it in '0'..'9' }.takeIf { it.length in 4..8 }

    /** type=24 是「短信登录」。 */
    fun sendForm(mobile: String) = mapOf("is6Digits" to "1", "mix_mode" to "1", "mobile" to xor5(mobile), "type" to xor5("24"), "fixed_mix_mode" to "1")

    fun loginForm(mobile: String, code: String) =
        mapOf("service" to "https://api.qishui.com", "mix_mode" to "1", "mobile" to xor5(mobile), "code" to xor5(code), "fixed_mix_mode" to "1")
}
