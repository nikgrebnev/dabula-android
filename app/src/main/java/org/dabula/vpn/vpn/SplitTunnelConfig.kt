package org.dabula.vpn.vpn

import org.dabula.vpn.model.SplitMode
import java.net.URI

object SplitTunnelConfig {

    data class Plan(
        val allowedPackages: List<String>,
        val disallowedPackages: List<String>,
        val emptyIncludeFallback: Boolean
    )

    data class TunAddressPlan(
        val addresses: List<Pair<String, Int>>,
        val routes: List<Pair<String, Int>>,
        val dnsServers: List<String>
    )

    const val IPV6_SINKHOLE_ULA = "fd00:dab0::2"
    const val MESH_DNS_SERVER_IP = "100.64.250.53"

    @JvmOverloads
    fun buildTunAddressPlan(vpnIpRaw: String, meshDnsEnabled: Boolean = false): TunAddressPlan {
        val vpnIp = vpnIpRaw.trim()
        require(vpnIp.isNotEmpty()) { "Profile VPN IP is missing" }
        return if (vpnIp.contains(':')) {
            TunAddressPlan(
                addresses = listOf(vpnIp to 128),
                routes = listOf("::" to 0),
                dnsServers = listOf("2606:4700:4700::1111", "2001:4860:4860::8888")
            )
        } else {
            val dnsServers = if (meshDnsEnabled) {
                listOf(MESH_DNS_SERVER_IP)
            } else {
                listOf("1.1.1.1", "8.8.8.8")
            }
            TunAddressPlan(
                addresses = listOf(
                    vpnIp to 32,
                    IPV6_SINKHOLE_ULA to 128
                ),
                routes = listOf(
                    "0.0.0.0" to 0,
                    "::" to 0
                ),
                dnsServers = dnsServers
            )
        }
    }

    fun plan(mode: SplitMode, selectedPackages: Set<String>, ownPackage: String): Plan {
        return when (mode) {
            SplitMode.ALL -> Plan(
                allowedPackages = emptyList(),
                disallowedPackages = listOf(ownPackage),
                emptyIncludeFallback = false
            )

            SplitMode.EXCLUDE_SELECTED -> Plan(
                allowedPackages = emptyList(),
                disallowedPackages = (selectedPackages.filter { it.isNotBlank() } + ownPackage)
                    .distinct()
                    .sorted(),
                emptyIncludeFallback = false
            )

            SplitMode.INCLUDE_ONLY -> {
                val allowed = selectedPackages
                    .asSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it != ownPackage }
                    .distinct()
                    .sorted()
                    .toList()
                if (allowed.isEmpty()) {
                    Plan(
                        allowedPackages = emptyList(),
                        disallowedPackages = listOf(ownPackage),
                        emptyIncludeFallback = true
                    )
                } else {
                    Plan(
                        allowedPackages = allowed,
                        disallowedPackages = emptyList(),
                        emptyIncludeFallback = false
                    )
                }
            }
        }
    }

    fun isPackageRoutedThroughVpn(
        packageName: String,
        mode: SplitMode,
        selectedPackages: Set<String>,
        ownPackage: String
    ): Boolean {
        if (packageName == ownPackage) return false
        return when (mode) {
            SplitMode.ALL -> true
            SplitMode.EXCLUDE_SELECTED -> packageName !in selectedPackages
            SplitMode.INCLUDE_ONLY -> packageName in selectedPackages
        }
    }

    fun addressPrefixLength(ip: String): Int {
        return if (ip.contains(':')) 128 else 32
    }
}

object LoopbackUrlValidator {
    private const val LOOPBACK_HOST = "127.0.0.1"
    val BASELINE_PORTS: Set<Int> = setOf(4288, 4280)

    fun isAllowed(url: String?): Boolean = isAllowedUrl(url, BASELINE_PORTS)

    fun isAllowed(url: String?, allowedPorts: Set<Int>): Boolean = isAllowedUrl(url, allowedPorts)

    fun isAllowedUrl(rawUrl: String?): Boolean = isAllowedUrl(rawUrl, BASELINE_PORTS)

    fun isAllowedUrl(rawUrl: String?, allowedPorts: Set<Int>): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        return try {
            val uri = URI(rawUrl.trim())
            if (uri.rawUserInfo != null) return false
            val scheme = uri.scheme?.lowercase() ?: return false
            val host = uri.host ?: return false
            val port = uri.port
            scheme == "http" &&
                host == LOOPBACK_HOST &&
                port in 1..65535 &&
                port in allowedPorts
        } catch (_: Exception) {
            false
        }
    }

    fun isAllowedSubresourceUrl(rawUrl: String?): Boolean {
        return isAllowedSubresourceUrl(rawUrl, BASELINE_PORTS)
    }

    fun isAllowedSubresourceUrl(rawUrl: String?, allowedPorts: Set<Int>): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val trimmed = rawUrl.trim()
        if (isAllowedUrl(trimmed, allowedPorts)) return true
        if (trimmed.startsWith("data:", ignoreCase = true)) return true
        if (trimmed.startsWith("blob:", ignoreCase = true)) {
            val inner = trimmed.substring(5)
            return isAllowedUrl(inner, allowedPorts)
        }
        return false
    }
}
