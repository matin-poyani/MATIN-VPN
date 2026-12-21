package com.example.matinvpn

import Models.XrayConfigBuilder
import org.junit.Assert.assertThrows
import org.junit.Test

/** Ensures imported TLS links cannot disable certificate validation. */
class XrayConfigBuilderTest {
    @Test
    fun rejectsDisabledTlsCertificateValidation() {
        assertThrows(IllegalArgumentException::class.java) {
            XrayConfigBuilder.requireTlsCertificateValidation(
                mapOf("allowInsecure" to "true")
            )
        }
    }

    @Test
    fun allowsTlsWhenCertificateValidationIsNotDisabled() {
        XrayConfigBuilder.requireTlsCertificateValidation(mapOf("security" to "tls"))
    }
}
