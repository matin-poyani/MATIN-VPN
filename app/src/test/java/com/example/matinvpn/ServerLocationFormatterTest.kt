package com.example.matinvpn

import Models.ServerLocationFormatter
import org.junit.Assert.assertEquals
import org.junit.Test

/** Verifies country and channel labels are extracted safely from server titles. */
class ServerLocationFormatterTest {
    @Test
    fun formatsCountryCodesAsReadableNamesAndFlags() {
        assertEquals("🇩🇪" to "Germany", ServerLocationFormatter.format("DE-Frankfurt"))
    }

    @Test
    fun preservesAnExistingFlagInTheServerTitle() {
        assertEquals("🇯🇵" to "Japan", ServerLocationFormatter.format("🇯🇵 Tokyo"))
    }

    @Test
    fun extractsCountryAndChannelFromBackendLabel() {
        val label = "@vpn_free_iranin 🇺🇸 United States Xray RTT 120ms"

        assertEquals("🇺🇸" to "United States", ServerLocationFormatter.format(label))
        assertEquals("@vpn_free_iranin", ServerLocationFormatter.channelName(label))
    }
}
