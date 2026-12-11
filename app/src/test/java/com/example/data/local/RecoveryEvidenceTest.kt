package com.example.data.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecoveryEvidenceTest {

    @Test
    fun `system trash is identified as deleted evidence`() {
        val item = recoveredFile(isSystemTrash = true)

        assertEquals("SYSTEM TRASH", item.recoveryEvidenceLabel())
        assertTrue(item.isDeletedOrOrphaned())
    }

    @Test
    fun `orphan and trash paths are identified case insensitively`() {
        assertEquals(
            "ORPHANED",
            recoveredFile(originalPath = "/storage/LOST.DIR/1234").recoveryEvidenceLabel()
        )
        assertEquals(
            "TRASH FOLDER",
            recoveredFile(originalPath = "/storage/DCIM/.RecycleBin/photo.jpg").recoveryEvidenceLabel()
        )
        assertEquals(
            "TRASH FOLDER",
            recoveredFile(originalPath = "/storage/\$RECYCLE.BIN/photo.jpg").recoveryEvidenceLabel()
        )
        assertEquals(
            "TRASH FOLDER",
            recoveredFile(originalPath = "/storage/.Trash-1000/photo.jpg").recoveryEvidenceLabel()
        )
        assertEquals(
            "TRASH MARKER",
            recoveredFile(originalPath = "/storage/DCIM/.trashed-123.jpg").recoveryEvidenceLabel()
        )
    }

    @Test
    fun `ordinary cache matches are not classified as deleted`() {
        val item = recoveredFile(
            originalPath = "/storage/DCIM/.thumbnails/thumb.jpg",
            recoveryOrigin = "Hidden Cache"
        )

        assertEquals(null, item.recoveryEvidenceLabel())
        assertFalse(item.isDeletedOrOrphaned())
    }

    private fun recoveredFile(
        originalPath: String = "/storage/DCIM/photo.jpg",
        recoveryOrigin: String = "Hidden Cache",
        isSystemTrash: Boolean = false
    ) = RecoveredFileEntity(
        sessionId = 1,
        displayName = "photo.jpg",
        originalPath = originalPath,
        sourceUri = "file:///storage/DCIM/photo.jpg",
        isSafUri = false,
        isCarvedStream = false,
        carvedCachePath = null,
        category = MediaCategory.PHOTOS.name,
        detectedFormat = "JPEG Image",
        mimeType = "image/jpeg",
        magicHex = "FF D8 FF",
        sizeBytes = 1_024,
        lastModified = 1,
        recoveryOrigin = recoveryOrigin,
        integrityScore = 90,
        integrityTier = IntegrityTier.INTACT.name,
        forensicSummary = "Valid image signature",
        shannonEntropy = 0.8f,
        headerScore = 1f,
        trailerValid = true,
        nullByteRatio = 0f,
        extensionRepaired = false,
        sha256Hash = "hash",
        isDuplicate = false,
        hexPreview = "FF D8 FF",
        isSystemTrash = isSystemTrash
    )
}
