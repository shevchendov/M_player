package com.mplayer.local.playback

import android.content.Context
import android.net.Uri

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
            "content", "file" -> runCatching {
                resolver.openInputStream(Uri.parse(uri))?.close()
                true
            }.getOrDefault(false)
            else -> true
        }
    }
}
