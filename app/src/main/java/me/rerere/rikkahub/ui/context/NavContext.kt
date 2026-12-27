package me.rerere.rikkahub.ui.context

import androidx.compose.runtime.compositionLocalOf
import androidx.navigation3.runtime.NavKey
import me.rerere.rikkahub.Screen
import kotlin.uuid.Uuid

class Navigator(
    private val backStack: MutableList<NavKey>,
    private val onBeforePop: () -> Unit = {},
) {
    fun navigate(screen: Screen, builder: NavigateOptionsBuilder.() -> Unit = {}) {
        val options = NavigateOptionsBuilder().apply(builder)

        options.popUpToScreen?.let { target ->
            val targetIndex = backStack.indexOfLast { it == target }
            if (targetIndex != -1) {
                val removeFromIndex = if (options.popUpToInclusive) targetIndex else targetIndex + 1
                repeat(backStack.size - removeFromIndex) {
                    backStack.removeLastOrNull()
                }
            }
        }

        if (options.launchSingleTop && backStack.lastOrNull() == screen) {
            return
        }

        backStack.add(screen)
    }

    fun clearAndNavigate(screen: Screen) {
        backStack.clear()
        backStack.add(screen)
    }

    /** IM 模式下 [Screen.Home] 固定在栈底，聊天页压在它上面；经典模式下聊天页本身就是栈底 */
    val isImMode: Boolean get() = backStack.firstOrNull() == Screen.Home

    /** 栈顶的聊天页；IM 模式宽屏时首页用它高亮右侧正在显示的会话 */
    val currentChat: Screen.Chat? get() = backStack.lastOrNull() as? Screen.Chat

    /** 打开聊天页：经典模式清空整个栈，IM 模式只保留栈底的 Home */
    fun navigateToChat(screen: Screen.Chat) {
        if (!isImMode) {
            clearAndNavigate(screen)
            return
        }
        // 不 clear 再加回 Home，避免 Home 的 entry 被当成出栈而丢掉状态
        while (backStack.size > 1) backStack.removeLastOrNull()
        backStack.add(screen)
    }

    /** 设置里切换 IM 模式时直接改栈底，不用重启 */
    fun applyImMode(enabled: Boolean) {
        if (enabled == isImMode) return
        if (enabled) {
            backStack.add(0, Screen.Home)
        } else {
            backStack.removeAt(0)
            if (backStack.firstOrNull() !is Screen.Chat) {
                backStack.add(0, Screen.Chat(id = Uuid.random().toString()))
            }
        }
    }

    fun popBackStack() {
        if (backStack.size <= 1) return
        onBeforePop()
        backStack.removeLastOrNull()
    }

    /** 替换栈顶页面，避免从对话退回上级资料菜单时堆积多余返回栈帧。 */
    fun replaceTop(screen: Screen) {
        if (backStack.isNotEmpty()) {
            backStack[backStack.lastIndex] = screen
        } else {
            backStack.add(screen)
        }
    }

    /** 判断当前页面前一个栈帧是否属于资料中心（决定返回键是正常出栈还是按上级节点替换）。 */
    fun hasPreviousStudyScreen(): Boolean {
        val prev = backStack.getOrNull(backStack.lastIndex - 1) ?: return false
        return prev is Screen.StudyDetail || prev is Screen.StudyHub
    }

    /** 判断返回栈中是否存在聊天页，用于展示「返回对话」快捷入口。 */
    fun hasChatInBackStack(): Boolean = backStack.any { it is Screen.Chat }

    /** 弹出栈顶直到回到最近的聊天页；栈中无聊天页时返回 false。 */
    fun popToChat(): Boolean {
        val targetIndex = backStack.indexOfLast { it is Screen.Chat }
        if (targetIndex == -1) return false
        while (backStack.size - 1 > targetIndex) {
            backStack.removeLastOrNull()
        }
        return true
    }
}

class NavigateOptionsBuilder {
    internal var popUpToScreen: Screen? = null
    internal var popUpToInclusive: Boolean = false
    var launchSingleTop: Boolean = false

    fun popUpTo(screen: Screen, builder: PopUpToBuilder.() -> Unit = {}) {
        val options = PopUpToBuilder().apply(builder)
        popUpToScreen = screen
        popUpToInclusive = options.inclusive
    }
}

class PopUpToBuilder {
    var inclusive: Boolean = false
}

val LocalNavController = compositionLocalOf<Navigator> {
    error("No Navigator provided")
}
