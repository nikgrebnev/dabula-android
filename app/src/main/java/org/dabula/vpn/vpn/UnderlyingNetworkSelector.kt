package org.dabula.vpn.vpn

data class PhysicalNetworkCandidate(
    val handle: Long,
    val isVpn: Boolean,
    val hasInternet: Boolean,
    val validated: Boolean,
    val transportRank: Int // Ethernet=3, WiFi=2, Cellular=1, Other=0
)

object UnderlyingNetworkSelector {
    const val TRANSPORT_RANK_ETHERNET = 3
    const val TRANSPORT_RANK_WIFI = 2
    const val TRANSPORT_RANK_CELLULAR = 1
    const val TRANSPORT_RANK_OTHER = 0

    private val candidateComparator =
        compareByDescending<PhysicalNetworkCandidate> { it.validated }
            .thenByDescending { it.transportRank }
            .thenBy { it.handle }

    fun selectBestHandle(candidates: Collection<PhysicalNetworkCandidate>): Long? {
        return candidates
            .asSequence()
            .filter { !it.isVpn && it.hasInternet }
            .minWithOrNull(candidateComparator)
            ?.handle
    }
}
