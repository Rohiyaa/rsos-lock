package com.rsos.lock.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [FaceUser::class, FaceEmbedding::class],
    version = 1,
    exportSchema = false
)
abstract class FaceDatabase : RoomDatabase() {

    abstract fun faceUserDao(): FaceUserDao

    companion object {
        private const val DB_NAME = "rsos_face_profiles.db"

        @Volatile
        private var instance: FaceDatabase? = null

        fun getInstance(context: Context): FaceDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    FaceDatabase::class.java,
                    DB_NAME
                ).build().also { instance = it }
            }
        }
    }
}
