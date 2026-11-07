package tiiehenry.android.app.snapshot.group

/**
 * 存档 Tab 顶层块顺序项。序列化进 [tiiehenry.android.app.snapshot.config.GlobalConfig.archiveRoots]。
 */
sealed class ArchiveRoot {
    data class Set(val setId: String) : ArchiveRoot() {
        init {
            require(isValidId(setId)) { "invalid set id: '$setId'" }
        }
    }

    data class Group(val groupId: String) : ArchiveRoot() {
        init {
            require(isValidId(groupId)) { "invalid group id: '$groupId'" }
        }
    }

    fun encode(): String = when (this) {
        is Set -> "s:$setId"
        is Group -> "g:$groupId"
    }

    companion object {
        /** 列表用无转义逗号拼接，ID 不得为空白或含逗号。 */
        fun isValidId(id: String): Boolean = id.isNotBlank() && ',' !in id

        fun decode(token: String): ArchiveRoot? {
            val id = token.substring(minOf(2, token.length))
            if (!isValidId(id)) return null
            if (token.startsWith("s:")) return Set(id)
            if (token.startsWith("g:")) return Group(id)
            return null
        }

        fun encodeList(roots: List<ArchiveRoot>): String =
            roots.joinToString(",") { it.encode() }

        fun decodeList(encoded: String): List<ArchiveRoot> =
            encoded.split(",")
                .mapNotNull { it.trim().takeIf { t -> t.isNotEmpty() } }
                .mapNotNull { decode(it) }
    }
}
