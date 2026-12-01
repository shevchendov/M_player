package com.mplayer.local.playback

import android.content.Context
import androidx.core.net.toUri

/**
 * 恢复时 uri 可读性探测:
 * - content/file:openInputStream 试开(文件被删/不可访问即 false);
 * - http(s) 等远程直链:不做网络探测(M1 队列仅本地源;直链失效留给播放期静默跳过)。
 */
class AndroidUriReadable(context: Context) : UriReadable {

    private val resolver = context.applicationContext.contentResolver

    override fun canRead(uri: String): Boolean {
        val scheme = uri.substringBefore(':', "").lowercase()
        return when (scheme) {
            // 评审修复(建议 9):openInputStream 可能返回 null 而不抛(Javadoc 明示),
            // 原写法 ?.close() 吞掉 null 后无条件 true,坏条目误判可读
            "content", "file" -> runCatching {
                resolver.openInputStream(uri.toUri())?.use { } != null
            }.getOrDefault(false)
            else -> true
        }
    }
}
