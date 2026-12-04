package dev.motopoly.command

/**
 * WorldEdit owns `//g` as an alias of `//generate`. Rewriting the typed message to our namespaced
 * command wins regardless of plugin load order. Null when the message is not `//g`.
 */
object CommandRewrite {
    fun rewrite(message: String): String? {
        val parts = message.trim().split(Regex("\\s+"))
        if (!parts[0].equals("//g", ignoreCase = true)) return null
        return (listOf("/motopoly:/g") + parts.drop(1)).joinToString(" ")
    }
}
