package com.irlstream.app.chat

/** One line of Twitch IRC: `[@tags] [:prefix] COMMAND params [:trailing]`. */
data class IrcLine(val tags: Map<String, String>, val prefix: String, val command: String, val trailing: String) {
    companion object {
        /** Null when the line is cut off mid-way. */
        fun parse(line: String): IrcLine? {
            var rest = line
            var tags = emptyMap<String, String>()
            if (rest.startsWith("@")) {
                val space = rest.indexOf(' ')
                if (space < 0) return null
                tags = rest.substring(1, space).split(';').associate { tag ->
                    val eq = tag.indexOf('=')
                    if (eq < 0) tag to "" else tag.substring(0, eq) to tag.substring(eq + 1)
                }
                rest = rest.substring(space + 1)
            }
            var prefix = ""
            if (rest.startsWith(":")) {
                val space = rest.indexOf(' ')
                if (space < 0) return null
                prefix = rest.substring(1, space)
                rest = rest.substring(space + 1)
            }
            val trailingAt = rest.indexOf(" :")
            val trailing = if (trailingAt >= 0) rest.substring(trailingAt + 2) else ""
            return IrcLine(tags, prefix, rest.substringBefore(' '), trailing)
        }

        /** Undoes the escaping of tag values. */
        fun unescape(value: String) = value.replace("\\s", " ").replace("\\:", ";").replace("\\\\", "\\")
    }
}
