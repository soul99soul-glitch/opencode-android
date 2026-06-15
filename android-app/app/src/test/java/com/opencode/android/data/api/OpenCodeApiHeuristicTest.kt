package com.opencode.android.data.api

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression for I1/I2 (Task 5.1): `isProbablyTruncatedJson` used to match the
 * substrings "expected" and "serializationexception", so any serialization
 * failure whose message contained "expected" was silently treated as a
 * truncated local async response — chat hung with no error.
 *
 * Remaining markers must be specific to truncation: "unexpected json token",
 * "unexpected end", "end of input", "eof".
 */
class OpenCodeApiHeuristicTest {

    /** A complete-but-malformed body whose parse error mentions only "expected"
     *  must NOT be treated as truncated.
     *
     *  This exercises the over-broad marker directly: the body starts with `{`
     *  and does not end with `}` (so the early-exit guard does not fire), and
     *  the synthetic error's message contains the substring "expected" but none
     *  of the truncation-specific markers (eof / end of input / unexpected end).
     *  Before the fix, the bare "expected" substring match classified this as
     *  truncated → AcceptedAsync → chat hung with no error. */
    @Test
    fun expectedSubstringAloneIsNotTruncation() {
        val raw = """{"incomplete": """
        val err = IllegalStateException("expected something")
        assertFalse(OpenCodeApi.isProbablyTruncatedJson(raw, err))
    }

    /** A closed JSON object never reaches the marker branch (early-exit), so a
     *  synthetic "expected" error must not classify it as truncated either. */
    @Test
    fun closedObjectWithExpectedErrorIsNotTruncated() {
        val raw = """{"a":1}"""
        val err = IllegalStateException("expected begin object")
        assertFalse(OpenCodeApi.isProbablyTruncatedJson(raw, err))
    }

    /** A genuinely truncated JSON body (cut mid-object) must be detected.
     *  The body starts with `{`, does not end with `}`, and the parse error
     *  carries the truncation-specific marker "end of input". */
    @Test
    fun truncatedJsonIsDetected() {
        val raw = """{"info":{"id":"m1","role":"assistant"},"parts":[{"type":"text","text":"hi"}],"""
        val err = IllegalStateException("Unexpected end of input at offset 72")
        assertTrue(
            "truncated JSON must match the truncation heuristic",
            OpenCodeApi.isProbablyTruncatedJson(raw, err),
        )
    }

    /** A body that doesn't even look like JSON is never truncated. */
    @Test
    fun nonJsonBodyIsNotTruncated() {
        val raw = "internal server error"
        val err = IllegalStateException("expected something")
        assertFalse(OpenCodeApi.isProbablyTruncatedJson(raw, err))
    }

    /** A body that is already a complete object is never truncated even if the
     *  parse error string would otherwise match. */
    @Test
    fun completeObjectIsNotTruncatedEvenWhenErrorMentionsExpected() {
        val raw = """{}"""
        val err = IllegalStateException("Unexpected json token at offset 2: expected")
        assertFalse(OpenCodeApi.isProbablyTruncatedJson(raw, err))
    }
}
