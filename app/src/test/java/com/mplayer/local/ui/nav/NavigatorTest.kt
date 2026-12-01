package com.mplayer.local.ui.nav

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigatorTest {

    @Test
    fun starts_at_library() = runTest {
        val nav = Navigator()
        assertEquals(Route.Library, nav.current.first())
    }

    @Test
    fun open_pushes_and_current_updates() = runTest {
        val nav = Navigator()
        nav.open(Route.NowPlaying)
        assertEquals(Route.NowPlaying, nav.current.first())
    }

    @Test
    fun back_pops_to_previous() = runTest {
        val nav = Navigator()
        nav.open(Route.NowPlaying)
        nav.open(Route.QueueEditor)
        assertTrue(nav.back())
        assertEquals(Route.NowPlaying, nav.current.first())
    }

    @Test
    fun back_returns_false_when_stack_empty() = runTest {
        val nav = Navigator()
        assertFalse(nav.back())
        assertEquals(Route.Library, nav.current.first())
    }

    @Test
    fun repeated_open_same_route_does_not_stack() = runTest {
        val nav = Navigator()
        nav.open(Route.NowPlaying)
        nav.open(Route.NowPlaying)
        nav.open(Route.QueueEditor)
        assertTrue(nav.back())
        assertEquals(Route.NowPlaying, nav.current.first())
        assertTrue(nav.back())
        assertEquals(Route.Library, nav.current.first())
        assertFalse(nav.back())
    }

    @Test
    fun open_settings_pushes_and_back_pops() = runTest {
        val nav = Navigator()
        nav.open(Route.Settings)
        assertEquals(Route.Settings, nav.current.first())
        assertTrue(nav.canGoBack)
        assertTrue(nav.back())
        assertEquals(Route.Library, nav.current.first())
    }

    @Test
    fun repeated_open_settings_does_not_stack() = runTest {
        val nav = Navigator()
        nav.open(Route.Settings)
        nav.open(Route.Settings)
        assertTrue(nav.back())
        assertEquals(Route.Library, nav.current.first())
        assertFalse(nav.back())
    }
}
