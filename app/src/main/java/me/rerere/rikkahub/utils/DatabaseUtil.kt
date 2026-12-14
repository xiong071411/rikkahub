package me.rerere.rikkahub.utils

import android.database.CursorWindow
import android.os.Process
import android.util.Log
import java.lang.reflect.Modifier

private const val TAG = "DatabaseUtil"

private const val CURSOR_WINDOW_SIZE_64BIT = 32 * 1024 * 1024
private const val CURSOR_WINDOW_SIZE_32BIT = 4 * 1024 * 1024

object DatabaseUtil {
    /**
     * 按进程位数自适应设置 CursorWindow 大小：
     * - 64 位设备保持 32MB，避免超大单条对话行触碰旧 2MB 上限；
     * - 32 位设备（如 32 位 ARM 手表）收缩至 4MB，防止多查询并发时单次 32MB mmap 耗尽 32 位连续虚拟地址空间引发 CursorWindowAllocationException。
     */
    fun configureCursorWindowForProcess() {
        val targetSize = if (Process.is64Bit()) CURSOR_WINDOW_SIZE_64BIT else CURSOR_WINDOW_SIZE_32BIT
        setCursorWindowSize(targetSize)
    }

    fun setCursorWindowSize(size: Int) {
        runCatching {
            val field = CursorWindow::class.java.getDeclaredField("sCursorWindowSize")
            field.isAccessible = true
            val oldValue = field.get(null) as Int
            field.set(null, size)
            Log.i(TAG, "setCursorWindowSize(android): $oldValue -> $size")
        }.onFailure {
            Log.w(TAG, "setCursorWindowSize(android) skipped: ${it.message}")
        }

        // 同时尝试调整 requery CursorWindow 的默认窗口大小，尽量降低 32 位手表每次 SQLiteCursor 的原生窗口开销
        runCatching {
            val clazz = io.requery.android.database.CursorWindow::class.java
            for (field in clazz.declaredFields) {
                if (!Modifier.isStatic(field.modifiers)) continue
                if (field.type != Int::class.javaPrimitiveType) continue
                val name = field.name.lowercase()
                if ("window" in name && "size" in name) {
                    field.isAccessible = true
                    val oldValue = field.getInt(null)
                    if (oldValue > size) {
                        field.setInt(null, size)
                        Log.i(TAG, "setCursorWindowSize(requery.${field.name}): $oldValue -> $size")
                    }
                }
            }
        }.onFailure {
            Log.w(TAG, "setCursorWindowSize(requery) skipped: ${it.message}")
        }
    }
}
