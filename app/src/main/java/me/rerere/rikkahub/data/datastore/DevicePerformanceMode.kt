package me.rerere.rikkahub.data.datastore

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 仅使用 noBackupFilesDir 下的标记。它不属于 Settings、共享偏好或受管附件，
 * 切换模式不会触发同步，恢复云端偏好也不会改变当前设备的选择。
 */
internal class DevicePerformanceMode {
    private val lock = Mutex()
    private val state = MutableStateFlow(false)
    val enabled = state.asStateFlow()

    private fun marker(directory: File) = File(directory, "performance-mode")

    suspend fun load(directory: File) = withContext(Dispatchers.IO) {
        lock.withLock { state.value = marker(directory).isFile }
    }

    suspend fun save(directory: File, enabled: Boolean) = withContext(Dispatchers.IO + NonCancellable) {
        lock.withLock {
            val file = marker(directory)
            if (enabled) {
                check(file.createNewFile() || file.isFile)
            } else {
                check(file.delete() || !file.exists())
            }
            state.value = enabled
        }
    }
}

internal val devicePerformanceMode = DevicePerformanceMode()
