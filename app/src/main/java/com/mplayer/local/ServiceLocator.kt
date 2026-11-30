package com.mplayer.local

import android.content.Context
import com.mplayer.local.data.db.ALL_MIGRATIONS
import com.mplayer.local.data.db.AppDatabase
import androidx.room.Room

/** 手动 DI(设计 §9:单 module 手动 DI 即可)。 */
object ServiceLocator {

    @Volatile
    private var database: AppDatabase? = null

    fun database(context: Context): AppDatabase =
        database ?: synchronized(this) {
            database ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                AppDatabase.NAME,
            )
                .addMigrations(*ALL_MIGRATIONS)
                .build().also { database = it }
        }
}
