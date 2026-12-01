package com.mplayer.local.data.scanner

import android.app.PendingIntent
import android.app.RecoverableSecurityException
import android.content.ContentResolver
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/**
 * 本地歌曲删除结果(曲库长按删除,UI 控制器据此分派后续动作):
 * - [Deleted]:已直删(系统已完成,无需确认窗);
 * - [Confirm]:需要系统确认窗 —— 用 [sender] 经 `StartIntentSenderForResult` 启动,
 *   RESULT_OK 后系统才真正删除;
 * - [Failed]:失败(文件可能已不在/权限拒绝/未知异常),UI 给「删除失败」toast,绝不崩。
 */
sealed interface SongDeleteOutcome {
    /** 已直删(系统已完成,无需确认窗)。 */
    data object Deleted : SongDeleteOutcome

    /** 需系统确认窗(用户确认后才删;RESULT_CANCELED = 用户反悔,no-op)。 */
    data class Confirm(val sender: IntentSender) : SongDeleteOutcome

    /** 失败(文件可能已不在/权限拒绝/未知异常),UI 提示「删除失败」。 */
    data object Failed : SongDeleteOutcome
}

/**
 * 本地歌曲删除器(Round B 长按删除,曲库四个歌曲列表共用;在线已下载行不走这里 ——
 * 那条路径复用 TrackDownloader.deleteDownloaded 登记阶梯)。
 *
 * 版本分支(由调用方按 SDK 派遣,本类各自 try/catch 隔离,异常一律收敛为 [SongDeleteOutcome.Failed]):
 * - **Android 11+**:[deleteWithConfirm] —— `MediaStore.createDeleteRequest` 系统确认窗
 *   (分区存储标准流程,用户在系统弹窗里确认;也是跨应用媒体文件删除的唯一正规途径);
 * - **Android 10**:[deleteOnQ] —— 先尝试直删;被分区存储拒绝
 *   (`RecoverableSecurityException`)→ 用异常自带的 intentSender 走同一系统确认窗;
 * - **Android 9 及以下**:[deleteDirect] —— WRITE_EXTERNAL_STORAGE 已授权(乐库首启
 *   与 READ 同组一并申请),`ContentResolver.delete` 直删。
 *
 * 测试:[createDeleteRequest] 可注入(默认系统实现)—— Robolectric 无该 API 的 shadow,
 * 成功路径经注入假体验证 intent 构造;失败路径真实走 resolver 异常收敛。
 */
class SongDeleter(
    private val resolver: ContentResolver,
    /** createDeleteRequest 注入点(单测):默认系统实现(仅 Android 11+ 存在)。 */
    private val createDeleteRequest: (ContentResolver, List<Uri>) -> PendingIntent =
        { r, uris ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                MediaStore.createDeleteRequest(r, uris)
            } else {
                throw UnsupportedOperationException("createDeleteRequest requires Android 11+")
            }
        },
) {

    /**
     * Android 9 及以下(以及任何版本的安全尝试):`resolver.delete` 直删。
     * 返回 0 行 = 媒体库里没这行(文件本就不在)→ [SongDeleteOutcome.Failed],
     * 由 UI 提示失败 —— 与「删除成功但行消失」不同,后者不该静默装成功。
     */
    fun deleteDirect(uri: Uri): SongDeleteOutcome = try {
        if (resolver.delete(uri, null, null) > 0) {
            SongDeleteOutcome.Deleted
        } else {
            SongDeleteOutcome.Failed
        }
    } catch (e: Exception) {
        SongDeleteOutcome.Failed
    }

    /**
     * Android 11+:`MediaStore.createDeleteRequest` 构造系统确认窗 PendingIntent。
     * 任何异常(未到 R / provider 拒绝 / unknown uri)→ [SongDeleteOutcome.Failed],不崩。
     */
    fun deleteWithConfirm(uri: Uri): SongDeleteOutcome = try {
        SongDeleteOutcome.Confirm(createDeleteRequest(resolver, listOf(uri)).intentSender)
    } catch (e: Exception) {
        SongDeleteOutcome.Failed
    }

    /**
     * Android 10 专属:先直删;被分区存储拒绝时(`RecoverableSecurityException`,Q 对
     * 他人贡献媒体的标准拒绝方式)→ 用异常自带的 intentSender 走系统确认窗。
     * 非 Q 设备调用自动退回 [deleteDirect](类引用随方法体懒解析,≤28 设备不触发该 catch)。
     */
    fun deleteOnQ(uri: Uri): SongDeleteOutcome {
        if (Build.VERSION.SDK_INT != Build.VERSION_CODES.Q) return deleteDirect(uri)
        return try {
            if (resolver.delete(uri, null, null) > 0) {
                SongDeleteOutcome.Deleted
            } else {
                SongDeleteOutcome.Failed
            }
        } catch (e: RecoverableSecurityException) {
            try {
                SongDeleteOutcome.Confirm(e.userAction.actionIntent.intentSender)
            } catch (e2: Exception) {
                SongDeleteOutcome.Failed
            }
        } catch (e: Exception) {
            SongDeleteOutcome.Failed
        }
    }
}
