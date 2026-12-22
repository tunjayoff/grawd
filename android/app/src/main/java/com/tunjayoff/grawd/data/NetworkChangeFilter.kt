package com.tunjayoff.grawd.data

/**
 * Android reports new capabilities whenever the signal strength or the estimated bandwidth changes. Only
 * another network or another kind of transport can make a different workstation address reachable.
 */
internal class NetworkChangeFilter {
    private var current: Pair<Long, Set<Int>>? = null

    @Synchronized
    fun isRelevant(networkId: Long, transports: Set<Int>): Boolean {
        val next = networkId to transports
        if (next == current) return false
        current = next
        return true
    }

    @Synchronized
    fun onLost() {
        current = null
    }
}
