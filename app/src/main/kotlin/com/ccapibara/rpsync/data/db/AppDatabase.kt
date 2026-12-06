package com.ccapibara.rpsync.data.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.ccapibara.rpsync.domain.PhotoState

class Converters {
    @TypeConverter fun fromState(s: PhotoState?): String? = s?.name
    @TypeConverter fun toState(s: String?): PhotoState? = s?.let { PhotoState.valueOf(it) }
}

@Database(entities = [PhotoEntity::class, DirEntity::class, EditEntity::class], version = 4, exportSchema = true)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun photos(): PhotoDao
}
