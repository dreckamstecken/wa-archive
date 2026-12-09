package org.dreckamstecken.waarchive.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * One archived file. Keyed by MediaStore id + size so re-imports are detected
 * even after WhatsApp re-encodes a file.
 */
@Entity(tableName = "archived_files")
data class ArchivedFile(
    @PrimaryKey val contentUri: String,
    val displayName: String,
    val mediaType: String,
    val sizeBytes: Long,
    val lastModified: Long,
    /** Remote paths per target id, filled after a successful upload. */
    val remotePaths: Map<String, String>,
)