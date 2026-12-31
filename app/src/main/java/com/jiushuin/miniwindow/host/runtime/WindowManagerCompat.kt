package com.jiushuin.miniwindow.host.runtime

import java.lang.reflect.Method

private fun Class<*>.method(name: String, vararg parameters: Class<*>): Method? {
    var owner: Class<*>? = this
    while (owner != null) {
        try {
            return owner.getDeclaredMethod(name, *parameters).apply { isAccessible = true }
        } catch (_: NoSuchMethodException) {
            owner = owner.superclass
        }
    }
    return null
}

/** Resolve by exact parameter types once. Both generations have a competing IBinder overload. */
internal class ClientWindowLookup(service: Class<*>, session: Class<*>, client: Class<*>) {
    private val modern = service.method("windowForClient", session, client)
    private val legacy = if (modern == null)
        service.method("windowForClientLocked", session, client, Boolean::class.javaPrimitiveType!!) else null

    val available get() = modern != null || legacy != null

    fun find(service: Any, session: Any, client: Any): Any? {
        if (modern != null) return modern.invoke(service, session, client)
        return legacy?.invoke(service, session, client, false)
    }
}

/** A local inset belongs to one display area. Resolve a matching add/remove pair before writing. */
internal class LocalInsetsMethods(container: Class<*>, provider: Class<*>, owner: Class<*>) {
    private val methods = resolve(container, provider, owner) ?: resolve(container, provider)

    private fun resolve(container: Class<*>, vararg types: Class<*>): Pair<Method, Method>? {
        val add = container.method("addLocalInsetsFrameProvider", *types) ?: return null
        val remove = container.method("removeLocalInsetsFrameProvider", *types) ?: return null
        return add to remove
    }

    fun attach(area: Any, provider: Any, owner: Any): () -> Unit {
        val (add, remove) = checkNotNull(methods) { "Local inset methods unavailable" }
        val args = if (add.parameterCount == 2) arrayOf(provider, owner) else arrayOf(provider)
        val clear: () -> Unit = { remove.invoke(area, *args) }
        try {
            add.invoke(area, *args)
        } catch (failure: ReflectiveOperationException) {
            // An insets update may have failed after registering the source.
            runCatching(clear)
            throw failure
        }
        return clear
    }
}

/** Never pause WM layout unless a matching resume method is present on the same object. */
internal class LayoutDeferral(tasks: Any, windows: Any) {
    private class Pairing(val owner: Any, val pause: Method, val resume: Method)

    private fun resolve(owner: Any, before: String, after: String): Pairing? {
        val pause = owner.javaClass.method(before) ?: return null
        val resume = owner.javaClass.method(after) ?: return null
        return Pairing(owner, pause, resume)
    }

    private val pair = resolve(tasks, "deferWindowLayout", "continueWindowLayout")
        ?: resolve(windows, "deferSurfaceLayout", "continueSurfaceLayout")

    fun during(change: (deferred: Boolean) -> Unit) {
        val active = pair?.takeIf { runCatching { it.pause.invoke(it.owner) }.isSuccess }
        try {
            change(active != null)
        } finally {
            if (active != null) active.resume.invoke(active.owner)
        }
    }
}
