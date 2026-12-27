package com.jiushuin.miniwindow.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(version = 1, entities = [Favorite::class, NotificationTarget::class], exportSchema = false)
abstract class WindowStore : RoomDatabase() {
    abstract fun selections(): Selections

    companion object {
        @Volatile private var shared: WindowStore? = null

        fun open(context: Context): WindowStore = shared ?: synchronized(this) {
            shared ?: Room.databaseBuilder(context.applicationContext, WindowStore::class.java, "miniwindow.db")
                .build().also { shared = it }
        }
    }
}
