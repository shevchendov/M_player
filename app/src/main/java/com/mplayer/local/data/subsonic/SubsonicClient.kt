package com.mplayer.local.data.subsonic

import com.mplayer.local.data.source.HttpTransport
import com.mplayer.local.data.source.HttpUrlTransport
import com.mplayer.local.data.source.SourceException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID

/**
 * Subsonic REST 客户端(设计 §2.1):HttpTransport 之上拼认证参数、执行 GET、解析顶层响应。
 * 执行偏差(2026-12-30 用户拍板):design.md 原文「OkHttp 单实例」→ 复用既有自研 [HttpTransport]
 * (范式「不引第三方网络库」),零新依赖;stream 不经 app 下载,URL 直接交 ExoPlayer 拉取。
 *
 * 认证:token = hex(md5(password + salt)),salt 每请求随机(stream 例外:按 songId
 * 确定性派生,见 [streamUrl]——播放缓存键稳定的前提,安全评审 R1 复核零损失);
 * API 版 1.16.1;c=M_PLAYER 必填。
 * 线程:HTTP 挂调用方调度器(阻塞 I/O 由 VM 层切 IO 池,本层不额外切)。
 */
class SubsonicClient(
    private val baseUrl: String,
    private val user: String,
    private val password: String,
    private val transport: HttpTransport = HttpUrlTransport(),
    /** salt 生成器注入便于测试校验 token 算法(生产为每请求随机)。 */
    private val saltGenerator: () -> String = { UUID.randomUUID().toString().replace("-", "").take(12) },
) {

    /** 认证+公共参数(f=json)。 */
    fun authParams(salt: String = saltGenerator()): String {
        val token = md5Hex(password + salt)
        return "u=${urlEncode(user)}&t=$token&s=$salt&v=$API_VERSION&c=$CLIENT&f=json"
    }

    /**
     * 可播放直链(流式转码省流量,默认 128kbps)。URL 交 ExoPlayer,app 不自行下载。
     *
     * salt 按 songId **确定性派生**(md5(songId) 前 12 位,与其余端点的每请求随机不同):
     * 同歌 URL 稳定 → PlaybackService 缓存键(t@maxBitRate 凭据指纹)稳定命中;
     * 服务器改密 → 所有 t 全变 → 旧缓存键孤儿化被 LRU 淘汰(200+错误 body 毒缓存
     * 隔离,设计 R1)。salt 本就明文随 URL 传输、token 不改仍需密码才可推,确定性
     * 零安全损失(对抗性复审 R1 确认)。
     */
    fun streamUrl(songId: String, maxBitRate: Int = DEFAULT_MAX_BIT_RATE): String {
        val salt = md5Hex(songId).take(12)
        return "$baseUrl/rest/stream?${authParams(salt)}&id=${urlEncode(songId)}&maxBitRate=$maxBitRate"
    }

    /** 封面直链(专辑网格/行封面用)。 */
    fun coverArtUrl(coverArtId: String, size: Int = 300): String =
        "$baseUrl/rest/getCoverArt?${authParams()}&id=${urlEncode(coverArtId)}&size=$size"

    suspend fun ping(): Boolean {
        get("ping", "")
        return true
    }

    /** 专辑分页(type: alphabeticalByName/frequent/recent/newest/...);page 式 offset 由调用方算。 */
    suspend fun getAlbumList2(
        type: String = "alphabeticalByName",
        size: Int,
        offset: Int,
    ): List<SubsonicAlbum> {
        val sub = get("getAlbumList2", "type=${urlEncode(type)}&size=$size&offset=$offset")
        return sub.obj("albumList2")?.array("album")
            .orEmpty()
            .mapNotNull { e -> (e as? JsonObject)?.let(::parseAlbum) }
    }

    suspend fun getAlbum(id: String): SubsonicAlbumDetail {
        val sub = get("getAlbum", "id=${urlEncode(id)}")
        val albumObj = sub.obj("album") ?: throw SourceException("专辑数据缺失")
        val album = parseAlbum(albumObj) ?: throw SourceException("专辑数据缺失")
        val songs = albumObj.array("song")
            .orEmpty()
            .mapNotNull { e -> (e as? JsonObject)?.let(::parseSong) }
        return SubsonicAlbumDetail(album, songs)
    }

    /**
     * search3 检索(song 维度;artist/album 维度清零省流量——浏览走 getAlbumList2/getAlbum)。
     * query 空串 = 全部歌曲分页(Navidrome 实测支持,probe 2026-12-30)。
     */
    suspend fun search3(query: String, songCount: Int, songOffset: Int): List<SubsonicSong> {
        val params = "query=${urlEncode(query)}&artistCount=0&albumCount=0" +
            "&songCount=$songCount&songOffset=$songOffset"
        val sub = get("search3", params)
        return sub.obj("searchResult3")?.array("song")
            .orEmpty()
            .mapNotNull { e -> (e as? JsonObject)?.let(::parseSong) }
    }

    suspend fun getSong(id: String): SubsonicSong {
        val sub = get("getSong", "id=${urlEncode(id)}")
        val songObj = sub.obj("song") ?: throw SourceException("歌曲数据缺失")
        return parseSong(songObj) ?: throw SourceException("歌曲数据缺失")
    }

    /** 服务器歌单列表(getPlaylists;每日推荐通道,2026-12-31)。 */
    suspend fun getPlaylists(): List<SubsonicPlaylist> {
        val sub = get("getPlaylists", "")
        return sub.obj("playlists")?.array("playlist")
            .orEmpty()
            .mapNotNull { e -> (e as? JsonObject)?.let(::parsePlaylist) }
    }

    /**
     * 歌单内曲目(getPlaylist):Subsonic 规范用 entry 元素,部分实现用 song——
     * 两者结构同 song,双形态宽容解析(Navidrome 实测为 entry)。
     */
    suspend fun getPlaylist(id: String): List<SubsonicSong> {
        val sub = get("getPlaylist", "id=${urlEncode(id)}")
        val pl = sub.obj("playlist") ?: throw SourceException("歌单数据缺失")
        return (pl.array("entry") ?: pl.array("song"))
            .orEmpty()
            .mapNotNull { e -> (e as? JsonObject)?.let(::parseSong) }
    }

    private fun parsePlaylist(o: JsonObject): SubsonicPlaylist? {
        val id = o.str("id") ?: return null
        val name = o.str("name") ?: return null
        return SubsonicPlaylist(
            id = id,
            name = name,
            songCount = o.str("songCount")?.toIntOrNull() ?: 0,
            changed = o.str("changed"),
        )
    }

    /**
     * 歌词获取(两形态归一,设计 §十一 R8 前置实查 2026-12-30):
     * 1) OpenSubsonic getLyricsBySongId(songId 直查;有 structuredLyrics 即用,可带时间轴);
     * 2) 为空回退 legacy getLyrics(artist+title,需先 getSong 拿元数据)。
     * 两级皆无 → null(上层按「无歌词」处理)。
     */
    suspend fun getLyrics(songId: String): SubsonicLyrics? {
        // 结构化查询容错:端点不可用(非 OpenSubsonic 服务器 404 等)不应阻断 legacy 回退;
        // CancellationException 原样上抛(协程取消不得被吞,OnlineLyrics 同款先例,终审 P2-2)
        val structured = try {
            get("getLyricsBySongId", "id=${urlEncode(songId)}")
                .obj("lyricsList")?.array("structuredLyrics")
                ?.firstNotNullOfOrNull { e -> (e as? JsonObject)?.let(::parseStructuredLyrics) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (structured != null) return structured
        val song = try {
            getSong(songId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return null
        val artist = song.artist ?: return null
        val title = song.title
        val sub = get(
            "getLyrics",
            "artist=${urlEncode(artist)}&title=${urlEncode(title)}",
        )
        val legacy = sub.obj("lyrics")?.str("value")?.takeIf { it.isNotBlank() } ?: return null
        return SubsonicLyrics(
            synced = false,
            lines = legacy.lines().filter { it.isNotBlank() }.map { SubsonicLyrics.Line(0L, it) },
        )
    }

    // —— 内部:请求与顶层解析 ——

    private suspend fun get(endpoint: String, params: String): JsonObject {
        val url = "$baseUrl/rest/$endpoint?${authParams()}${if (params.isEmpty()) "" else "&$params"}"
        val response = try {
            transport.execute(HttpTransport.Request("GET", url))
        } catch (e: Exception) {
            throw SourceException("音乐服务器连接失败", e)
        }
        if (response.code !in 200..299) {
            throw SourceException("音乐服务器响应异常(HTTP ${response.code})")
        }
        val root = try {
            Json.parseToJsonElement(response.body.decodeToString()).jsonObject
        } catch (e: Exception) {
            throw SourceException("音乐服务器响应解析失败", e)
        }
        val sub = root.obj("subsonic-response") ?: throw SourceException("音乐服务器响应格式异常")
        if (sub.str("status") != "ok") {
            throw SourceException(errorMessage(sub.obj("error")))
        }
        return sub
    }

    /** 已知错误码→中文;未知透传服务器 message(SourceException message 面向用户)。 */
    private fun errorMessage(err: JsonObject?): String {
        val serverMsg = err?.str("message") ?: "未知错误"
        return when (err?.str("code")) {
            "40" -> "用户名或密码错误"
            "10" -> "请求参数缺失"
            "70" -> "数据不存在"
            else -> serverMsg
        }
    }

    // —— 内部:条目解析(字段宽容:id 数字/字符串均收,缺席字段置 null) ——

    private fun parseSong(o: JsonObject): SubsonicSong? {
        val id = o.str("id") ?: return null
        val title = o.str("title") ?: return null
        return SubsonicSong(
            id = id,
            title = title,
            artist = o.str("artist"),
            album = o.str("album"),
            albumId = o.str("albumId"),
            durationSec = o.str("duration")?.toIntOrNull() ?: 0,
            coverArt = o.str("coverArt"),
        )
    }

    private fun parseAlbum(o: JsonObject): SubsonicAlbum? {
        val id = o.str("id") ?: return null
        val name = o.str("name") ?: o.str("title") ?: return null
        return SubsonicAlbum(
            id = id,
            name = name,
            artist = o.str("artist"),
            songCount = o.str("songCount")?.toIntOrNull() ?: 0,
            coverArt = o.str("coverArt"),
        )
    }

    private fun parseStructuredLyrics(o: JsonObject): SubsonicLyrics? {
        val lines = o.array("line")
            .orEmpty()
            .mapNotNull { e ->
                val lo = e as? JsonObject ?: return@mapNotNull null
                val text = lo.str("value") ?: return@mapNotNull null
                SubsonicLyrics.Line(lo.str("start")?.toLongOrNull() ?: 0L, text)
            }
        if (lines.isEmpty()) return null
        val synced = o.str("synced")?.toBoolean() ?: false
        return SubsonicLyrics(synced, lines)
    }

    // —— 内部:小工具 ——

    /** JsonPrimitive 取字符串;数字亦转文本(id 宽容);JsonNull/缺席 → null。 */
    private fun JsonObject.str(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject

    private fun JsonObject.array(name: String): JsonArray? = this[name] as? JsonArray

    private fun md5Hex(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun urlEncode(s: String): String = URLEncoder.encode(s, "UTF-8")

    companion object {
        const val DEFAULT_MAX_BIT_RATE = 128
        const val API_VERSION = "1.16.1"
        const val CLIENT = "M_PLAYER"
    }
}
