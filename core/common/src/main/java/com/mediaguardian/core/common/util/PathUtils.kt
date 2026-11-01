package com.mediaguardian.core.common.util

object PathUtils {

    fun name(path: String): String {
        val trimmed = path.trimEnd('/')
        val idx = trimmed.lastIndexOf('/')
        return if (idx < 0) trimmed else trimmed.substring(idx + 1)
    }

    fun parent(path: String): String? {
        val trimmed = path.trimEnd('/')
        val idx = trimmed.lastIndexOf('/')
        if (idx <= 0) return null
        return trimmed.substring(0, idx)
    }

    fun extension(path: String): String {
        val n = name(path)
        val dot = n.lastIndexOf('.')
        return if (dot < 0 || dot == n.length - 1) "" else n.substring(dot + 1).lowercase()
    }

    fun child(parent: String, childName: String): String =
        if (parent.endsWith("/")) parent + childName else "$parent/$childName"

    /** True when [path] sits under [root], used to keep the walk from escaping its grant. */
    fun isUnder(root: String, path: String): Boolean {
        val normalized = root.trimEnd('/')
        return path == normalized || path.startsWith("$normalized/")
    }
}
