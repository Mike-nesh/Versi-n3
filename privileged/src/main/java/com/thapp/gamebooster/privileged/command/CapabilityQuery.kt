package com.thapp.gamebooster.privileged.command

enum class CapabilityQuery(val arguments: List<String>) {
    NETPOLICY_HELP(listOf("cmd", "netpolicy", "help")),
    CONNECTIVITY_HELP(listOf("cmd", "connectivity", "help")),
    IPTABLES_VERSION(listOf("iptables", "--version")),
    IP6TABLES_VERSION(listOf("ip6tables", "--version")),
    NFT_VERSION(listOf("nft", "--version")),
    PACKAGES(listOf("pm", "list", "packages", "--user", "current")),
    SYSTEM_PACKAGES(listOf("pm", "list", "packages", "-s", "--user", "current")),
    ALWAYS_ON_VPN(listOf("settings", "get", "secure", "always_on_vpn_app")),
    VPN_LOCKDOWN(listOf("settings", "get", "secure", "always_on_vpn_lockdown")),
}
