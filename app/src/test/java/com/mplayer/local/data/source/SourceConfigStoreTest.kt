package com.mplayer.local.data.source

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SourceConfigStoreTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // 清空避免测试间串扰
        context.getSharedPreferences("source_config", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    @Test
    fun write_then_read_back() {
        val store = SourceConfigStore(context)
        store.jamendoClientId = "abc123"
        store.webDavUrl = "https://dav.example.com/"
        store.webDavUser = "user"
        store.webDavPassword = "pass"
        store.customApiUrl = "https://api.example.com"
        store.customApiProfile = "NETEASE"

        // 新实例读回,确认落库
        val fresh = SourceConfigStore(context)
        assertEquals("abc123", fresh.jamendoClientId)
        assertEquals("https://dav.example.com/", fresh.webDavUrl)
        assertEquals("user", fresh.webDavUser)
        assertEquals("pass", fresh.webDavPassword)
        assertEquals("https://api.example.com", fresh.customApiUrl)
        assertEquals("NETEASE", fresh.customApiProfile)
    }

    @Test
    fun defaults_are_blank() {
        val store = SourceConfigStore(context)
        assertEquals("", store.jamendoClientId)
        assertEquals("", store.webDavUrl)
        assertEquals("", store.webDavUser)
        assertEquals("", store.webDavPassword)
        assertEquals("", store.customApiUrl)
        // profile 未配置时取合法域值 GENERIC
        assertEquals("GENERIC", store.customApiProfile)
    }
}
