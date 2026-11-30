package com.mplayer.local

import android.content.Context
import com.mplayer.local.data.db.ALL_MIGRATIONS
import com.mplayer.local.data.db.AppDatabase
import androidx.room.Room
import com.mplayer.local.playback.PlaybackController

/** 手动 DI(设计 §9:单 module 手动 DI 即可)。 */
object ServiceLocator {

    @Volatile
    private var database: AppDatabase? = null

    @Volatile
    private var playbackController: PlaybackController? = null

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

    /**
     * 进程级单例(终审 I2):Activity 重建(旋转/深浅色)后复用同一 controller,
     * 队列与连接状态不丢;MediaController 连接随进程存活,不在 Activity dispose 时断开。
     */
    fun playbackController(context: Context): PlaybackController =
        playbackController ?: synchronized(this) {
            playbackController
                ?: PlaybackController(context.applicationContext).also { playbackController = it }
        }
}
