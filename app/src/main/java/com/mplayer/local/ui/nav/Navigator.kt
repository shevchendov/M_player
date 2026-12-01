package com.mplayer.local.ui.nav

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 路由目标(全 app 共享;页面级导航)。 */
sealed interface Route {
    data object Library : Route
    data object NowPlaying : Route
    data object QueueEditor : Route
    data object Settings : Route
    data class PlaylistDetail(val playlistId: Long) : Route
}

/** 轻量路由(M2;spec §9 裁量:简单状态路由,不引 Navigation 依赖)。
 *  继承 ViewModel:Activity 重建(旋转/深浅色)后路由栈不丢(终审 I2)。 */
class Navigator(initial: Route = Route.Library) : ViewModel() {
    private val stack = ArrayDeque<Route>().apply { addLast(initial) }

    private val _current = MutableStateFlow(initial)
    val current: StateFlow<Route> = _current.asStateFlow()

    /** 栈中还有可弹层级(供 BackHandler 决定是否拦截系统返回)。 */
    val canGoBack: Boolean
        get() = stack.size > 1

    /** 打开新页面;栈顶与目标相同(含 PlaylistDetail 同 id)时不重复压栈。 */
    fun open(route: Route) {
        if (stack.lastOrNull() == route) return
        stack.addLast(route)
        _current.value = route
    }

    /** 弹栈;栈底(不可再退)返回 false,由调用方走系统返回。 */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeLast()
        _current.value = stack.last()
        return true
    }
}
