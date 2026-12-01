package com.mplayer.local.ui.settings

import android.util.Base64
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mplayer.local.data.source.HttpTransport
import com.mplayer.local.data.source.SourceConfigStore
import com.mplayer.local.data.source.SourceManager
import com.mplayer.local.data.source.custom.CustomApiProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URLEncoder

/** 设置页状态:六项配置的界面编辑值 + 测试连接进行态/结果(文案全中文)。 */
data class SettingsUiState(
    val jamendoClientId: String,
    val webDavUrl: String,
    val webDavUser: String,
    val webDavPassword: String,
    val customApiUrl: String,
    val customApiProfile: CustomApiProfile,
    val testing: Boolean = false,
    /** 「连接成功」/「连接失败:<原因>」;null = 尚未测试。 */
    val testResult: String? = null,
    /** 评审修复 A4:保存 http:// 源时的一次性明文风险提示;null = 不显示。 */
    val cleartextHint: String? = null,
)

/**
 * 音源设置 VM(M3 Task 7):
 * - [updateJamendoClientId] 等六个 update 只改界面状态不落库,统一由 [save] 一次性写回;
 * - [test] 用**界面当前值**(未保存也生效)按源发一个最小探测请求,回写中文结果;
 * - 保存成功后经 [onConfigChanged] 通知调用方失效在线直链缓存(MainActivity 注入)。
 */
class SettingsViewModel(
    private val store: SourceConfigStore,
    private val manager: SourceManager,
    private val transport: HttpTransport,
    private val onConfigChanged: () -> Unit,
) : ViewModel() {

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    // ---------- update:只改 state,不落库 ----------

    fun updateJamendoClientId(v: String) {
        _state.value = _state.value.copy(jamendoClientId = v)
    }

    fun updateWebDavUrl(v: String) {
        _state.value = _state.value.copy(webDavUrl = v)
    }

    fun updateWebDavUser(v: String) {
        _state.value = _state.value.copy(webDavUser = v)
    }

    fun updateWebDavPassword(v: String) {
        _state.value = _state.value.copy(webDavPassword = v)
    }

    fun updateCustomApiUrl(v: String) {
        _state.value = _state.value.copy(customApiUrl = v)
    }

    fun updateCustomApiProfile(v: CustomApiProfile) {
        _state.value = _state.value.copy(customApiProfile = v)
    }

    // ---------- save / test ----------

    /** 六项一次性写回 store(重复调用幂等),成功后回调 [onConfigChanged]。
     *  评审修复 A4:保存含 http:// 音源时给一次性「明文传输」提示(内网自建源是产品
     *  前提,不拦截配置,只告知风险;仅提示一次,SharedPreferences 记 flag)。 */
    fun save() {
        val s = _state.value
        store.jamendoClientId = s.jamendoClientId
        store.webDavUrl = s.webDavUrl
        store.webDavUser = s.webDavUser
        store.webDavPassword = s.webDavPassword
        store.customApiUrl = s.customApiUrl
        store.customApiProfile = s.customApiProfile.name
        val hasCleartext = s.webDavUrl.startsWith("http://") ||
            s.customApiUrl.startsWith("http://")
        val hint = if (hasCleartext && !store.cleartextHintShown) {
            store.cleartextHintShown = true
            "提示:http:// 为明文传输,账号密码可能被嗅探;内网自建源可接受,公网建议改用 https"
        } else {
            null
        }
        _state.value = s.copy(cleartextHint = hint)
        onConfigChanged()
    }

    /**
     * 测试连接([sourceId] 取各源 id:jamendo / webdav / custom):
     * - 未配置(按界面值)→ 不触网直接报「音源未配置」;测试中重复点击忽略;
     * - 探测请求:jamendo → GET /tracks/?limit=1;webdav → PROPFIND 根目录 Depth:0;
     *   custom → 按档位拼 search 最小请求;
     * - 成功(2xx)→「连接成功」;失败 →「连接失败:<中文原因>」(网络错误 / HTTP 码)。
     *
     * 实现取舍:不复用各 Source 方法——Source 一律从 store 现读配置,拿不到**未保存**的
     * 界面值;故按各源协议手拼最小请求(错误文案与各源语义保持一致)。
     */
    fun test(sourceId: String) {
        if (_state.value.testing) return
        if (manager.byId(sourceId) == null) {
            _state.value = _state.value.copy(testResult = "连接失败:未知音源")
            return
        }
        val request = buildTestRequest(sourceId)
        if (request == null) {
            _state.value = _state.value.copy(testResult = "连接失败:音源未配置")
            return
        }
        _state.value = _state.value.copy(testing = true, testResult = null)
        viewModelScope.launch {
            val outcome = try {
                // transport 是阻塞 I/O(HttpURLConnection),必须切 IO,避免主线程网络异常
                val response = withContext(Dispatchers.IO) { transport.execute(request) }
                if (response.code in 200..299) "连接成功" else "连接失败:HTTP ${response.code}"
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                "连接失败:网络错误"
            } catch (e: Exception) {
                // transport 未预期异常不逃逸,UI 永远拿到一行中文结果;
                // 评审修复 A11:不透传 e.message(可能含主机名/内嵌凭证 URL),固定中文文案
                "连接失败:未知错误"
            }
            _state.value = _state.value.copy(testing = false, testResult = outcome)
        }
    }

    /** 按源构造最小探测请求;对应配置项为空(未配置)返回 null,调用方不触网。 */
    private fun buildTestRequest(sourceId: String): HttpTransport.Request? {
        val s = _state.value
        return when (sourceId) {
            SOURCE_JAMENDO ->
                if (s.jamendoClientId.isBlank()) null
                else HttpTransport.Request(
                    method = "GET",
                    url = "$JAMENDO_API_BASE/tracks/?client_id=${enc(s.jamendoClientId)}" +
                        "&format=json&limit=1",
                )

            SOURCE_WEBDAV ->
                if (s.webDavUrl.isBlank()) null
                else HttpTransport.Request(
                    method = "PROPFIND",
                    // 与 WebDavSource.browse 的根目录构造一致(trimEnd('/') + "/"),Depth 0 更轻
                    url = "${s.webDavUrl.trimEnd('/')}/",
                    headers = webDavHeaders(s) + mapOf("Depth" to "0"),
                )

            SOURCE_CUSTOM ->
                if (s.customApiUrl.isBlank()) null
                else when (s.customApiProfile) {
                    CustomApiProfile.GENERIC -> HttpTransport.Request(
                        method = "GET",
                        url = "${s.customApiUrl.trimEnd('/')}/search" +
                            "?q=${enc(SEARCH_PROBE_QUERY)}&page=0",
                    )

                    CustomApiProfile.NETEASE -> HttpTransport.Request(
                        method = "GET",
                        url = "${s.customApiUrl.trimEnd('/')}/search" +
                            "?keywords=${enc(SEARCH_PROBE_QUERY)}&limit=$NETEASE_PAGE_SIZE&offset=0",
                    )
                }

            // 未知音源已在 test() 前置拦截,不可达
            else -> null
        }
    }

    /** WebDAV Basic 鉴权头(与 WebDavSource 同规则:账密均空 = 未配置,不带头)。 */
    private fun webDavHeaders(s: SettingsUiState): Map<String, String> {
        if (s.webDavUser.isBlank() && s.webDavPassword.isBlank()) return emptyMap()
        val token = Base64.encodeToString(
            "${s.webDavUser}:${s.webDavPassword}".toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP,
        )
        return mapOf("Authorization" to "Basic $token")
    }

    /** 初值读 store;profile 非法取值回落 GENERIC(与 CustomApiSource 同规则)。 */
    private fun initialState(): SettingsUiState = SettingsUiState(
        jamendoClientId = store.jamendoClientId,
        webDavUrl = store.webDavUrl,
        webDavUser = store.webDavUser,
        webDavPassword = store.webDavPassword,
        customApiUrl = store.customApiUrl,
        customApiProfile = runCatching { CustomApiProfile.valueOf(store.customApiProfile) }
            .getOrDefault(CustomApiProfile.GENERIC),
    )

    private fun enc(raw: String): String = URLEncoder.encode(raw, "UTF-8")

    private companion object {
        const val SOURCE_JAMENDO = "jamendo"
        const val SOURCE_WEBDAV = "webdav"
        const val SOURCE_CUSTOM = "custom"
        // 与 JamendoSource / CustomApiSource 的私有常量保持一致(源未公开,此处对齐)
        const val JAMENDO_API_BASE = "https://api.jamendo.com/v3.0"
        const val NETEASE_PAGE_SIZE = 30
        const val SEARCH_PROBE_QUERY = "a"
    }
}
