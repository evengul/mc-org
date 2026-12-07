package app.mcorg.presentation.security

import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * MCO-355's nonce, tested where it is parsed rather than only through `MicrosoftSignInIT` (MCO-437).
 *
 * `state` arrives on an unauthenticated callback, so every shape here is one an attacker can send.
 * Anything that is not exactly `<nonce>:<path>` with a non-blank nonce must come back `null`, and
 * the callback treats `null` as a rejection.
 */
class OAuthStateTest {

    @Nested
    inner class Decode {

        @Test
        fun `round-trips what encode produced`() {
            val nonce = newOAuthNonce()
            assertEquals(nonce to "/worlds/4", decodeOAuthState(encodeOAuthState(nonce, "/worlds/4")))
        }

        @Test
        fun `keeps every colon after the first in the path`() {
            // The split is on the first separator only, so a path with a colon survives intact.
            assertEquals("n" to "/worlds/a:b", decodeOAuthState("n:/worlds/a:b"))
        }

        @Test
        fun `a nonce containing a colon is split at that colon`() {
            // Which is why the nonce alphabet must never contain one: see `newOAuthNonce` below. The
            // result is a nonce that matches no cookie, so this still fails closed.
            assertEquals("ab" to "cd:/", decodeOAuthState("ab:cd:/"))
        }

        @Test
        fun `an empty path is kept, and left for safeRedirectPath to default`() {
            assertEquals("n" to "", decodeOAuthState("n:"))
        }

        @Test
        fun `null`() {
            assertNull(decodeOAuthState(null))
        }

        @Test
        fun `empty and blank`() {
            assertNull(decodeOAuthState(""))
            assertNull(decodeOAuthState("   "))
        }

        @Test
        fun `no separator`() {
            // The pre-MCO-355 shape: state was just the redirect path.
            assertNull(decodeOAuthState("/worlds"))
            assertNull(decodeOAuthState("nonce-only"))
        }

        @Test
        fun `a leading separator, which is an empty nonce`() {
            assertNull(decodeOAuthState(":/worlds"))
            assertNull(decodeOAuthState(":"))
        }

        @Test
        fun `a blank nonce`() {
            assertNull(decodeOAuthState("   :/worlds"))
        }

        @Test
        fun `a literal percent sign does not throw`() {
            // Ktor hands this layer the decoded value. `%zz` is what `state=%25zz` decodes to, and a
            // second URLDecoder pass used to throw on it from an unauthenticated request.
            assertNull(decodeOAuthState("%zz"))
            assertEquals("%zz" to "/", decodeOAuthState("%zz:/"))
        }
    }

    @Nested
    inner class Nonce {

        @Test
        fun `never contains the separator`() {
            repeat(1_000) {
                assertFalse(':' in newOAuthNonce())
            }
        }

        @Test
        fun `is 256 bits of URL-safe base64, without padding`() {
            val nonce = newOAuthNonce()
            assertEquals(43, nonce.length)
            assertTrue(nonce.all { it.isLetterOrDigit() || it == '-' || it == '_' }, nonce)
        }

        @Test
        fun `differs every time`() {
            assertEquals(1_000, List(1_000) { newOAuthNonce() }.toSet().size)
        }
    }

    @Nested
    inner class Matches {

        @Test
        fun `the same value`() {
            assertTrue(nonceMatches("abc", "abc"))
        }

        @Test
        fun `a different value of the same length`() {
            assertFalse(nonceMatches("abc", "abd"))
        }

        @Test
        fun `a prefix`() {
            assertFalse(nonceMatches("abc", "ab"))
            assertFalse(nonceMatches("ab", "abc"))
        }

        @Test
        fun `no cookie`() {
            assertFalse(nonceMatches("abc", null))
        }

        @Test
        fun `an empty or blank cookie, even against an empty state nonce`() {
            // decodeOAuthState never yields a blank nonce, but this check must not lean on that.
            assertFalse(nonceMatches("", ""))
            assertFalse(nonceMatches(" ", " "))
        }
    }
}
