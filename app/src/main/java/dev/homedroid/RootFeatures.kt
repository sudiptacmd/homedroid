package dev.homedroid

/**
 * Every root feature, in the order the UIs list them. Each lives in its own file
 * (Root<Name>.kt, with its pure logic in Root<Name>Core.kt).
 */
object RootFeatures {
    val all: List<RootFeature> = listOf(
        RootKeepAlive,

        RootPorts,

        RootRepeaterRouting,

        RootDisks,

        RootCpu,

        RootReboot,

        RootChroot,
    )
}
