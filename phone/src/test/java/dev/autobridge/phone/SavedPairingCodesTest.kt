package dev.autobridge.phone

import dev.autobridge.Pairing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SavedPairingCodesTest {
    @Test fun byteLimitPreservesOldSessionAndRotatedCodeProofs() {
        val old = "K7QM-3XRP-9TWD"
        val newest = Pairing.newCode()
        val codes = listOf(old) + List(12) { Pairing.newCode() } + newest
        val message = WifiDetails("ab".repeat(32), "02:1a:2b:3c:4d:5e", 5805).setupMessage("p".repeat(63)) +
            "PHONE-VERSION 0.8.62-dev 2026-12-06\n"
        val selected = WifiDetails.setupCodes(codes, old, message)
        assertEquals(old, selected.first())
        assertTrue(newest in selected)
        assertEquals(11, selected.size)
        val nonce = Pairing.nonce()
        val reply = Pairing.signSetup(selected, nonce, message)
        assertTrue(reply.toByteArray(Charsets.UTF_8).size <= 1024)
        for (code in listOf(old, newest)) assertEquals(message to true, Pairing.checkSetup(code, nonce, reply))
        assertEquals(14, codes.size)
    }

    @Test fun byteBudgetCountsUnicodeBytesRatherThanCharacters() {
        val codes = List(14) { Pairing.newCode() }
        val message = WifiDetails("é".repeat(16), "02:1a:2b:3c:4d:5e", 5805).setupMessage("p".repeat(63)) +
            "PHONE-VERSION ${"v".repeat(40)} 2026-12-06\n"
        assertTrue(message.length + 12 * 69 <= 1024)
        assertTrue(message.toByteArray(Charsets.UTF_8).size + 12 * 69 > 1024)
        val selected = WifiDetails.setupCodes(codes, null, message)
        assertEquals(codes.asReversed().take(11), selected)
        val nonce = Pairing.nonce()
        val reply = Pairing.signSetup(selected, nonce, message)
        assertTrue(reply.toByteArray(Charsets.UTF_8).size <= 1024)
        for (code in selected) assertEquals(message to true, Pairing.checkSetup(code, nonce, reply))
    }

    @Test fun beforeAuthenticationTheNewestTwelveTrucksMatchDev() {
        val codes = List(14) { Pairing.newCode() }
        assertEquals(codes.asReversed().take(12), WifiDetails.setupCodes(codes, null))
        assertEquals(codes.first(), WifiDetails.setupCodes(codes, codes.first()).first())
    }

    @Test fun longHotspotNamesKeepWholeProofsWithinTheOldTrucksReadLimit() {
        val codes = List(14) { Pairing.newCode() }
        for (name in listOf("N".repeat(32), "ab".repeat(32), "é".repeat(16))) {
            val message = WifiDetails(name, "02:1a:2b:3c:4d:5e", 5805).setupMessage("p".repeat(63)) +
                "PHONE-VERSION 0.8.62-dev 2026-12-02\n"
            val selected = WifiDetails.setupCodes(codes, null, message)
            assertEquals(codes.asReversed().take(if (name.length == 64) 11 else 12), selected)
            val nonce = Pairing.nonce()
            val signed = Pairing.signSetup(selected, nonce, message)
            assertTrue(signed.toByteArray(Charsets.UTF_8).size <= 1024)
            for (code in selected) assertEquals(message to true, Pairing.checkSetup(code, nonce, signed))
            for (code in codes) {
                val authenticated = WifiDetails.setupCodes(codes, code, message)
                assertEquals(code, authenticated.first())
                val reply = Pairing.signSetup(authenticated, nonce, message)
                assertTrue(reply.toByteArray(Charsets.UTF_8).size <= 1024)
                assertEquals(message to true, Pairing.checkSetup(code, nonce, reply))
            }
            assertEquals(14, codes.size)
        }
    }


    @Test fun oldSeparateEntriesKeepEveryExistingPairingOnUpdate() {
        val codes = List(14) { Pairing.newCode() }
        val stored = codes.associateWith { it }

        assertEquals(codes, WifiDetails.savedCodes(stored))
        // An older single-code entry and a duplicate must not crowd out a different truck.
        assertEquals(listOf(codes[0], codes[1]), WifiDetails.savedCodes(linkedMapOf(
            "code" to codes[0], codes[0] to codes[0], codes[1] to codes[1], "unrelated" to 1,
        )))
    }

    @Test fun orderedSavedEntriesKeepEveryExistingPairingOnUpdate() {
        val codes = List(14) { Pairing.newCode() }
        val stored = mapOf("codes" to codes.joinToString("\n", postfix = "\n\n"), "code" to Pairing.newCode())

        assertEquals(codes, WifiDetails.savedCodes(stored))
    }

    @Test fun emptyAndExistingSingleTruckSetupsKeepWorking() {
        val code = Pairing.newCode()
        assertEquals(emptyList<String>(), WifiDetails.savedCodes(emptyMap<String, Any>()))
        assertEquals(listOf(code), WifiDetails.savedCodes(mapOf("code" to code)))
        assertEquals(listOf(code), WifiDetails.savedCodes(mapOf("codes" to code)))
        assertEquals(emptyList<String>(), WifiDetails.savedCodes(mapOf("codes" to "\n", "code" to code)))
    }

    @Test fun everyAuthenticatedLegacyTruckGetsACompleteVerifiableSetupReply() {
        val codes = List(14) { Pairing.newCode() }
        val message = WifiDetails("N".repeat(32), "02:1a:2b:3c:4d:5e", 5805).setupMessage("p".repeat(63)) +
            "PHONE-VERSION 0.8.31 2026-12-04\n"
        for (stored in listOf(codes.associateWith { it }, mapOf("codes" to codes.joinToString("\n")))) {
            val loaded = WifiDetails.savedCodes(stored)
            assertEquals(codes, loaded)
            for (code in codes) {
                val nonce = Pairing.nonce()
                val signingCodes = WifiDetails.setupCodes(loaded, code)
                assertEquals(code, signingCodes.first())  // the proved truck's line first
                assertTrue(signingCodes.size <= WifiDetails.MAX_CODES)
                val bytes = Pairing.signSetup(signingCodes, nonce, message).toByteArray(Charsets.UTF_8)
                assertTrue("Signed reply is ${bytes.size} bytes", bytes.size <= 1024)
                assertEquals(message to true, Pairing.checkSetup(code, nonce, bytes.toString(Charsets.UTF_8)))
            }
        }
    }

    @Test fun setupBeforeAuthenticationIsBoundedWithoutDiscardingPairings() {
        val codes = List(14) { Pairing.newCode() }
        val selected = WifiDetails.setupCodes(codes, null)
        assertEquals(codes.asReversed().take(WifiDetails.MAX_CODES), selected)  // newest first
        val message = WifiDetails("N".repeat(32), "02:1a:2b:3c:4d:5e", 5805).setupMessage("p".repeat(63)) +
            "PHONE-VERSION 0.8.31 2026-12-04\n"
        val nonce = Pairing.nonce()
        val signed = Pairing.signSetup(selected, nonce, message)
        assertTrue(signed.toByteArray(Charsets.UTF_8).size <= 1024)
        for (code in selected) assertEquals(message to true, Pairing.checkSetup(code, nonce, signed))
        assertEquals(14, codes.size)
    }

    @Test fun aForgottenOrUnknownCodeCannotBeSelectedForSetup() {
        val known = Pairing.newCode()
        val forgotten = Pairing.newCode()
        assertEquals(listOf(known), WifiDetails.setupCodes(listOf(known), forgotten))
        assertEquals(emptyList<String>(), WifiDetails.setupCodes(emptyList(), forgotten))
        assertEquals(listOf(known), WifiDetails.setupCodes(listOf(known), null))
    }

    @Test(timeout = 10000) fun everyExistingTruckCanStillAuthenticateAfterUpdate() {
        val codes = List(14) { Pairing.newCode() }
        val phone = Executors.newSingleThreadExecutor()
        try {
            for (stored in listOf(codes.associateWith { it }, mapOf("codes" to codes.joinToString("\n")))) {
                val loaded = WifiDetails.savedCodes(stored)
                for (code in codes) ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                    val result = phone.submit<String?> {
                        server.accept().use { socket ->
                            socket.soTimeout = 2000
                            Pairing.phone(socket, loaded, emptyList())
                        }
                    }
                    Socket(server.inetAddress, server.localPort).use { socket ->
                        socket.soTimeout = 2000
                        assertEquals(Pairing.Result.CODE, Pairing.truck(socket, code, "", false))
                    }
                    val authenticatedCode = result.get(3, TimeUnit.SECONDS)
                    assertEquals(code, authenticatedCode)
                    // Feed the code proved on the socket into reply selection, as the relay does.
                    assertEquals(code, WifiDetails.setupCodes(loaded, authenticatedCode).first())  // its line first
                }
            }
        } finally {
            phone.shutdownNow()
        }
    }
}
