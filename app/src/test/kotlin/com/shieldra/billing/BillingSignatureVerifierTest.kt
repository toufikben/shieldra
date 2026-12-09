package com.shieldra.billing

import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P1-7 (owner decision 2026-12-09): the signature check that gates Premium in release builds. */
class BillingSignatureVerifierTest {

    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val publicKeyB64 = Base64.getEncoder().encodeToString(keyPair.public.encoded)

    private fun sign(json: String): String {
        val signer = Signature.getInstance("SHA1withRSA")
        signer.initSign(keyPair.private)
        signer.update(json.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(signer.sign())
    }

    @Test
    fun accepts_a_genuine_play_signature() {
        val json = "{\"productId\":\"pro_monthly\"}"
        assertTrue(BillingSignatureVerifier.verify(publicKeyB64, json, sign(json)))
    }

    @Test
    fun rejects_tampered_purchase_data() {
        val json = "{\"productId\":\"pro_monthly\"}"
        assertFalse(BillingSignatureVerifier.verify(publicKeyB64, "$json ", sign(json)))
    }

    @Test
    fun rejects_blank_inputs() {
        assertFalse(BillingSignatureVerifier.verify("", "{}", sign("{}")))
        assertFalse(BillingSignatureVerifier.verify(publicKeyB64, "", sign("{}")))
        assertFalse(BillingSignatureVerifier.verify(publicKeyB64, "{}", ""))
    }

    @Test
    fun rejects_a_garbage_signature() {
        assertFalse(BillingSignatureVerifier.verify(publicKeyB64, "{}", "not-base64!!"))
    }
}
