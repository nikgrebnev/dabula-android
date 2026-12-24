package org.dabula.vpn.ui

interface MainHostActions {
    fun requestConnect()
    fun requestDisconnect()
    fun openQrScanner(addNetwork: Boolean = false)
    fun openNetworksSheet()
    fun navigateToTab(menuItemId: Int)
    fun onNetworksMutated(requiresVpnRestart: Boolean)
    fun refreshUpdateBadge() {}
}
