package me.rerere.rikkahub.data.db

import android.content.Context
import android.database.Cursor
import android.os.Process
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import io.requery.android.database.CursorWindow
import io.requery.android.database.CursorWindowAllocationException
import io.requery.android.database.DatabaseErrorHandler
import io.requery.android.database.sqlite.SQLiteCursor
import io.requery.android.database.sqlite.SQLiteCursorDriver
import io.requery.android.database.sqlite.SQLiteCustomExtension
import io.requery.android.database.sqlite.SQLiteDatabase
import io.requery.android.database.sqlite.SQLiteDatabaseConfiguration
import io.requery.android.database.sqlite.SQLiteOpenHelper
import io.requery.android.database.sqlite.SQLiteQuery
import java.io.File

private const val TAG = "SQLiteConfiguration"

/**
 * 按进程位数与查询特征计算 Requery CursorWindow 初始大小：
 * - 上游 rikkahub/sqlite-android 在 AbstractWindowedCursor.clearOrCreateWindow 中硬编码了 32MB 窗口
 *   （C++ 层直接 malloc(32MB)），导致 32 位手表每次 SELECT COUNT(*) 也触发 32MB 连续虚拟内存分配，
 *   并发查询或地址空间碎片化时必然抛出 CursorWindowAllocationException 并拖慢主线程/IO。
 * - 通过自定义 CursorFactory 覆写 clearOrCreateWindow，彻底绕过硬编码 32MB，并在极端碎片化时逐级降级重试。
 */
internal object AdaptiveCursorWindowSizing {
    const val WINDOW_32BIT_LIGHTWEIGHT_BYTES = 512 * 1024
    const val WINDOW_32BIT_PAYLOAD_BYTES = 4 * 1024 * 1024
    const val WINDOW_64BIT_LIGHTWEIGHT_BYTES = 1024 * 1024
    const val WINDOW_64BIT_PAYLOAD_BYTES = 16 * 1024 * 1024

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val FALLBACK_STEPS_BYTES = intArrayOf(
        4 * 1024 * 1024,
        2 * 1024 * 1024,
        1024 * 1024,
        512 * 1024,
    )

    internal fun isLightweightQuery(sql: String?): Boolean {
        val normalized = sql
            ?.trim()
            ?.lowercase()
            ?.replace(WHITESPACE_REGEX, " ")
            ?: return false
        if (normalized.isEmpty()) return false
        if (
            normalized.startsWith("pragma ") ||
            normalized.startsWith("select count(") ||
            normalized.startsWith("select exists(") ||
            normalized.startsWith("select (select count(") ||
            normalized.startsWith("select id from ") ||
            normalized.startsWith("select title from ") ||
            normalized.startsWith("select value from ") ||
            normalized.startsWith("select id, assistant_id") ||
            normalized.startsWith("select assistant_id as assistantid, count(") ||
            normalized.startsWith("select strftime(")
        ) {
            return true
        }
        return "from room_table_modification_log" in normalized ||
            "from sync_meta" in normalized ||
            "from sync_file_queue" in normalized ||
            "from sync_entity_state" in normalized
    }

    fun selectWindowSizeBytes(sql: String?, is64Bit: Boolean): Int {
        return if (isLightweightQuery(sql)) {
            if (is64Bit) WINDOW_64BIT_LIGHTWEIGHT_BYTES else WINDOW_32BIT_LIGHTWEIGHT_BYTES
        } else {
            if (is64Bit) WINDOW_64BIT_PAYLOAD_BYTES else WINDOW_32BIT_PAYLOAD_BYTES
        }
    }

    fun fallbackSizesFor(initialBytes: Int): IntArray {
        val sizes = ArrayList<Int>(FALLBACK_STEPS_BYTES.size + 1)
        sizes.add(initialBytes)
        for (step in FALLBACK_STEPS_BYTES) {
            if (step < initialBytes) {
                sizes.add(step)
            }
        }
        return sizes.toIntArray()
    }
}

/** Use the same SQLite extensions and adaptive CursorWindow sizing for live database and backup validation. */
internal object SQLiteConfiguration {
    const val DATABASE_NAME = "rikka_hub"

    private val is64BitProcess: Boolean by lazy { Process.is64Bit() }

    fun configure(context: Context, configuration: SQLiteDatabaseConfiguration): SQLiteDatabaseConfiguration {
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val soFile = File(nativeDir, "libsimple.so")
        val extensionPath = if (soFile.exists()) {
            soFile.absolutePath
        } else {
            "$nativeDir/libsimple"
        }

        // 优先检查扩展是否存在，若不存在则记录日志跳过，防止缺失底层库时直接崩溃闪退
        if (soFile.exists() || File("$nativeDir/libsimple").exists()) {
            configuration.customExtensions.add(
                SQLiteCustomExtension(extensionPath, null)
            )
        } else {
            Log.w(TAG, "libsimple extension not found in $nativeDir, skipping registration")
        }
        return configuration
    }

    fun cursorFactory(): SQLiteDatabase.CursorFactory = AdaptiveWindowCursorFactory(is64BitProcess)

    fun openHelperFactory(context: Context): SupportSQLiteOpenHelper.Factory =
        KeepFilesOnCorruptionFactory(
            AdaptiveRequeryOpenHelperFactory(
                cursorFactory = cursorFactory(),
                configureOptions = { configure(context, it) },
            )
        )

    private class AdaptiveWindowCursorFactory(
        private val is64Bit: Boolean,
    ) : SQLiteDatabase.CursorFactory {
        override fun newCursor(
            db: SQLiteDatabase?,
            masterQuery: SQLiteCursorDriver?,
            editTable: String?,
            query: SQLiteQuery?,
        ): Cursor {
            val sql = query?.toString()?.removePrefix("SQLiteQuery:")?.trim()
            val targetWindowBytes = AdaptiveCursorWindowSizing.selectWindowSizeBytes(sql, is64Bit)
            return AdaptiveWindowSQLiteCursor(masterQuery, editTable, query, targetWindowBytes)
        }
    }

    private class AdaptiveWindowSQLiteCursor(
        driver: SQLiteCursorDriver?,
        editTable: String?,
        query: SQLiteQuery?,
        private val initialWindowSizeBytes: Int,
    ) : SQLiteCursor(driver, editTable, query) {
        override fun clearOrCreateWindow(name: String?) {
            if (mWindow == null) {
                val candidates = AdaptiveCursorWindowSizing.fallbackSizesFor(initialWindowSizeBytes)
                var lastError: CursorWindowAllocationException? = null
                for (size in candidates) {
                    try {
                        mWindow = CursorWindow(name, size)
                        return
                    } catch (e: CursorWindowAllocationException) {
                        lastError = e
                        Log.w(TAG, "CursorWindow alloc failed for ${size / 1024}KB, trying smaller window")
                    }
                }
                throw lastError ?: CursorWindowAllocationException("Cursor window allocation failed")
            } else {
                mWindow.clear()
            }
        }
    }

    private class AdaptiveRequeryOpenHelperFactory(
        private val cursorFactory: SQLiteDatabase.CursorFactory,
        private val configureOptions: (SQLiteDatabaseConfiguration) -> SQLiteDatabaseConfiguration,
    ) : SupportSQLiteOpenHelper.Factory {
        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
            CallbackSQLiteOpenHelper(
                context = configuration.context,
                name = configuration.name,
                callback = configuration.callback,
                cursorFactory = cursorFactory,
                configureOptions = configureOptions,
            )
    }

    private class CallbackSQLiteOpenHelper(
        context: Context,
        name: String?,
        private val callback: SupportSQLiteOpenHelper.Callback,
        cursorFactory: SQLiteDatabase.CursorFactory,
        private val configureOptions: (SQLiteDatabaseConfiguration) -> SQLiteDatabaseConfiguration,
    ) : SQLiteOpenHelper(
        context,
        name,
        cursorFactory,
        callback.version,
        DatabaseErrorHandler { db -> callback.onCorruption(db) },
    ) {
        override fun onConfigure(db: SQLiteDatabase) {
            callback.onConfigure(db)
        }

        override fun onCreate(db: SQLiteDatabase) {
            callback.onCreate(db)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            callback.onUpgrade(db, oldVersion, newVersion)
        }

        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            callback.onDowngrade(db, oldVersion, newVersion)
        }

        override fun onOpen(db: SQLiteDatabase) {
            callback.onOpen(db)
        }

        override fun createConfiguration(path: String, openFlags: Int): SQLiteDatabaseConfiguration {
            val base = super.createConfiguration(path, openFlags)
            return configureOptions(base)
        }
    }
}

/**
 * 默认的 [SupportSQLiteOpenHelper.Callback.onCorruption] 遇到任何 SQLITE_CORRUPT（包括只是 FTS 索引对不上）
 * 都会把库文件连同 -wal、-shm 一起删掉，下次打开就是一个空库，用户的全部对话随之消失（#2479）。
 * 这里改成只记日志、保留文件：异常照常抛给调用方，打不开库时进程崩溃后会进入安全模式，用户还能导出数据。
 */
private class KeepFilesOnCorruptionFactory(
    private val delegate: SupportSQLiteOpenHelper.Factory,
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        delegate.create(
            SupportSQLiteOpenHelper.Configuration(
                context = configuration.context,
                name = configuration.name,
                callback = KeepFilesOnCorruptionCallback(configuration.callback),
                useNoBackupDirectory = configuration.useNoBackupDirectory,
                allowDataLossOnRecovery = configuration.allowDataLossOnRecovery,
            )
        )
}

private class KeepFilesOnCorruptionCallback(
    private val delegate: SupportSQLiteOpenHelper.Callback,
) : SupportSQLiteOpenHelper.Callback(delegate.version) {
    override fun onConfigure(db: SupportSQLiteDatabase) = delegate.onConfigure(db)

    override fun onCreate(db: SupportSQLiteDatabase) = delegate.onCreate(db)

    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
        delegate.onUpgrade(db, oldVersion, newVersion)

    override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
        delegate.onDowngrade(db, oldVersion, newVersion)

    override fun onOpen(db: SupportSQLiteDatabase) = delegate.onOpen(db)

    override fun onCorruption(db: SupportSQLiteDatabase) {
        Log.e(TAG, "onCorruption: database reported corrupt, keeping files: ${db.path}")
    }
}
