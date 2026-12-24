package me.rrmm.yinduo.netease

import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 网易云请求加密（weapi / eapi），与 iOS 版 NeteaseCrypto 逐字节一致。
 * weapi：两轮 AES-128-CBC；第二轮密钥固定，RSA 密文预先算好。
 * eapi：AES-128-ECB 加密 "路径-36cd479b6b5-正文-36cd479b6b5-md5"，输出大写 hex。
 */
object NeteaseCrypto {
    private const val WEAPI_PRESET_KEY = "0CoJUm6Qyw8W8jud"
    private const val WEAPI_IV = "0102030405060708"
    private const val WEAPI_SECRET_KEY = "kumone2026abcDEF"
    private const val WEAPI_ENC_SEC_KEY =
        "38cef2efdbcc1cfd6a44d81620dae5d23091f50ef27e01a1b1bb7e998e0fde2d" +
        "7ab6002a9e79a3c195f661cbde80e21e6245997b11b54d28407115822f95d447" +
        "7cc06b5a77de46fab6568410abf1229abef81b4c8588f386149010d190bb0b04" +
        "f064be330bd877a4d4b99514febbdb4335b10744b13d9f7ee24d314d6e62cdc9"
    private const val EAPI_KEY = "e82ckenh8dichen8"

    fun weapi(payload: String): Map<String, String> {
        val enc = Base64.getEncoder()
        val first = enc.encodeToString(aes(payload.toByteArray(), WEAPI_PRESET_KEY, WEAPI_IV))
        val second = enc.encodeToString(aes(first.toByteArray(), WEAPI_SECRET_KEY, WEAPI_IV))
        return mapOf("params" to second, "encSecKey" to WEAPI_ENC_SEC_KEY)
    }

    fun eapi(apiPath: String, payload: String): Map<String, String> {
        val digest = md5Hex("nobody${apiPath}use${payload}md5forencrypt")
        val data = "$apiPath-36cd479b6b5-$payload-36cd479b6b5-$digest"
        return mapOf("params" to hex(aes(data.toByteArray(), EAPI_KEY, null)).uppercase())
    }

    fun md5Hex(text: String): String =
        hex(MessageDigest.getInstance("MD5").digest(text.toByteArray()))

    private fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format("%02x", b.toInt() and 0xff))
        return sb.toString()
    }

    private fun aes(data: ByteArray, key: String, iv: String?): ByteArray {
        val spec = SecretKeySpec(key.toByteArray(), "AES")
        val cipher = if (iv != null) {
            Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
                init(Cipher.ENCRYPT_MODE, spec, IvParameterSpec(iv.toByteArray()))
            }
        } else {
            Cipher.getInstance("AES/ECB/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, spec) }
        }
        return cipher.doFinal(data)
    }
}
