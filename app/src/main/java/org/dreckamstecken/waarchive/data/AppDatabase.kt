package org.dreckamstecken.waarchive.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class RemotePathsConverter {
    @TypeConverter
    fun fromMap(map: Map<String, String>?): String =
        (map ?: emptyMap()).entries.joinToString("\n") { "${it.key}=${it.value}" }

    @TypeConverter
    fun toMap(raw: String): Map<String, String> =
        if (raw.isBlank()) emptyMap()
        else raw.split("\n").mapNotNull { line ->
            val idx = line.indexOf('=')
            if (idx <= 0) null else line.substring(0, idx) to line.substring(idx + 1)
        }.toMap()
}

@Database(entities = [ArchivedFile::class], version = 1, exportSchema = false)
@TypeConverters(RemotePathsConverter::class)
abstract class AppDatabase : RoomDatabase() {

    abstract fun archivedFileDao(): ArchivedFileDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "wa-archive.db",
            ).build().also { instance = it }
        }
    }
}