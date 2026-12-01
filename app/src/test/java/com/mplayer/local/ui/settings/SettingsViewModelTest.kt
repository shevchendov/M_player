package com.mplayer.local.ui.settings

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.mplayer.local.data.source.HttpTransport
import com.mplayer.local.data.source.SourceConfigStore
import com.mplayer.local.data.source.SourceManager
import com.mplayer.local.data.source.custom.CustomApiProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/**
 * [SettingsViewModel] 行为测试:Robolectric 真实 [SourceConfigStore](SharedPreferences)+
 * fake transport(不触外网)。Main 调度器换 UnconfinedTestDispatcher:viewModelScope 内
 * 的 test() 全程同步执行,断言可直接跟在调用后。
 */
@RunWith(RobolectricTestRunner::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    /**
     * 记录请求的假 transport:[respondCode] 固定回放,[failWith] 模拟断网,
     * [gate] 模拟慢响应(并发守卫用),[testingAtExecute] 捕获请求时刻的 testing 状态。
     * requests/testingAtExecute 在 IO 线程写、测试线程轮询读,须线程安全。
     */
    private class FakeTransport : HttpTransport {
        val requests = CopyOnWriteArrayList<HttpTransport.Request>()
        var respondCode: Int = 200
        var failWith: IOException? = null
        var gate: CountDownLatch? = null
        @Volatile
        var testingAtExecute: Boolean? = null
        var stateProbe: () -> Boolean = { false }

        override fun execute(request: HttpTransport.Request): HttpTransport.Response {
            requests += request
            testingAtExecute = stateProbe()
            gate?.await()
            failWith?.let { throw it }
            return HttpTransport.Response(code = respondCode, body = ByteArray(0))
        }
    }

    private lateinit var context: Context
    private lateinit var store: SourceConfigStore
    private lateinit var transport: FakeTransport
    private lateinit var model: SettingsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context = ApplicationProvider.getApplicationContext()
        // 清空避免测试间串扰
        context.getSharedPreferences("source_config", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        store = SourceConfigStore(context)
        transport = FakeTransport()
        model = newModel()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newModel(onConfigChanged: () -> Unit = {}): SettingsViewModel =
        SettingsViewModel(
            store = store,
            manager = SourceManager(store, transport),
            transport = transport,
            onConfigChanged = onConfigChanged,
        ).also { transport.stateProbe = { it.state.value.testing } }

    // ---------- update:只改 state 不落库 ----------

    @Test
    fun update_changes_state_only_not_store() {
        model.updateJamendoClientId("cid")
        model.updateWebDavUrl("https://dav.example.com")
        model.updateWebDavUser("u")
        model.updateWebDavPassword("p")
        model.updateCustomApiUrl("https://api.example.com")
        model.updateCustomApiProfile(CustomApiProfile.NETEASE)

        // 界面状态已更新
        val s = model.state.value
        assertEquals("cid", s.jamendoClientId)
        assertEquals("https://dav.example.com", s.webDavUrl)
        assertEquals("u", s.webDavUser)
        assertEquals("p", s.webDavPassword)
        assertEquals("https://api.example.com", s.customApiUrl)
        assertEquals(CustomApiProfile.NETEASE, s.customApiProfile)

        // 未落库:store 仍为默认空值
        assertEquals("", store.jamendoClientId)
        assertEquals("", store.webDavUrl)
        assertEquals("", store.webDavUser)
        assertEquals("", store.webDavPassword)
        assertEquals("", store.customApiUrl)
        assertEquals("GENERIC", store.customApiProfile)
    }

    @Test
    fun initial_state_loads_from_store() {
        store.jamendoClientId = "stored-cid"
        store.webDavUrl = "https://dav.example.com/"
        store.customApiProfile = "NETEASE"

        val m = newModel()

        assertEquals("stored-cid", m.state.value.jamendoClientId)
        assertEquals("https://dav.example.com/", m.state.value.webDavUrl)
        assertEquals(CustomApiProfile.NETEASE, m.state.value.customApiProfile)
    }

    // ---------- save:六项一次性写回 + 回调 ----------

    @Test
    fun save_persists_all_six_fields_and_reads_back() {
        model.updateJamendoClientId("cid")
        model.updateWebDavUrl("https://dav.example.com")
        model.updateWebDavUser("u")
        model.updateWebDavPassword("p")
        model.updateCustomApiUrl("https://api.example.com")
        model.updateCustomApiProfile(CustomApiProfile.NETEASE)

        model.save()

        // 新实例读回,确认六项全部落库
        val fresh = SourceConfigStore(context)
        assertEquals("cid", fresh.jamendoClientId)
        assertEquals("https://dav.example.com", fresh.webDavUrl)
        assertEquals("u", fresh.webDavUser)
        assertEquals("p", fresh.webDavPassword)
        assertEquals("https://api.example.com", fresh.customApiUrl)
        assertEquals("NETEASE", fresh.customApiProfile)
    }

    @Test
    fun save_invokes_onConfigChanged() {
        var calls = 0
        val m = newModel(onConfigChanged = { calls++ })

        m.save()
        assertEquals(1, calls)

        // 幂等:重复 save 仍正确回调(值相同,缓存失效为无害操作)
        m.save()
        assertEquals(2, calls)
    }

    // ---------- test:成功路径(文案 + 请求取界面值) ----------

    @Test
    fun test_jamendo_success_uses_state_client_id() {
        model.updateJamendoClientId("my client id")

        model.test("jamendo")

        val s = awaitResult()
        assertEquals("连接成功", s.testResult)
        assertFalse(s.testing)
        val request = transport.requests.single()
        assertEquals("GET", request.method)
        // client_id 必须取自界面值(未保存也生效)且被 URL 编码
        assertEquals(
            "https://api.jamendo.com/v3.0/tracks/?client_id=my+client+id&format=json&limit=1",
            request.url,
        )
    }

    @Test
    fun test_webdav_success_sends_propfind_depth0_with_auth() {
        model.updateWebDavUrl("https://dav.example.com/music")
        model.updateWebDavUser("alice")
        model.updateWebDavPassword("secret")

        model.test("webdav")

        val s = awaitResult()
        assertEquals("连接成功", s.testResult)
        val request = transport.requests.single()
        assertEquals("PROPFIND", request.method)
        // 根目录构造与 WebDavSource.browse 一致:trimEnd('/') + "/"
        assertEquals("https://dav.example.com/music/", request.url)
        assertEquals("0", request.headers["Depth"])
        // Basic 鉴权与 WebDavSource 同规则(NO_WRAP,无换行)
        val expected = "Basic " + Base64.encodeToString(
            "alice:secret".toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP,
        )
        assertEquals(expected, request.headers["Authorization"])
    }

    @Test
    fun test_custom_generic_uses_search_url() {
        model.updateCustomApiUrl("https://api.example.com/")

        model.test("custom")

        val s = awaitResult()
        assertEquals("连接成功", s.testResult)
        assertEquals("https://api.example.com/search?q=a&page=0", transport.requests.single().url)
    }

    @Test
    fun test_custom_netease_uses_netease_search_url() {
        model.updateCustomApiUrl("https://api.example.com")
        model.updateCustomApiProfile(CustomApiProfile.NETEASE)

        model.test("custom")

        val s = awaitResult()
        assertEquals("连接成功", s.testResult)
        assertEquals(
            "https://api.example.com/search?keywords=a&limit=30&offset=0",
            transport.requests.single().url,
        )
    }

    // ---------- test:失败路径(中文文案) ----------

    @Test
    fun test_network_failure_reports_chinese_reason() {
        model.updateJamendoClientId("cid")
        transport.failWith = IOException("offline")

        model.test("jamendo")

        val s = awaitResult()
        assertEquals("连接失败:网络错误", s.testResult)
        assertFalse(s.testing)
    }

    @Test
    fun test_http_error_reports_status_code() {
        model.updateJamendoClientId("cid")
        transport.respondCode = 401

        model.test("jamendo")

        val s = awaitResult()
        assertEquals("连接失败:HTTP 401", s.testResult)
        assertFalse(s.testing)
    }

    @Test
    fun test_unconfigured_source_does_not_touch_network() {
        for (sourceId in listOf("jamendo", "webdav", "custom")) {
            model.test(sourceId)
            assertEquals("连接失败:音源未配置", model.state.value.testResult)
            assertFalse(model.state.value.testing)
        }
        // 全程未触网
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun test_unknown_source_reports_unknown() {
        model.test("nope")

        assertEquals("连接失败:未知音源", model.state.value.testResult)
        assertTrue(transport.requests.isEmpty())
    }

    // ---------- test:testing 状态翻转与并发守卫 ----------

    @Test
    fun test_flips_testing_true_during_request_and_false_after() {
        model.updateJamendoClientId("cid")

        model.test("jamendo")

        // 请求执行时刻 testing 必须为 true,结束后回到 false
        awaitResult()
        assertEquals(true, transport.testingAtExecute)
        assertFalse(model.state.value.testing)
    }

    @Test
    fun test_while_testing_is_ignored() {
        model.updateJamendoClientId("cid")
        transport.gate = CountDownLatch(1)
        // 后台线程发起测试:在 execute 的 gate 上阻塞,模拟慢响应
        val worker = Thread { model.test("jamendo") }
        worker.start()
        try {
            assertTrue(awaitFlag { transport.requests.isNotEmpty() })
            assertEquals(true, transport.testingAtExecute)

            // testing 期间再次点击:被忽略,不发第二个请求
            model.test("jamendo")
            assertEquals(1, transport.requests.size)

            transport.gate?.countDown()
        } finally {
            transport.gate?.countDown()
            worker.join()
        }
        val s = awaitResult()
        assertEquals("连接成功", s.testResult)
        assertFalse(s.testing)
    }

    /** 等待测试流程落定(testResult 非空;网络路径经 Dispatchers.IO 异步完成)。 */
    private fun awaitResult(): SettingsUiState {
        awaitFlag { model.state.value.testResult != null }
        return model.state.value
    }

    /** 轮询等待条件成立(无新依赖;超时返回最后一次判定)。 */
    private fun awaitFlag(timeoutMs: Long = 5000, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            Thread.sleep(10)
        }
        return predicate()
    }
}
