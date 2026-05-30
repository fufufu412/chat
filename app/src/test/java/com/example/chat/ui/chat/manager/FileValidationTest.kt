package com.example.chat.ui.chat.manager

import com.example.chat.ui.chat.manager.FilePreviewManager.ValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileValidationTest {

    @Test
    fun acceptsFileWithinLimits() {
        val r = FilePreviewManager.validateNewFile(
            currentCount = 0, currentTotalBytes = 0L, newFileBytes = 1_000_000L
        )
        assertEquals(ValidationResult.Ok, r)
    }

    @Test
    fun rejectsWhenCountExceeded() {
        val r = FilePreviewManager.validateNewFile(
            currentCount = 3, currentTotalBytes = 0L, newFileBytes = 100L
        )
        assertTrue(r is ValidationResult.TooMany)
    }

    @Test
    fun rejectsWhenSingleFileTooLarge() {
        val r = FilePreviewManager.validateNewFile(
            currentCount = 0, currentTotalBytes = 0L,
            newFileBytes = FilePreviewManager.MAX_SINGLE_FILE_BYTES + 1
        )
        assertTrue(r is ValidationResult.FileTooLarge)
    }

    @Test
    fun rejectsWhenTotalExceeded() {
        val r = FilePreviewManager.validateNewFile(
            currentCount = 1,
            currentTotalBytes = FilePreviewManager.MAX_TOTAL_BYTES - 100L,
            newFileBytes = 1_000L
        )
        assertTrue(r is ValidationResult.TotalTooLarge)
    }

    @Test
    fun acceptsExactlyAtSingleLimit() {
        val r = FilePreviewManager.validateNewFile(
            currentCount = 0, currentTotalBytes = 0L,
            newFileBytes = FilePreviewManager.MAX_SINGLE_FILE_BYTES
        )
        assertEquals(ValidationResult.Ok, r)
    }
}
