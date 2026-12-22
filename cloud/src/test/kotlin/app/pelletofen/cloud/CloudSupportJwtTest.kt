package app.pelletofen.cloud

import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

/** Tests for [Jwt.expiry], covering edge cases that must never throw. */
class CloudSupportJwtTest {

    // ── helpers ──────────────────────────────────────────────────────────

    /** Base64-encode bytes for use inside a JWT payload segment. */
    private fun encodePayload(obj: String): String {
        // Use standard URL-safe base64 WITHOUT padding (real JWTs do this)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(obj.toByteArray(Charsets.UTF_8))
    }

    /** Build a fake JWT header.payload.signature from a claims JSON string. */
    private fun makeToken(claimsJson: String): String {
        return "header.${encodePayload(claimsJson)}.signature"
    }

    /** Build a token where the payload is raw garbage base64. */
    private fun makeGarbagePayloadToken(): String {
        return "header." + Base64.getUrlEncoder().withoutPadding().encodeToString("!!!not json!!!".toByteArray()) + ".sig"
    }

    // ── valid tokens ─────────────────────────────────────────────────────

    @Test fun numericExpIsParsed() {
        val token = makeToken("""{"exp":1609459200}""")
        assertEquals(1_609_459_200L, Jwt.expiry(token))
    }

    @Test fun urlSafeBase64NoPaddingWorks() {
        // Some JWTs omit padding; the decoder must handle this
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"exp":9999999999}""".toByteArray(Charsets.UTF_8))
        val token = "header.$payload.signature"
        assertEquals(9_999_999_999L, Jwt.expiry(token))
    }

    // ── exp as string (per JWT RFC 7519 §4.1.4, numericValue is allowed) ─

    @Test fun expAsStringIsParsed() {
        val token = makeToken("""{"exp":"1609459200"}""")
        assertEquals(1_609_459_200L, Jwt.expiry(token))
    }

    // ── missing / absent exp ─────────────────────────────────────────────

    @Test fun missingExpReturnsNull() {
        val token = makeToken("""{"sub":"user"}""")
        assertNull(Jwt.expiry(token))
    }

    @Test fun emptyClaimsObjectReturnsNull() {
        val token = makeToken("{}")
        assertNull(Jwt.expiry(token))
    }

    // ── negative and huge exp ────────────────────────────────────────────

    @Test fun negativeExpIsReturnedAsIs() {
        // Negative exp means "already expired"; we still return the value
        val token = makeToken("""{"exp":-1}""")
        assertEquals(-1L, Jwt.expiry(token))
    }

    @Test fun hugeExpIsHandled() {
        // Long.MAX_VALUE is 9,223,372,036,854,775,807 — 19 digits.
        // Use a value that fits in Long.
        val token = makeToken("""{"exp":9223372036854775000}""")
        assertEquals(9_223_372_036_854_775_000L, Jwt.expiry(token))
    }

    // ── malformed tokens — must return null, never throw ─────────────────

    @Test fun emptyTokenReturnsNull() {
        assertNull(Jwt.expiry(""))
    }

    @Test fun singleSegmentNoDotReturnsNull() {
        assertNull(Jwt.expiry("justoneword"))
    }

    @Test fun onlyHeaderAndDotReturnsNull() {
        assertNull(Jwt.expiry("header."))
    }

    @Test fun onlyTwoSegmentsReturnsNull() {
        // "header." — only one dot, payload segment is empty → Base64 decode of "" is valid but JSON parse fails
        assertNull(Jwt.expiry("header."))
    }

    @Test fun threeSegmentsButNoPayloadReturnsNull() {
        assertNull(Jwt.expiry("header..sig"))
    }

    @Test fun malformedBase64PayloadReturnsNull() {
        assertNull(Jwt.expiry(makeGarbagePayloadToken()))
    }

    @Test fun garbledClaimsJsonReturnsNull() {
        // Valid base64 but unparseable JSON
        val badJson = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("not json at all".toByteArray(Charsets.UTF_8))
        assertNull(Jwt.expiry("header.$badJson.sig"))
    }

    // ── edge: exp present but not a number ───────────────────────────────

    @Test fun expAsArrayReturnsNull() {
        val token = makeToken("""{"exp":[1]}""")
        assertNull(Jwt.expiry(token))
    }

    @Test fun expAsObjectReturnsNull() {
        val token = makeToken("""{"exp":{}}""")
        assertNull(Jwt.expiry(token))
    }

    @Test fun expAsStringWithNonNumericReturnsNull() {
        val token = makeToken("""{"exp":"abc"}""")
        assertNull(Jwt.expiry(token))
    }

    // ── real-world-ish token ─────────────────────────────────────────────

    @Test fun realWorldLikeTokenIsParsed() {
        // header: {"alg":"HS256","typ":"JWT"}
        val header = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"alg":"HS256","typ":"JWT"}""".toByteArray(Charsets.UTF_8))
        // payload: {"exp":1700000000,"iss":"agua"}
        val payload = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"exp":1700000000,"iss":"agua"}""".toByteArray(Charsets.UTF_8))
        val token = "$header.$payload.signature"
        assertEquals(1_700_000_000L, Jwt.expiry(token))
    }
}
