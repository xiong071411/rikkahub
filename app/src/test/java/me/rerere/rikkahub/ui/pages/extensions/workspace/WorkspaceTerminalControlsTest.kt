package me.rerere.rikkahub.ui.pages.extensions.workspace

import android.view.KeyEvent
import com.termux.terminal.KeyHandler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceTerminalControlsTest {
    @Test
    fun `supports holding shift and alt together for chord combinations`() {
        var state = TerminalModifierState()
        state = state.onPressDown(TerminalModifierKey.SHIFT)
        state = state.onPressDown(TerminalModifierKey.ALT)

        assertTrue(state.isActive(TerminalModifierKey.SHIFT))
        assertTrue(state.isActive(TerminalModifierKey.ALT))
        assertEquals(
            KeyHandler.KEYMOD_SHIFT or KeyHandler.KEYMOD_ALT,
            state.toKeyHandlerModifiers(),
        )
        assertEquals(
            "\u001B[1;4A",
            KeyHandler.getCode(KeyEvent.KEYCODE_DPAD_UP, state.toKeyHandlerModifiers(), false, false),
        )
        assertEquals(
            "\u001B[5;4~",
            KeyHandler.getCode(KeyEvent.KEYCODE_PAGE_UP, state.toKeyHandlerModifiers(), false, false),
        )

        // 组合触发后按住期间仍保持激活，可连续按多个组合键；松手后干净复位不误锁
        state = state.onCombinationUsed()
        assertTrue(state.isActive(TerminalModifierKey.SHIFT))
        assertTrue(state.isActive(TerminalModifierKey.ALT))

        state = state.onRelease(TerminalModifierKey.ALT, isLongPress = false)
        state = state.onRelease(TerminalModifierKey.SHIFT, isLongPress = true)
        assertFalse(state.isActive(TerminalModifierKey.SHIFT))
        assertFalse(state.isActive(TerminalModifierKey.ALT))
    }

    @Test
    fun `one-shot modifier resets after use while long-press locked stays active`() {
        var state = TerminalModifierState()
        // 单击 SHIFT -> ARMED（单次粘滞）
        state = state.onPressDown(TerminalModifierKey.SHIFT)
        state = state.onRelease(TerminalModifierKey.SHIFT, isLongPress = false)
        assertTrue(state.isActive(TerminalModifierKey.SHIFT))
        assertFalse(state.slot(TerminalModifierKey.SHIFT).isLocked)

        // 消费一次后自动弹起
        state = state.onCombinationUsed()
        assertFalse(state.isActive(TerminalModifierKey.SHIFT))

        // 长按 SHIFT（未触发组合）-> LOCKED
        state = state.onPressDown(TerminalModifierKey.SHIFT)
        state = state.onRelease(TerminalModifierKey.SHIFT, isLongPress = true)
        assertTrue(state.isActive(TerminalModifierKey.SHIFT))
        assertTrue(state.slot(TerminalModifierKey.SHIFT).isLocked)

        // 消费后仍保持锁定
        state = state.onCombinationUsed()
        assertTrue(state.isActive(TerminalModifierKey.SHIFT))
        assertTrue(state.slot(TerminalModifierKey.SHIFT).isLocked)

        // 再次点击解锁
        state = state.onPressDown(TerminalModifierKey.SHIFT)
        state = state.onRelease(TerminalModifierKey.SHIFT, isLongPress = false)
        assertFalse(state.isActive(TerminalModifierKey.SHIFT))
    }

    @Test
    fun `clamps terminal font size and maps shifted symbols`() {
        assertEquals(TERMINAL_FONT_SIZE_MIN_SP, clampTerminalFontSize(2))
        assertEquals(TERMINAL_FONT_SIZE_MAX_SP, clampTerminalFontSize(40))
        assertEquals(15, clampTerminalFontSize(15))

        assertEquals('?', shiftCharacter('/'))
        assertEquals('_', shiftCharacter('-'))
        assertEquals('A', shiftCharacter('a'))
        assertEquals('|', shiftCharacter('\\'))
    }

    @Test
    fun `scroll mode cycles and falls back safely on unknown value`() {
        assertEquals(TerminalScrollMode.WHEEL, TerminalScrollMode.AUTO.next())
        assertEquals(TerminalScrollMode.KEYS, TerminalScrollMode.WHEEL.next())
        assertEquals(TerminalScrollMode.AUTO, TerminalScrollMode.KEYS.next())
        assertEquals(TerminalScrollMode.AUTO, TerminalScrollMode.fromStored("UNKNOWN"))
    }

    @Test
    fun `main extra keys keep inverted-T arrow cluster aligned across two 7-key rows`() {
        assertEquals(7, MAIN_ROW_1.size)
        assertEquals(7, MAIN_ROW_2.size)
        assertEquals(listOf("PGUP", "↑", "PGDN"), MAIN_ROW_1.subList(4, 7).map { it.label })
        assertEquals(listOf("←", "↓", "→"), MAIN_ROW_2.subList(4, 7).map { it.label })
        assertEquals(listOf("ESC", "CTRL", "ALT", "SHIFT"), MAIN_ROW_1.subList(0, 4).map { it.label })
    }

    @Test
    fun `single tap toggles extra keys only when IME is visible`() {
        assertEquals(TerminalSingleTapOutcome.TOGGLE_EXTRA_KEYS, resolveTerminalSingleTapOutcome(imeVisible = true))
        assertEquals(TerminalSingleTapOutcome.SHOW_KEYBOARD, resolveTerminalSingleTapOutcome(imeVisible = false))
    }

    @Test
    fun `formats cross-workspace terminal tab labels clearly`() {
        assertEquals(
            "阿里云",
            formatWorkspaceTerminalTabLabel("阿里云", tabNumber = 1, sessionTitle = null, sameWorkspaceTabCount = 1),
        )
        assertEquals(
            "阿里云 #2",
            formatWorkspaceTerminalTabLabel("阿里云", tabNumber = 2, sessionTitle = null, sameWorkspaceTabCount = 2),
        )
        assertEquals(
            "阿里云 · root@ecs:~",
            formatWorkspaceTerminalTabLabel("阿里云", tabNumber = 1, sessionTitle = "root@ecs:~", sameWorkspaceTabCount = 1),
        )
        assertEquals(
            "阿里云 #2",
            formatWorkspaceTerminalTabLabel("阿里云", tabNumber = 2, sessionTitle = "阿里云", sameWorkspaceTabCount = 2),
        )
        assertEquals(
            "终端",
            formatWorkspaceTerminalTabLabel("  ", tabNumber = 1, sessionTitle = null, sameWorkspaceTabCount = 1),
        )
    }
}
