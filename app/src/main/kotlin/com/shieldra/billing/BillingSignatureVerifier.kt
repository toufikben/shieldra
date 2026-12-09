package com.shieldra.billing

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * P1-7 (owner decision 2026-12-09, option B): verifies that a Play purchase really came from
 * Google Play, by checking Play's RSA signature over the purchase data with the developer's
 * public key from Play Console. Pure and fail-closed: a blank key, blank data, or any malformed
 * input is a refusal, never an exception escaping into the billing flow.
 */
object BillingSignatureVerifier {

    fun verify(publicKeyBase64: String, originalJson: String, signatureBase64: String): Boolean {
        if (publicKeyBase64.isBlank() || originalJson.isBlank() || signatureBase64.isBlank()) return false
        return try {
            val keyBytes = Base64.getDecoder().decode(publicKeyBase64)
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
            val verifier = Signature.getInstance("SHA1withRSA")
            verifier.initVerify(publicKey)
            verifier.update(originalJson.toByteArray(Charsets.UTF_8))
            verifier.verify(Base64.getDecoder().decode(signatureBase64))
        } catch (t: Throwable) {
            false
        }
    }
}
