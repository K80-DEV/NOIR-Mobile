package com.newoether.agora.model

/**
 * The home directory inside the sandbox. It had another name before 0.9.3. Both names lead to the same
 * folder, so that paths in older chats, scripts and installed programs still work.
 */
object SandboxHome {
    const val PATH = "/home/noir"
    const val OLD_PATH = "/home/agora"

    /** What follows the home directory in [path], without a slash at the start, or null if it is elsewhere. */
    fun inside(path: String): String? = listOf(PATH, OLD_PATH).firstNotNullOfOrNull { home ->
        if (path == home) "" else path.takeIf { it.startsWith("$home/") }?.removePrefix("$home/")
    }
}
