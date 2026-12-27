package com.jiushuin.miniwindow.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/** Storage schema for pinned favorites and notification bridge targets. */
@Entity(tableName = "pinned_apps")
data class Favorite(
    @PrimaryKey(autoGenerate = true) val position: Int,
    val packageName: String,
    val userId: Int,
)

@Entity(tableName = "notification_apps")
data class NotificationTarget(@PrimaryKey val packageName: String, val userId: Int)

@Dao
interface Selections {
    @Query("SELECT position, packageName, userId FROM pinned_apps ORDER BY position ASC")
    fun favorites(): List<Favorite>

    @Query("SELECT packageName, userId FROM notification_apps")
    fun notifications(): List<NotificationTarget>

    @Query("SELECT packageName, userId FROM notification_apps ORDER BY packageName")
    fun observeNotifications(): Flow<List<NotificationTarget>>

    @Query("SELECT count(position) FROM pinned_apps")
    fun favoriteCount(): Flow<Int>

    @Query("SELECT count(packageName) FROM notification_apps")
    fun notificationCount(): Flow<Int>

    @Query("""INSERT INTO pinned_apps (packageName, userId)
        SELECT :pkg, :profile WHERE NOT EXISTS (
        SELECT 1 FROM pinned_apps WHERE packageName=:pkg AND userId=:profile)""")
    fun pin(pkg: String, profile: Int)

    @Query("DELETE FROM pinned_apps WHERE userId=:profile AND packageName=:pkg")
    fun unpin(pkg: String, profile: Int)

    @Query("INSERT OR REPLACE INTO notification_apps (packageName, userId) VALUES (:pkg,:profile)")
    fun listen(pkg: String, profile: Int)

    @Query("DELETE FROM notification_apps WHERE userId=:profile AND packageName=:pkg")
    fun mute(pkg: String, profile: Int)

    @Query("DELETE FROM pinned_apps")
    fun unpinAll()

    @Query("DELETE FROM notification_apps")
    fun muteAll()

    @Update
    fun replaceSlots(a: Favorite, b: Favorite): Int
}
