package com.ccapibara.rpsync.data.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class SubnetScanTest {
    @Test fun candidates_order_manual_remembered_gateway_dhcp_without_duplicates() {
        assertEquals(listOf("192.168.1.10", "192.168.1.1"), SubnetScan.candidates("", "192.168.1.10", "192.168.1.1", "192.168.1.10"))
        assertEquals(listOf("10.0.0.5", "192.168.1.10"), SubnetScan.candidates("10.0.0.5", "192.168.1.10", null, null))
        assertEquals(emptyList<String>(), SubnetScan.candidates(null, null, null, null))
    }

    @Test fun hosts_of_a_24_skip_self_network_and_broadcast() {
        val h = SubnetScan.hosts("192.168.1.42", 24)
        assertEquals(253, h.size)
        assertEquals("192.168.1.1", h.first()); assertEquals("192.168.1.254", h.last())
        assertTrue("192.168.1.42" !in h)
    }

    @Test fun wider_networks_are_limited_to_own_24() {
        assertEquals(253, SubnetScan.hosts("10.0.7.5", 16).size)
        assertEquals("10.0.7.1", SubnetScan.hosts("10.0.7.5", 16).first())
    }

    @Test fun only_open_port_hosts_are_queried_and_first_ccapi_wins() = runBlocking {
        val probed = AtomicInteger(); val confirmed = mutableListOf<String>()
        val open = setOf("192.168.1.1", "192.168.1.10")   // la box a aussi un 8080 ouvert
        val found = SubnetScan.find(SubnetScan.hosts("192.168.1.5", 24), 8080,
            connect = { host, _, _ -> probed.incrementAndGet(); delay(1); host in open },
            confirm = { host -> synchronized(confirmed) { confirmed += host }; host == "192.168.1.10" })
        assertEquals("192.168.1.10", found)
        assertEquals(253, probed.get())                              // tout le sous-réseau sondé en TCP
        assertTrue(confirmed.toSet().all { it in open })            // /ccapi demandé seulement aux ports ouverts
    }

    @Test fun nothing_open_means_null() = runBlocking {
        assertNull(SubnetScan.find(SubnetScan.hosts("192.168.1.5", 24), 8080, connect = { _, _, _ -> false }, confirm = { true }))
    }

    @Test fun parallel_scan_is_fast() = runBlocking {
        val t0 = System.currentTimeMillis()
        SubnetScan.find(SubnetScan.hosts("192.168.1.5", 24), 8080, connect = { _, _, t -> delay(t.toLong()); false }, confirm = { true }, timeoutMs = 100)
        val ms = System.currentTimeMillis() - t0
        assertTrue("$ms ms", ms < 1_500)   // 253 × 100 ms en série = 25 s ; en parallèle (64) ≈ 4 vagues
    }
}
