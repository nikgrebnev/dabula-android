package org.dabula.vpn

import org.dabula.vpn.data.AppExitRuleEncoder
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppExitRulesTest {

    @Test
    fun emptyPerAppExitsProducesEmptyJsonArray() {
        val encoded = AppExitRuleEncoder.encodeJson(
            perAppExits = emptyMap(),
            knownExits = setOf("10.99.0.10"),
            resolveUid = { 10100 }
        )
        assertEquals("[]", encoded)
    }

    @Test
    fun nullKnownExitsSkipsEncoding() {
        val encoded = AppExitRuleEncoder.encodeJson(
            perAppExits = mapOf("com.example.browser" to setOf("10.99.0.10")),
            knownExits = null,
            resolveUid = { 10100 }
        )
        assertNull(encoded)
    }

    @Test
    fun emptyKnownExitsPrunesAllRules() {
        val encoded = AppExitRuleEncoder.encodeJson(
            perAppExits = mapOf("com.example.browser" to setOf("10.99.0.10")),
            knownExits = emptySet(),
            resolveUid = { 10100 }
        )
        assertEquals("[]", encoded)
    }

    @Test
    fun resolvesUidsSkipsMissingPackagesPrunesRemovedAndExcludesSelfIp() {
        val uids = mapOf(
            "com.example.browser" to 10234,
            "com.example.chat" to 10235
        )
        val encoded = AppExitRuleEncoder.encodeJson(
            perAppExits = mapOf(
                "com.example.browser" to setOf("10.99.0.11", "10.99.0.99", "10.99.0.10", "10.99.0.42"),
                "com.example.chat" to setOf("10.99.0.99", "10.99.0.42"),
                "com.example.uninstalled" to setOf("10.99.0.10")
            ),
            knownExits = setOf("10.99.0.10", "10.99.0.11", "10.99.0.42"),
            selfVpnIp = "10.99.0.42",
            resolveUid = { pkg -> uids[pkg] }
        )

        val arr = JSONArray(encoded)
        assertEquals(1, arr.length())
        val rule = arr.getJSONObject(0)
        assertEquals(10234, rule.getInt("uid"))
        val exits = rule.getJSONArray("exits")
        assertEquals(2, exits.length())
        assertEquals("10.99.0.10", exits.getString(0))
        assertEquals("10.99.0.11", exits.getString(1))
    }

    @Test
    fun mergesSharedUserIdPackagesIntoSingleRule() {
        val uids = mapOf(
            "com.example.app1" to 10500,
            "com.example.app2" to 10500
        )
        val encoded = AppExitRuleEncoder.encodeJson(
            perAppExits = mapOf(
                "com.example.app1" to setOf("10.99.0.11", "10.99.0.10"),
                "com.example.app2" to setOf("10.99.0.12", "10.99.0.10")
            ),
            knownExits = setOf("10.99.0.10", "10.99.0.11", "10.99.0.12"),
            selfVpnIp = "10.99.0.42",
            resolveUid = { pkg -> uids[pkg] }
        )

        val arr = JSONArray(encoded)
        assertEquals(1, arr.length())
        val rule = arr.getJSONObject(0)
        assertEquals(10500, rule.getInt("uid"))
        val exits = rule.getJSONArray("exits")
        assertEquals(3, exits.length())
        assertEquals("10.99.0.10", exits.getString(0))
        assertEquals("10.99.0.11", exits.getString(1))
        assertEquals("10.99.0.12", exits.getString(2))
    }
}
