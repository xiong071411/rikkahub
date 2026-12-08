package me.rerere.rikkahub.ui.pages.extensions.workspace

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalSession
import com.termux.view.TerminalView
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal const val TERMINAL_FONT_SIZE_MIN_SP = 8
internal const val TERMINAL_FONT_SIZE_MAX_SP = 28
internal const val TERMINAL_FONT_SIZE_DEFAULT_SP = 12

private const val TERMINAL_PREFS_NAME = "workspace_terminal_prefs"
private const val PREF_FONT_SIZE_SP = "font_size_sp"
private const val PREF_SCROLL_MODE = "scroll_mode"
private const val PREF_EXTRA_KEYS_EXPANDED = "extra_keys_expanded"

private const val MODIFIER_LONG_PRESS_MS = 420L
private const val KEY_REPEAT_INITIAL_DELAY_MS = 350L
private const val KEY_REPEAT_INTERVAL_MS = 65L

internal fun clampTerminalFontSize(sp: Int): Int =
    sp.coerceIn(TERMINAL_FONT_SIZE_MIN_SP, TERMINAL_FONT_SIZE_MAX_SP)

internal enum class TerminalScrollMode(val shortLabel: String) {
    /** 跟随终端 DECSET（修复 DECSET 1003 后 tmux mouse on 自动走 SGR 滚轮） */
    AUTO("自动"),

    /** 强制在备用屏/鼠标模式下将单指上下滑动转为 SGR 鼠标滚轮，绝不回退为上下方向键 */
    WHEEL("滚轮"),

    /** 在备用屏下将上下滑动转为上下方向键（适合不支持鼠标的老 TUI） */
    KEYS("方向"),
    ;

    fun next(): TerminalScrollMode = when (this) {
        AUTO -> WHEEL
        WHEEL -> KEYS
        KEYS -> AUTO
    }

    companion object {
        fun fromStored(value: String?): TerminalScrollMode =
            entries.firstOrNull { it.name == value } ?: AUTO
    }
}

internal data class TerminalUiPreferences(
    val fontSizeSp: Int = TERMINAL_FONT_SIZE_DEFAULT_SP,
    val scrollMode: TerminalScrollMode = TerminalScrollMode.AUTO,
    val extraKeysExpanded: Boolean = true,
)

internal class TerminalPreferencesStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(TERMINAL_PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): TerminalUiPreferences = TerminalUiPreferences(
        fontSizeSp = clampTerminalFontSize(prefs.getInt(PREF_FONT_SIZE_SP, TERMINAL_FONT_SIZE_DEFAULT_SP)),
        scrollMode = TerminalScrollMode.fromStored(prefs.getString(PREF_SCROLL_MODE, null)),
        extraKeysExpanded = prefs.getBoolean(PREF_EXTRA_KEYS_EXPANDED, true),
    )

    fun saveFontSizeSp(sp: Int) {
        prefs.edit().putInt(PREF_FONT_SIZE_SP, clampTerminalFontSize(sp)).apply()
    }

    fun saveScrollMode(mode: TerminalScrollMode) {
        prefs.edit().putString(PREF_SCROLL_MODE, mode.name).apply()
    }

    fun saveExtraKeysExpanded(expanded: Boolean) {
        prefs.edit().putBoolean(PREF_EXTRA_KEYS_EXPANDED, expanded).apply()
    }
}

internal enum class TerminalModifierKey {
    CTRL,
    ALT,
    SHIFT,
}

internal enum class TerminalModifierLatch {
    OFF,
    ARMED,
    LOCKED,
}

internal data class TerminalModifierSlot(
    val held: Boolean = false,
    val latch: TerminalModifierLatch = TerminalModifierLatch.OFF,
    val usedWhileHeld: Boolean = false,
) {
    val isActive: Boolean
        get() = held || latch != TerminalModifierLatch.OFF

    val isLocked: Boolean
        get() = latch == TerminalModifierLatch.LOCKED
}

/**
 * 终端修饰键状态机：
 * 1. 支持多点触控按住不放（held=true）与其他按键/修饰键/软键盘同时组合，松手即恢复；
 * 2. 支持单击粘滞一次（ARMED），下一次输入消费后自动弹起；
 * 3. 支持长按（未触发组合时）或再次单击锁定（LOCKED），连续输入组合键后再次点击解锁。
 */
internal data class TerminalModifierState(
    val ctrl: TerminalModifierSlot = TerminalModifierSlot(),
    val alt: TerminalModifierSlot = TerminalModifierSlot(),
    val shift: TerminalModifierSlot = TerminalModifierSlot(),
) {
    fun slot(key: TerminalModifierKey): TerminalModifierSlot = when (key) {
        TerminalModifierKey.CTRL -> ctrl
        TerminalModifierKey.ALT -> alt
        TerminalModifierKey.SHIFT -> shift
    }

    fun isActive(key: TerminalModifierKey): Boolean = slot(key).isActive

    fun hasAnyActive(): Boolean = ctrl.isActive || alt.isActive || shift.isActive

    fun hasOneShotToConsume(): Boolean =
        (!ctrl.held && ctrl.latch == TerminalModifierLatch.ARMED) ||
            (!alt.held && alt.latch == TerminalModifierLatch.ARMED) ||
            (!shift.held && shift.latch == TerminalModifierLatch.ARMED) ||
            ctrl.held || alt.held || shift.held

    fun toKeyHandlerModifiers(): Int {
        var mod = 0
        if (ctrl.isActive) mod = mod or KeyHandler.KEYMOD_CTRL
        if (alt.isActive) mod = mod or KeyHandler.KEYMOD_ALT
        if (shift.isActive) mod = mod or KeyHandler.KEYMOD_SHIFT
        return mod
    }

    fun onPressDown(key: TerminalModifierKey): TerminalModifierState = update(key) {
        it.copy(held = true, usedWhileHeld = false)
    }

    fun onRelease(key: TerminalModifierKey, isLongPress: Boolean): TerminalModifierState = update(key) { slot ->
        if (!slot.held) return@update slot
        if (slot.usedWhileHeld) {
            slot.copy(held = false, usedWhileHeld = false)
        } else if (isLongPress) {
            val nextLatch = if (slot.latch == TerminalModifierLatch.LOCKED) {
                TerminalModifierLatch.OFF
            } else {
                TerminalModifierLatch.LOCKED
            }
            slot.copy(held = false, latch = nextLatch, usedWhileHeld = false)
        } else {
            val nextLatch = when (slot.latch) {
                TerminalModifierLatch.OFF -> TerminalModifierLatch.ARMED
                TerminalModifierLatch.ARMED -> TerminalModifierLatch.LOCKED
                TerminalModifierLatch.LOCKED -> TerminalModifierLatch.OFF
            }
            slot.copy(held = false, latch = nextLatch, usedWhileHeld = false)
        }
    }

    fun onCancel(key: TerminalModifierKey): TerminalModifierState = update(key) {
        it.copy(held = false, usedWhileHeld = false)
    }

    /** 某次非修饰键输入消费当前修饰键状态：正按住的记为已组合，未按住的粘滞态自动弹起。 */
    fun onCombinationUsed(): TerminalModifierState = copy(
        ctrl = ctrl.consume(),
        alt = alt.consume(),
        shift = shift.consume(),
    )

    private fun TerminalModifierSlot.consume(): TerminalModifierSlot = when {
        held -> copy(usedWhileHeld = true)
        latch == TerminalModifierLatch.ARMED -> copy(latch = TerminalModifierLatch.OFF)
        else -> this
    }

    private fun update(
        key: TerminalModifierKey,
        transform: (TerminalModifierSlot) -> TerminalModifierSlot,
    ): TerminalModifierState = when (key) {
        TerminalModifierKey.CTRL -> copy(ctrl = transform(ctrl))
        TerminalModifierKey.ALT -> copy(alt = transform(alt))
        TerminalModifierKey.SHIFT -> copy(shift = transform(shift))
    }
}

internal fun shiftCharacter(ch: Char): Char = when (ch) {
    in 'a'..'z' -> ch.uppercaseChar()
    '`' -> '~'
    '1' -> '!'
    '2' -> '@'
    '3' -> '#'
    '4' -> '$'
    '5' -> '%'
    '6' -> '^'
    '7' -> '&'
    '8' -> '*'
    '9' -> '('
    '0' -> ')'
    '-' -> '_'
    '=' -> '+'
    '[' -> '{'
    ']' -> '}'
    '\\' -> '|'
    ';' -> ':'
    '\'' -> '"'
    ',' -> '<'
    '.' -> '>'
    '/' -> '?'
    else -> ch
}

internal sealed interface TerminalKeyAction {
    data class KeyCode(
        val keyCode: Int,
        val forcedModifiers: Int = 0,
    ) : TerminalKeyAction

    data class Text(val text: String) : TerminalKeyAction

    data class RawSequence(val sequence: String) : TerminalKeyAction
}

internal fun dispatchTerminalKeyAction(
    action: TerminalKeyAction,
    session: TerminalSession,
    terminalView: TerminalView?,
    modifiers: TerminalModifierState,
): Boolean {
    val emulator = session.emulator
    val cursorApp = emulator?.isCursorKeysApplicationMode() ?: false
    val keypadApp = emulator?.isKeypadApplicationMode() ?: false
    val activeKeyMod = modifiers.toKeyHandlerModifiers()

    when (action) {
        is TerminalKeyAction.KeyCode -> {
            val effectiveMod = activeKeyMod or action.forcedModifiers
            val code = KeyHandler.getCode(action.keyCode, effectiveMod, cursorApp, keypadApp)
            if (code != null) {
                session.writeUtf8(code)
            }
            return modifiers.hasOneShotToConsume()
        }

        is TerminalKeyAction.Text -> {
            if (action.text.length == 1 && modifiers.hasAnyActive()) {
                val rawChar = action.text[0]
                val shifted = if (modifiers.isActive(TerminalModifierKey.SHIFT)) shiftCharacter(rawChar) else rawChar
                val ctrlActive = modifiers.isActive(TerminalModifierKey.CTRL)
                val altActive = modifiers.isActive(TerminalModifierKey.ALT)
                if (terminalView != null) {
                    terminalView.inputCodePoint(shifted.code, ctrlActive, altActive)
                } else {
                    session.writeCodePoint(altActive, shifted.code)
                }
            } else {
                session.writeUtf8(action.text)
            }
            return modifiers.hasOneShotToConsume()
        }

        is TerminalKeyAction.RawSequence -> {
            session.writeUtf8(action.sequence)
            return modifiers.hasOneShotToConsume()
        }
    }
}

private fun TerminalSession.writeUtf8(text: String) {
    val bytes = text.toByteArray()
    write(bytes, 0, bytes.size)
}

/**
 * 为 TerminalView 挂载滚动模式触摸拦截器：
 * - AUTO：完全交由 TerminalView 原生处理（TerminalEmulator 已补齐 DECSET 1003，tmux mouse on 自动走滚轮）；
 * - WHEEL：在备用屏或鼠标模式下将单指纵向拖动转为可控步进的 SGR 鼠标滚轮，彻底避免误发上下方向键；
 * - KEYS：在备用屏下强制将单指纵向拖动转为上下方向键。
 */
@SuppressLint("ClickableViewAccessibility")
internal fun createTerminalScrollTouchListener(
    context: Context,
    scrollModeProvider: () -> TerminalScrollMode,
): View.OnTouchListener {
    val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    var activePointerId = MotionEvent.INVALID_POINTER_ID
    var downX = 0f
    var downY = 0f
    var lastY = 0f
    var remainderY = 0f
    var intercepting = false
    var anchorCol = 1
    var anchorRow = 1

    fun reset() {
        activePointerId = MotionEvent.INVALID_POINTER_ID
        remainderY = 0f
        intercepting = false
    }

    return View.OnTouchListener { view, event ->
        val terminalView = view as? TerminalView ?: return@OnTouchListener false
        val mode = scrollModeProvider()
        if (mode == TerminalScrollMode.AUTO) {
            reset()
            return@OnTouchListener false
        }
        val emulator = terminalView.mEmulator ?: return@OnTouchListener false
        if (terminalView.isSelectingText) {
            reset()
            return@OnTouchListener false
        }
        val shouldHandleVerticalScroll = when (mode) {
            TerminalScrollMode.WHEEL -> emulator.isAlternateBufferActive || emulator.isMouseTrackingActive
            TerminalScrollMode.KEYS -> emulator.isAlternateBufferActive || emulator.isMouseTrackingActive
            TerminalScrollMode.AUTO -> false
        }
        if (!shouldHandleVerticalScroll) {
            reset()
            return@OnTouchListener false
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                lastY = event.y
                remainderY = 0f
                intercepting = false
                val colAndRow = terminalView.getColumnAndRow(event, false)
                anchorCol = colAndRow[0] + 1
                anchorRow = colAndRow[1] + 1
                false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // 双指缩放立即放行给 TerminalView
                reset()
                false
            }

            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount > 1 || activePointerId == MotionEvent.INVALID_POINTER_ID) {
                    reset()
                    return@OnTouchListener false
                }
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) {
                    reset()
                    return@OnTouchListener false
                }
                val currX = event.getX(idx)
                val currY = event.getY(idx)
                if (!intercepting) {
                    val totalDx = abs(currX - downX)
                    val totalDy = abs(currY - downY)
                    if (totalDy > touchSlop && totalDy > totalDx * 1.2f) {
                        intercepting = true
                        lastY = currY
                        remainderY = 0f
                        // 取消 TerminalView 内部手势识别，防止松手时触发点击、长按选字或惯性 fling
                        val cancelEvent = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        terminalView.onTouchEvent(cancelEvent)
                        cancelEvent.recycle()
                    } else {
                        return@OnTouchListener false
                    }
                }

                val stepPx = (terminalView.height.toFloat() / emulator.mRows.coerceAtLeast(1) * 1.25f)
                    .coerceAtLeast(24f)
                val deltaY = currY - lastY
                lastY = currY
                remainderY += deltaY
                val steps = (remainderY / stepPx).toInt()
                if (steps != 0) {
                    remainderY -= steps * stepPx
                    // 手指向下拉（deltaY > 0）对应向上翻历史（WheelUp / UP）
                    val scrollUp = steps > 0
                    val count = abs(steps).coerceAtMost(8)
                    repeat(count) {
                        when (mode) {
                            TerminalScrollMode.WHEEL -> emulator.sendSgrMouseWheel(scrollUp, anchorCol, anchorRow)
                            TerminalScrollMode.KEYS -> terminalView.handleKeyCode(
                                if (scrollUp) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN,
                                0,
                            )
                            TerminalScrollMode.AUTO -> Unit
                        }
                    }
                }
                true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasIntercepting = intercepting
                reset()
                wasIntercepting
            }

            else -> false
        }
    }
}

private enum class ExtraKeysPage(val label: String) {
    MAIN("常用"),
    SYMBOLS("符号"),
    FUNCTION("F键"),
}

private sealed interface ExtraKeySpec {
    data class ModifierKey(
        val label: String,
        val modifier: TerminalModifierKey,
    ) : ExtraKeySpec

    data class ActionKey(
        val label: String,
        val action: TerminalKeyAction,
        val swipeUpLabel: String? = null,
        val swipeUpAction: TerminalKeyAction? = null,
        val repeatable: Boolean = false,
    ) : ExtraKeySpec
}

private val MAIN_ROW_1: List<ExtraKeySpec> = listOf(
    ExtraKeySpec.ActionKey(
        label = "ESC",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_ESCAPE),
        swipeUpLabel = "C-c",
        swipeUpAction = TerminalKeyAction.RawSequence("\u0003"),
    ),
    ExtraKeySpec.ActionKey(
        label = "TAB",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_TAB),
        swipeUpLabel = "S-TAB",
        swipeUpAction = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_TAB, KeyHandler.KEYMOD_SHIFT),
    ),
    ExtraKeySpec.ModifierKey("CTRL", TerminalModifierKey.CTRL),
    ExtraKeySpec.ModifierKey("ALT", TerminalModifierKey.ALT),
    ExtraKeySpec.ModifierKey("SHIFT", TerminalModifierKey.SHIFT),
    ExtraKeySpec.ActionKey(
        label = "PGUP",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_PAGE_UP),
        swipeUpLabel = "HOME",
        swipeUpAction = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_MOVE_HOME),
        repeatable = true,
    ),
    ExtraKeySpec.ActionKey(
        label = "PGDN",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_PAGE_DOWN),
        swipeUpLabel = "END",
        swipeUpAction = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_MOVE_END),
        repeatable = true,
    ),
)

private val MAIN_ROW_2: List<ExtraKeySpec> = listOf(
    ExtraKeySpec.ActionKey(
        label = "/",
        action = TerminalKeyAction.Text("/"),
        swipeUpLabel = "\\",
        swipeUpAction = TerminalKeyAction.Text("\\"),
    ),
    ExtraKeySpec.ActionKey(
        label = "-",
        action = TerminalKeyAction.Text("-"),
        swipeUpLabel = "_",
        swipeUpAction = TerminalKeyAction.Text("_"),
    ),
    ExtraKeySpec.ActionKey(
        label = "←",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_DPAD_LEFT),
        repeatable = true,
    ),
    ExtraKeySpec.ActionKey(
        label = "↓",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_DPAD_DOWN),
        repeatable = true,
    ),
    ExtraKeySpec.ActionKey(
        label = "↑",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_DPAD_UP),
        repeatable = true,
    ),
    ExtraKeySpec.ActionKey(
        label = "→",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_DPAD_RIGHT),
        repeatable = true,
    ),
    ExtraKeySpec.ActionKey(
        label = "↵",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_ENTER),
        swipeUpLabel = "A-↵",
        swipeUpAction = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_ENTER, KeyHandler.KEYMOD_ALT),
    ),
)

private val SYMBOLS_ROW_1: List<ExtraKeySpec> = listOf(
    ExtraKeySpec.ActionKey("|", TerminalKeyAction.Text("|"), "&", TerminalKeyAction.Text("&")),
    ExtraKeySpec.ActionKey("~", TerminalKeyAction.Text("~"), "`", TerminalKeyAction.Text("`")),
    ExtraKeySpec.ActionKey(":", TerminalKeyAction.Text(":"), ";", TerminalKeyAction.Text(";")),
    ExtraKeySpec.ActionKey("$", TerminalKeyAction.Text("$"), "#", TerminalKeyAction.Text("#")),
    ExtraKeySpec.ActionKey("\"", TerminalKeyAction.Text("\""), "'", TerminalKeyAction.Text("'")),
    ExtraKeySpec.ActionKey("=", TerminalKeyAction.Text("="), "+", TerminalKeyAction.Text("+")),
    ExtraKeySpec.ActionKey(
        label = "⌫",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_DEL),
        swipeUpLabel = "DEL",
        swipeUpAction = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_FORWARD_DEL),
        repeatable = true,
    ),
)

private val SYMBOLS_ROW_2: List<ExtraKeySpec> = listOf(
    ExtraKeySpec.ActionKey("(", TerminalKeyAction.Text("("), ")", TerminalKeyAction.Text(")")),
    ExtraKeySpec.ActionKey("[", TerminalKeyAction.Text("["), "]", TerminalKeyAction.Text("]")),
    ExtraKeySpec.ActionKey("{", TerminalKeyAction.Text("{"), "}", TerminalKeyAction.Text("}")),
    ExtraKeySpec.ActionKey("<", TerminalKeyAction.Text("<"), ">", TerminalKeyAction.Text(">")),
    ExtraKeySpec.ActionKey("*", TerminalKeyAction.Text("*"), "?", TerminalKeyAction.Text("?")),
    ExtraKeySpec.ActionKey(
        label = "HOME",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_MOVE_HOME),
        swipeUpLabel = "INS",
        swipeUpAction = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_INSERT),
    ),
    ExtraKeySpec.ActionKey(
        label = "END",
        action = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_MOVE_END),
        swipeUpLabel = "DEL",
        swipeUpAction = TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_FORWARD_DEL),
    ),
)

private val FUNCTION_ROW_1: List<ExtraKeySpec> = listOf(
    ExtraKeySpec.ActionKey("F1", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F1)),
    ExtraKeySpec.ActionKey("F2", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F2)),
    ExtraKeySpec.ActionKey("F3", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F3)),
    ExtraKeySpec.ActionKey("F4", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F4)),
    ExtraKeySpec.ActionKey("F5", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F5)),
    ExtraKeySpec.ActionKey("F6", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F6)),
    ExtraKeySpec.ActionKey(
        label = "C-b",
        action = TerminalKeyAction.RawSequence("\u0002"),
        swipeUpLabel = "翻页",
        swipeUpAction = TerminalKeyAction.RawSequence("\u0002["),
    ),
)

private val FUNCTION_ROW_2: List<ExtraKeySpec> = listOf(
    ExtraKeySpec.ActionKey("F7", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F7)),
    ExtraKeySpec.ActionKey("F8", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F8)),
    ExtraKeySpec.ActionKey("F9", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F9)),
    ExtraKeySpec.ActionKey("F10", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F10)),
    ExtraKeySpec.ActionKey("F11", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F11)),
    ExtraKeySpec.ActionKey("F12", TerminalKeyAction.KeyCode(KeyEvent.KEYCODE_F12)),
    ExtraKeySpec.ActionKey(
        label = "C-c",
        action = TerminalKeyAction.RawSequence("\u0003"),
        swipeUpLabel = "C-d",
        swipeUpAction = TerminalKeyAction.RawSequence("\u0004"),
    ),
)

@Composable
internal fun TerminalExtraKeysPanel(
    modifierState: TerminalModifierState,
    fontSizeSp: Int,
    scrollMode: TerminalScrollMode,
    expanded: Boolean,
    onModifierPress: (TerminalModifierKey) -> Unit,
    onModifierRelease: (TerminalModifierKey, Boolean) -> Unit,
    onModifierCancel: (TerminalModifierKey) -> Unit,
    onActionKey: (TerminalKeyAction) -> Unit,
    onPaste: () -> Unit,
    onDecreaseFont: () -> Unit,
    onIncreaseFont: () -> Unit,
    onOpenFontDialog: () -> Unit,
    onCycleScrollMode: () -> Unit,
    onToggleExpanded: () -> Unit,
) {
    var currentPage by remember { mutableStateOf(ExtraKeysPage.MAIN) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (expanded) {
                ExtraKeysPage.entries.forEach { page ->
                    ToolbarChip(
                        label = page.label,
                        selected = currentPage == page,
                        onClick = { currentPage = page },
                    )
                }
                Spacer(Modifier.width(2.dp))
            }
            ToolbarChip(
                label = "滑:${scrollMode.shortLabel}",
                selected = scrollMode != TerminalScrollMode.AUTO,
                onClick = onCycleScrollMode,
            )
            ToolbarChip(
                label = "A-",
                enabled = fontSizeSp > TERMINAL_FONT_SIZE_MIN_SP,
                onClick = onDecreaseFont,
            )
            ToolbarChip(
                label = "${fontSizeSp}sp",
                onClick = onOpenFontDialog,
            )
            ToolbarChip(
                label = "A+",
                enabled = fontSizeSp < TERMINAL_FONT_SIZE_MAX_SP,
                onClick = onIncreaseFont,
            )
            ToolbarChip(
                label = "粘贴",
                onClick = onPaste,
            )
            ToolbarChip(
                label = if (expanded) "收起" else "按键",
                selected = !expanded,
                onClick = onToggleExpanded,
            )
        }

        if (expanded) {
            val (row1, row2) = when (currentPage) {
                ExtraKeysPage.MAIN -> MAIN_ROW_1 to MAIN_ROW_2
                ExtraKeysPage.SYMBOLS -> SYMBOLS_ROW_1 to SYMBOLS_ROW_2
                ExtraKeysPage.FUNCTION -> FUNCTION_ROW_1 to FUNCTION_ROW_2
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 6.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                ExtraKeysGridRow(
                    specs = row1,
                    modifierState = modifierState,
                    onModifierPress = onModifierPress,
                    onModifierRelease = onModifierRelease,
                    onModifierCancel = onModifierCancel,
                    onActionKey = onActionKey,
                )
                ExtraKeysGridRow(
                    specs = row2,
                    modifierState = modifierState,
                    onModifierPress = onModifierPress,
                    onModifierRelease = onModifierRelease,
                    onModifierCancel = onModifierCancel,
                    onActionKey = onActionKey,
                )
            }
        }
    }
}

@Composable
private fun ExtraKeysGridRow(
    specs: List<ExtraKeySpec>,
    modifierState: TerminalModifierState,
    onModifierPress: (TerminalModifierKey) -> Unit,
    onModifierRelease: (TerminalModifierKey, Boolean) -> Unit,
    onModifierCancel: (TerminalModifierKey) -> Unit,
    onActionKey: (TerminalKeyAction) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        specs.forEach { spec ->
            when (spec) {
                is ExtraKeySpec.ModifierKey -> TerminalModifierKeyButton(
                    label = spec.label,
                    slot = modifierState.slot(spec.modifier),
                    modifier = Modifier.weight(1f),
                    onPress = { onModifierPress(spec.modifier) },
                    onRelease = { isLongPress -> onModifierRelease(spec.modifier, isLongPress) },
                    onCancel = { onModifierCancel(spec.modifier) },
                )

                is ExtraKeySpec.ActionKey -> TerminalActionKeyButton(
                    spec = spec,
                    modifier = Modifier.weight(1f),
                    onTrigger = onActionKey,
                )
            }
        }
    }
}

@Composable
private fun ToolbarChip(
    label: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val bgColor = when {
        selected -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    }
    val textColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
        selected -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    }
    Text(
        text = label,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelSmall,
        color = textColor,
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
private fun TerminalModifierKeyButton(
    label: String,
    slot: TerminalModifierSlot,
    modifier: Modifier = Modifier,
    onPress: () -> Unit,
    onRelease: (Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val currentOnPress by rememberUpdatedState(onPress)
    val currentOnRelease by rememberUpdatedState(onRelease)
    val currentOnCancel by rememberUpdatedState(onCancel)

    val containerColor = when {
        slot.isLocked -> MaterialTheme.colorScheme.tertiary
        slot.isActive -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    }
    val contentColor = when {
        slot.isLocked -> MaterialTheme.colorScheme.onTertiary
        slot.isActive -> MaterialTheme.colorScheme.onPrimary
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f)
    }

    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(containerColor)
            .then(
                if (slot.isLocked) {
                    Modifier.border(
                        width = 1.5.dp,
                        color = MaterialTheme.colorScheme.onTertiary.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(8.dp),
                    )
                } else {
                    Modifier
                },
            )
            .pointerInput(label) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    val downTime = SystemClock.uptimeMillis()
                    currentOnPress()
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    var cancelled = false
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Cancel) {
                            cancelled = true
                            break
                        }
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) {
                            cancelled = change.isConsumed
                            break
                        }
                    }
                    if (cancelled) {
                        currentOnCancel()
                    } else {
                        val elapsed = SystemClock.uptimeMillis() - downTime
                        val isLongPress = elapsed >= MODIFIER_LONG_PRESS_MS
                        if (isLongPress) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                        currentOnRelease(isLongPress)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (slot.isActive) FontWeight.Bold else FontWeight.Medium,
            ),
            color = contentColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
        if (slot.isLocked) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 3.dp)
                    .width(14.dp)
                    .height(2.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(contentColor),
            )
        }
    }
}

@Composable
private fun TerminalActionKeyButton(
    spec: ExtraKeySpec.ActionKey,
    modifier: Modifier = Modifier,
    onTrigger: (TerminalKeyAction) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val currentOnTrigger by rememberUpdatedState(onTrigger)
    val swipeThresholdPx = with(LocalDensity.current) { 18.dp.toPx() }
    var isPressed by remember { mutableStateOf(false) }
    var isSwipedUp by remember { mutableStateOf(false) }

    val containerColor = when {
        isSwipedUp -> MaterialTheme.colorScheme.secondaryContainer
        isPressed -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f)
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
    }
    val contentColor = if (isSwipedUp) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.92f)
    }

    Box(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(containerColor)
            .pointerInput(spec) {
                coroutineScope {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val pointerId = down.id
                        val startY = down.position.y
                        isPressed = true
                        isSwipedUp = false

                        var repeated = false
                        var swipedUpLocal = false
                        var cancelled = false
                        val repeatJob: Job? = if (spec.repeatable) {
                            launch {
                                // 无副键的连发键（如方向键）按下立刻响应，有副键的等确认不是上滑再连发
                                if (spec.swipeUpAction == null) {
                                    currentOnTrigger(spec.action)
                                    repeated = true
                                }
                                delay(KEY_REPEAT_INITIAL_DELAY_MS)
                                while (isActive && !swipedUpLocal) {
                                    repeated = true
                                    currentOnTrigger(spec.action)
                                    delay(KEY_REPEAT_INTERVAL_MS)
                                }
                            }
                        } else {
                            null
                        }

                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.type == PointerEventType.Cancel) {
                                    cancelled = true
                                    break
                                }
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                if (!change.pressed) {
                                    cancelled = change.isConsumed
                                    break
                                }
                                if (spec.swipeUpAction != null) {
                                    val nowSwiped = (startY - change.position.y) >= swipeThresholdPx
                                    if (nowSwiped != swipedUpLocal) {
                                        swipedUpLocal = nowSwiped
                                        isSwipedUp = nowSwiped
                                        if (nowSwiped) {
                                            repeatJob?.cancel()
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    }
                                }
                            }
                        } finally {
                            repeatJob?.cancel()
                            isPressed = false
                            isSwipedUp = false
                        }

                        if (!cancelled) {
                            if (swipedUpLocal && spec.swipeUpAction != null) {
                                currentOnTrigger(spec.swipeUpAction)
                            } else if (!repeated) {
                                currentOnTrigger(spec.action)
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (spec.swipeUpLabel != null && !isSwipedUp) {
            Text(
                text = spec.swipeUpLabel,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 1.dp, end = 3.dp),
                fontSize = 8.sp,
                lineHeight = 9.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                maxLines = 1,
                softWrap = false,
            )
        }
        Text(
            text = if (isSwipedUp && spec.swipeUpLabel != null) spec.swipeUpLabel else spec.label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = contentColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
        )
    }
}

@Composable
internal fun TerminalFontSizeDialog(
    fontSizeSp: Int,
    onFontSizeChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("终端字体大小") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "当前字号：${fontSizeSp} sp（也支持在终端画面双指捏合缩放）",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Slider(
                    value = fontSizeSp.toFloat(),
                    onValueChange = { onFontSizeChange(clampTerminalFontSize(it.roundToInt())) },
                    valueRange = TERMINAL_FONT_SIZE_MIN_SP.toFloat()..TERMINAL_FONT_SIZE_MAX_SP.toFloat(),
                    steps = TERMINAL_FONT_SIZE_MAX_SP - TERMINAL_FONT_SIZE_MIN_SP - 1,
                )
                Text(
                    text = "root@server:~$ tmux attach",
                    fontSize = fontSizeSp.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = { onFontSizeChange(TERMINAL_FONT_SIZE_DEFAULT_SP) }) {
                Text("重置默认")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完成")
            }
        },
    )
}
