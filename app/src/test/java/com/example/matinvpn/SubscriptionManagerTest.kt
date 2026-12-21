package com.example.matinvpn

import Models.SubscriptionManager
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.charset.StandardCharsets

/** Verifies subscription parsing and stable server identity behavior. */
class SubscriptionManagerTest {
    @Test
    fun configIdentityIgnoresDisplayNameAndQueryOrder() {
        val first =
            "vless://user@example.com:443?security=tls&type=grpc&sni=front.example#first"
        val duplicate =
            "vless://user@example.com:443?sni=front.example&type=grpc&security=tls#second"

        assertEquals(
            SubscriptionManager.configIdentity(first),
            SubscriptionManager.configIdentity(duplicate)
        )
    }

    @Test
    fun configIdentityPreservesDifferentTransportSettings() {
        val grpc =
            "vless://user@example.com:443?security=tls&type=grpc#node"
        val websocket =
            "vless://user@example.com:443?security=tls&type=ws#node"

        assertEquals(
            false,
            SubscriptionManager.configIdentity(grpc) ==
                SubscriptionManager.configIdentity(websocket)
        )
    }

    @Test
    fun decodesPercentEncodedUriFragmentName() {
        assertEquals(
            "@vpn_free_iranin 🇺🇸 United States",
            SubscriptionManager.extractServerTitle(
                "vless://id@example.com:443#%40vpn_free_iranin%20%F0%9F%87%BA%F0%9F%87%B8%20United%20States",
                1
            )
        )
    }
}
