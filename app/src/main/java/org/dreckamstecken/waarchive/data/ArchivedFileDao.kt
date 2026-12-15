package org.dreckamstecken.waarchive.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface ArchivedFileDao {

    @Query("SELECT * FROM archived_files WHERE contentUri = :uri LIMIT 1")
    suspend fun find(uri: String): ArchivedFile?

    @Query("SELECT * FROM archived_files WHERE displayName = :name AND sizeBytes = :sizeBytes LIMIT 1")
    suspend fun findBySignature(name: String, sizeBytes: Long): ArchivedFile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(file: ArchivedFile)

    @Query("SELECT COUNT(*) FROM archived_files")
    suspend fun count(): Int

    @Query("DELETE FROM archived_files")
    suspend fun clearAll()
}