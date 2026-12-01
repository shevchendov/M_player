package com.mplayer.local.data.scanner

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/**
 * SongDeleter 单测(Robolectric,零真实设备状态):
 * - Android 9 及以下(sdk 26):resolver.delete 直删 —— 成功/0 行/抛异常三分支收敛;
 * - Android 11+(sdk 34):createDeleteRequest intent 构造 —— 注入假体验证 Confirm 产物,
 *   注入抛异常收敛 Failed(默认实现经 <R 自检抛 Unsupported → 同样收敛,见 sdk 26 用例);
 * - Android 10(sdk 29):直删成功;非 Q 调用 deleteOnQ 自动退回直删(sdk 26 验证)。
 * Q 的 RecoverableSecurityException 恢复窗分支依赖框架异常构造(测试环境不可构造),
 * 不单测 —— 真机回归关注(见 m3-acceptance.md 已知限制)。
 */
@RunWith(RobolectricTestRunner::class)
class SongDeleterTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** 删除脚本假体(注册在自定义 authority 下):按次序出队返回值,null = 抛 SecurityException。 */
    private class ScriptedDeleteProvider(vararg results: Int?) : ContentProvider() {
        private val scripts = ArrayDeque(results.toList())

        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            args: Array<out String>?,
        ): Int = 0

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            args: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
            // 评审修复(提示级):先判空队列再出队 —— 原 `removeFirstOrNull() ?: error` 会把
            // 「null 元素(= 模拟拒绝)」误当「脚本耗尽」吞掉,注释语义与实现不符
            if (scripts.isEmpty()) error("无更多删除脚本")
            return scripts.removeFirstOrNull() ?: throw SecurityException("拒绝删除(模拟分区存储拒绝)")
        }
    }

    /** 独立于 MediaStore 的测试 authority(避免与默认 resolver 行为互相干扰)。 */
    private val testUri: Uri = Uri.parse("content://test.authority/audio/1")

    // ---------- Android 9 及以下:直删 ----------

    @Test
    @Config(sdk = [26])
    fun delete_direct_success_when_resolver_reports_rows() {
        // 未注册 authority:ShadowContentResolver 默认 delete 返回 1 = 删掉 1 行
        val outcome = SongDeleter(context.contentResolver).deleteDirect(testUri)

        assertEquals(SongDeleteOutcome.Deleted, outcome)
    }

    @Test
    @Config(sdk = [26])
    fun delete_direct_zero_rows_converges_to_failed() {
        ShadowContentResolver.registerProviderInternal("test.authority", ScriptedDeleteProvider(0))

        val outcome = SongDeleter(context.contentResolver).deleteDirect(testUri)

        // 0 行 = 媒体库里没这行:诚实报失败(UI 提示「删除失败」),不静默装成功
        assertEquals(SongDeleteOutcome.Failed, outcome)
    }

    @Test
    @Config(sdk = [26])
    fun delete_direct_throwing_resolver_converges_to_failed() {
        ShadowContentResolver.registerProviderInternal("test.authority", ScriptedDeleteProvider(null))

        val outcome = SongDeleter(context.contentResolver).deleteDirect(testUri)

        // 异常隔离:权限拒绝等绝不外抛崩 UI
        assertEquals(SongDeleteOutcome.Failed, outcome)
    }

    // ---------- Android 11+:createDeleteRequest 系统确认窗 ----------

    @Test
    @Config(sdk = [34])
    fun delete_with_confirm_builds_intent_sender_from_injected_request() {
        val confirmIntent = PendingIntent.getActivity(
            context,
            0,
            Intent("test.CONFIRM_DELETE"),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val captured = mutableListOf<List<Uri>>()
        val deleter = SongDeleter(context.contentResolver) { _, uris ->
            captured += uris
            confirmIntent
        }

        val outcome = deleter.deleteWithConfirm(testUri)

        // intent 构造正确:单元素 uri 列表进 createDeleteRequest,产物 Confirm.sender 与注入一致
        val confirm = outcome as SongDeleteOutcome.Confirm
        assertEquals(confirmIntent.intentSender, confirm.sender)
        assertEquals(listOf(listOf(testUri)), captured)
    }

    @Test
    @Config(sdk = [34])
    fun delete_with_confirm_injection_throwing_converges_to_failed() {
        val deleter = SongDeleter(context.contentResolver) { _, _ ->
            error("provider 拒绝 createDeleteRequest(模拟)")
        }

        val outcome = deleter.deleteWithConfirm(testUri)

        assertEquals(SongDeleteOutcome.Failed, outcome)
    }

    @Test
    @Config(sdk = [26])
    fun delete_with_confirm_below_android_11_converges_to_failed() {
        // 默认实现内部自检(R < 11 抛 Unsupported)→ 收敛 Failed,不在旧设备崩
        val outcome = SongDeleter(context.contentResolver).deleteWithConfirm(testUri)

        assertEquals(SongDeleteOutcome.Failed, outcome)
    }

    // ---------- Android 10:直删 + 恢复窗 ----------

    @Test
    @Config(sdk = [29])
    fun delete_on_q_direct_success_when_not_rejected() {
        // 未注册 authority:默认 delete 返回 1 = 直删成功(本应用贡献的文件无需确认窗)
        val outcome = SongDeleter(context.contentResolver).deleteOnQ(testUri)

        assertEquals(SongDeleteOutcome.Deleted, outcome)
    }

    @Test
    @Config(sdk = [29])
    fun delete_on_q_throwing_resolver_converges_to_failed() {
        // 非 RecoverableSecurityException 的拒绝(如 SecurityException 直抛)→ 收敛 Failed
        ShadowContentResolver.registerProviderInternal("test.authority", ScriptedDeleteProvider(null))

        val outcome = SongDeleter(context.contentResolver).deleteOnQ(testUri)

        assertEquals(SongDeleteOutcome.Failed, outcome)
    }

    @Test
    @Config(sdk = [26])
    fun delete_on_q_below_q_falls_back_to_direct_delete() {
        // 守卫:非 Q 设备调用 deleteOnQ 自动退回 deleteDirect(sdk 26 → 直删成功)
        val outcome = SongDeleter(context.contentResolver).deleteOnQ(testUri)

        assertEquals(SongDeleteOutcome.Deleted, outcome)
    }
}
