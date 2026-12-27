package com.jiushuin.miniwindow.feature.sidebar

import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.os.UserManager
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import com.jiushuin.miniwindow.data.Favorite
import com.jiushuin.miniwindow.platform.profileId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class LaunchTarget(
    val activity: LauncherActivityInfo,
    val userId: Int,
    val label: String
) {
    val packageName get() = activity.componentName.packageName
    val key = "${activity.componentName.flattenToString()}#${userId}"
}

/** A single snapshot per picker session. Never fall back to another profile. */
internal class LauncherCatalog(context: Context) {
    private val launcher = context.getSystemService(LauncherApps::class.java)
    private val users = context.getSystemService(UserManager::class.java)
    private val pm = context.packageManager

    suspend fun all(): List<LaunchTarget> = withContext(Dispatchers.IO) {
        val items = mutableListOf<LaunchTarget>()
        for (profile in users.userProfiles) {
            val id = profile.profileId()
            if (id < 0) continue
            val activities = runCatching { launcher.getActivityList(null, profile) }.getOrNull() ?: continue
            for (activity in activities) {
                ensureActive()
                val title = runCatching { activity.label.toString() }.getOrDefault(activity.componentName.packageName)
                items += LaunchTarget(activity, id, title)
            }
        }
        items
    }

    suspend fun favorites(entries: List<Favorite>): List<Pair<Favorite, LaunchTarget>> =
        withContext(Dispatchers.IO) {
            if (entries.isEmpty()) return@withContext emptyList()
            val profiles = users.userProfiles.associateBy { it.profileId() }
            val result = mutableListOf<Pair<Favorite, LaunchTarget>>()
            // A handful of shortcuts needs only targeted lookups. For a long
            // list, bound binder calls by the number of active profiles.
            val bulk = entries.groupingBy { it.userId }.eachCount().filterValues { it > 8 }
                .mapValues { (id, _) ->
                    profiles[id]?.let { profile ->
                        runCatching { launcher.getActivityList(null, profile) }.getOrNull()
                            ?.groupBy { it.componentName.packageName }
                    }
                }
            for (entry in entries) {
                ensureActive()
                val profile = profiles[entry.userId] ?: continue
                val activity = bulk[entry.userId]?.get(entry.packageName)?.firstOrNull() ?: runCatching {
                    launcher.getActivityList(entry.packageName, profile).firstOrNull()
                }.getOrNull() ?: continue
                val label = runCatching { activity.applicationInfo.loadLabel(pm).toString() }
                    .getOrDefault(entry.packageName)
                result += entry to LaunchTarget(activity, entry.userId, label)
            }
            result
        }
}

/** Screen-local, bounded and keyed by profile + activity. No daemon or disk cache. */
internal class AppIcons(private val sizePx: Int) {
    private val cache = object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val dispatcher = Dispatchers.IO.limitedParallelism(2)

    suspend fun load(target: LaunchTarget): Bitmap? {
        cache.get(target.key)?.let { return it }
        return withContext(dispatcher) {
            ensureActive()
            cache.get(target.key) ?: runCatching {
                target.activity.getBadgedIcon(0).toBitmap(sizePx, sizePx)
            }.getOrNull()?.also { cache.put(target.key, it) }
        }
    }
}
