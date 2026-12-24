package me.rrmm.yinduo.model

/** 音源平台。顺序就是界面里的默认排序。 */
enum class Platform(val label: String, val tag: String) {
    NETEASE("网易云", "netease"),
    QQ("QQ音乐", "qq"),
    QISHUI("汽水", "qishui"),
    KUGOU("酷狗", "kugou"),
    BODIAN("波点", "bodian");

    companion object {
        fun fromTag(tag: String): Platform? = entries.firstOrNull { it.tag == tag }
    }
}

data class Artist(val id: String, val name: String)

data class Song(
    val platform: Platform,
    val id: String,
    val name: String,
    val artists: List<Artist>,
    val album: String,
    val albumId: String?,
    val cover: String?,
    val durationMs: Long,
    /** 平台给的付费标记，仅用于展示 VIP 角标。 */
    val vip: Boolean = false,
    /** QQ 的 media_mid（拼播放文件名用）；波点的 freeSign（官方限免标记）；酷狗的 mixsongid 和各音质 hash；其他平台为空。 */
    val mediaMid: String? = null,
    /** 搜索接口自带的音质线索（iOS YDAggSearch.quality）：3 = Hi-Res、2 = 无损、1 = 极高、0 = 没给。只网易云带 privilege.maxbr。 */
    val maxTier: Int = 0,
) {
    /** 跨平台唯一键，也是播放缓存键的前缀。 */
    val key: String get() = "${platform.tag}:$id"
    val artistText: String get() = artists.joinToString(" / ") { it.name }
}

data class PlaylistInfo(
    val platform: Platform,
    val id: String,
    val name: String,
    val cover: String?,
    val trackCount: Int,
    val creator: String? = null,
    /** 播放量（歌单广场卡片右下角小字），没给为 0。 */
    val playCount: Long = 0,
)

data class Account(
    val platform: Platform,
    val uid: String,
    val nickname: String,
    val avatar: String?,
)

/** 取到的播放地址。trial = 平台只给试听片段。 */
data class StreamInfo(
    val url: String,
    val quality: String,
    val trial: Boolean,
)

/** 音质档位，从低到高。value 是网易云 level 参数。 */
enum class Quality(val label: String, val value: String) {
    STANDARD("标准", "standard"),
    HIGHER("较高", "higher"),
    EXHIGH("极高", "exhigh"),
    LOSSLESS("无损", "lossless"),
    HIRES("Hi-Res", "hires");
}

/** 一条评论（iOS YDComment）。timeMs = 发表时间。 */
data class Comment(val id: String, val nickname: String, val avatar: String?, val content: String, val likeCount: Int, val timeMs: Long)

/** 一页评论：total = 平台报的总数，more = 还能往下翻。 */
data class CommentPage(val items: List<Comment>, val total: Int, val more: Boolean)
