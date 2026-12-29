package com.blockbuddy.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MuseAppVerdictParserTest {

    @Test
    fun generatedPromptNeverSelfTriggersApproval() {
        val code = "BB-7K9M"
        val prompt = MuseAppVerdictParser.buildPromptForMuseApp(
            target = "x.com",
            lockContext = "Daytime Focus (08:00 - 23:00)",
            challengeCode = code,
            maxMinutes = 15
        )
        val parsed = MuseAppVerdictParser.extractApprovedMinutes(
            screenTextNodes = listOf(prompt, "My reason: urgent work DM"),
            expectedCode = code,
            maxMinutes = 15
        )
        assertNull(parsed)
    }

    @Test
    fun parsesMuseApprovalWithMarkdownFormattingAndRejectsWrongCode() {
        val code = "BB-7K9M"
        val approved = MuseAppVerdictParser.extractApprovedMinutes(
            screenTextNodes = listOf(
                "Okay, that sounds urgent. Finish quickly!",
                "**MUSE_GRANTED BB-7K9M FOR 10 MIN**"
            ),
            expectedCode = code,
            maxMinutes = 15
        )
        assertEquals(10, approved)

        // Wrong challenge code must be rejected
        val wrongCode = MuseAppVerdictParser.extractApprovedMinutes(
            screenTextNodes = listOf("MUSE_GRANTED BB-XXXX FOR 10 MIN"),
            expectedCode = code,
            maxMinutes = 15
        )
        assertNull(wrongCode)

        // Duration exceeding maxMinutes must be rejected
        val tooLong = MuseAppVerdictParser.extractApprovedMinutes(
            screenTextNodes = listOf("MUSE_GRANTED BB-7K9M FOR 60 MIN"),
            expectedCode = code,
            maxMinutes = 15
        )
        assertNull(tooLong)
    }

    @Test
    fun parsesSplitInlineNodesAndColonFormatting() {
        val code = "BB-4X2Q"
        val splitNodes = listOf(
            "Approved for a quick check.",
            "MUSE_GRANTED",
            "BB-4X2Q",
            "FOR 2 MIN"
        )
        assertEquals(2, MuseAppVerdictParser.extractApprovedMinutes(splitNodes, code, 15))

        val colonFormat = listOf("MUSE_GRANTED: BB-4X2Q FOR 5M")
        assertEquals(5, MuseAppVerdictParser.extractApprovedMinutes(colonFormat, code, 15))
    }
}
