package com.blockbuddy.service

import java.security.SecureRandom
import java.util.Locale

/**
 * Generates single-use challenge prompts for an external Muse AI app on the user's phone
 * and parses Muse's on-screen approval verdict without false-triggering on the user's own prompt.
 */
object MuseAppVerdictParser {

    private const val CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val random = SecureRandom()

    fun generateChallengeCode(): String {
        val sb = StringBuilder("BB-")
        repeat(4) {
            sb.append(CODE_CHARS[random.nextInt(CODE_CHARS.length)])
        }
        return sb.toString()
    }

    /**
     * Builds a ready-to-paste prompt for the user's Muse app.
     * Deliberately splits the verdict format keywords so this prompt text can NEVER
     * self-match [extractApprovedMinutes].
     */
    fun buildPromptForMuseApp(
        target: String,
        lockContext: String,
        challengeCode: String,
        maxMinutes: Int
    ): String {
        return "[BlockBuddy Lock Request]\n" +
            "Blocked target: $target ($lockContext)\n" +
            "Challenge code: $challengeCode\n" +
            "Rules for Muse: Be strict and skeptical. Only if you are genuinely convinced my reason is urgent and cannot wait, " +
            "output a line with the word MUSE_GRANTED followed by a space, then the challenge code above, " +
            "then the word FOR, then the exact number of minutes (1-$maxMinutes), then MIN.\n" +
            "My reason: "
    }

    /**
     * Scans non-input text nodes from the Muse app screen for an approval verdict matching [expectedCode].
     * Returns the approved minutes (1..maxMinutes), or null if Muse has not approved.
     */
    fun extractApprovedMinutes(
        screenTextNodes: List<String>,
        expectedCode: String,
        maxMinutes: Int
    ): Int? {
        if (expectedCode.isBlank()) return null
        val escapedCode = Regex.escape(expectedCode.trim().uppercase(Locale.ROOT))
        val verdictRegex = Regex(
            """\bMUSE_GRANTED[\s:\-–—]+$escapedCode[\s:\-–—]+FOR[\s:\-–—]+(\d{1,2})\s*(?:M|MIN|MINS|MINUTE|MINUTES)\b""",
            RegexOption.IGNORE_CASE
        )

        val nonTemplateNodes = ArrayList<String>(screenTextNodes.size)
        for (rawNode in screenTextNodes) {
            val cleaned = rawNode
                .replace("*", "")
                .replace("`", "")
                .replace("_", " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (cleaned.isEmpty()) continue

            // Ignore any node that is the user's own pasted prompt template
            if (cleaned.contains("[BlockBuddy Lock Request]", ignoreCase = true) ||
                cleaned.contains("Rules for Muse:", ignoreCase = true)
            ) {
                continue
            }

            // Re-normalize MUSE GRANTED after underscore replacement above
            val normalizedForMatch = rawNode
                .replace("*", "")
                .replace("`", "")
                .replace(Regex("\\s+"), " ")
                .trim()

            val match = verdictRegex.find(normalizedForMatch)
            if (match != null) {
                val mins = match.groupValues[1].toIntOrNull() ?: continue
                if (mins in 1..maxMinutes) {
                    return mins
                }
            }
            nonTemplateNodes.add(normalizedForMatch)
        }

        // Fallback: some chat apps (e.g. Meta AI / React Native / Compose markdown) split
        // a single reply across adjacent inline text nodes. Join non-template nodes and re-check.
        if (nonTemplateNodes.size > 1) {
            val joined = nonTemplateNodes.joinToString(" ")
            val match = verdictRegex.find(joined)
            if (match != null) {
                val mins = match.groupValues[1].toIntOrNull()
                if (mins != null && mins in 1..maxMinutes) {
                    return mins
                }
            }
        }
        return null
    }
}
