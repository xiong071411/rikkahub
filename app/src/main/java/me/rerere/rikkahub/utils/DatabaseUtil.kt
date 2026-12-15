package me.rerere.rikkahub.utils

import android.database.CursorWindow
import android.os.Process
import android.util.Log

private const val TAG = "DatabaseUtil"

private const val CURSOR_WINDOW_SIZE_64BIT = 16 * 1024 * 1024
private const val CURSOR_WINDOW_SIZE_32BIT = 4 * 1024 * 1024

object DatabaseUtil {
    /**
     * 按进程位数自适应设置系统框架 CursorWindow 大小：
     * - 64 位设备设为 16MB；
     * - 32 位设备（如 32 位 ARM 手表）收缩至 4MB，防止系统 SQLite 路径单次超大 mmap 引发 OOM。
     * 注：主库使用的 io.requery.android.database 在 AbstractWindowedCursor 中硬编码了 32MB，
     * 已通过 [me.rerere.rikkahub.data.db.SQLiteConfiguration] 自定义 CursorFactory 彻底接管并按查询分档缩放。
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
    }
}
