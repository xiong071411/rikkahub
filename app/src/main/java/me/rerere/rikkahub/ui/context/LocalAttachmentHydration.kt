package me.rerere.rikkahub.ui.context

import androidx.compose.runtime.compositionLocalOf
import me.rerere.rikkahub.data.sync.engine.AttachmentHydrationManager

val LocalAttachmentHydrationManager = compositionLocalOf<AttachmentHydrationManager?> { null }
