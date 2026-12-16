/* Copyright 2026 Terminal Plus contributors. SPDX-License-Identifier: Apache-2.0 */
package com.android.virtualization.terminal

import java.net.Inet6Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForwardRulesTest {
    @Test
    fun exposeAllUnionsActiveAndSavedPortsAndRemovesExclusions() {
        val resolved = ForwardRules.resolvePorts(
            exposeAll = true,
            activePorts = setOf(8080, 9000),
            enabledPorts = setOf(2222),
            excludedPorts = setOf(9000),
        )
        assertEquals(setOf(8080, 2222), resolved)
    }

    @Test
    fun manualModeOnlyForwardsEnabledPorts() {
        val resolved = ForwardRules.resolvePorts(
            exposeAll = false,
            activePorts = setOf(8080, 9000),
            enabledPorts = setOf(2222, 9000),
            excludedPorts = setOf(2222),
        )
        assertEquals(setOf(2222, 9000), resolved)
    }

    @Test
    fun outOfRangePortsAreNeverForwarded() {
        assertEquals(
            setOf(1024, 65535),
            ForwardRules.resolvePorts(true, setOf(22, 80, 1024, 65535), setOf(443), emptySet()),
        )
        assertFalse(ForwardRules.isPortForwarded(80, true, setOf(80), emptySet(), emptySet()))
        assertFalse(ForwardRules.isPortForwarded(80, false, emptySet(), setOf(80), emptySet()))
    }

    @Test
    fun savedPortFollowsExposeAllPolicy() {
        // Regression: saved ports used to be reported as forwarded even while excluded.
        assertFalse(ForwardRules.isPortForwarded(2222, true, setOf(8080), setOf(2222), setOf(2222)))
        assertTrue(ForwardRules.isPortForwarded(2222, true, setOf(8080), setOf(2222), emptySet()))
        assertTrue(ForwardRules.isPortForwarded(2222, false, setOf(8080), setOf(2222), setOf(2222)))
    }

    @Test
    fun perPortSwitchExcludesInExposeAllAndTogglesInManualMode() {
        val enabled = mutableSetOf(2222)
        val excluded = mutableSetOf<Int>()
        ForwardRules.setPortForwarding(8080, false, true, setOf(8080), enabled, excluded)
        assertTrue(8080 in excluded)
        assertTrue(2222 in enabled)
        ForwardRules.setPortForwarding(8080, true, true, setOf(8080), enabled, excluded)
        assertFalse(8080 in excluded)

        ForwardRules.setPortForwarding(8080, true, false, setOf(8080), enabled, excluded)
        assertTrue(8080 in enabled)
        ForwardRules.setPortForwarding(8080, false, false, setOf(8080), enabled, excluded)
        assertFalse(8080 in enabled)
    }

    @Test
    fun addingManualPortClearsStaleExclusion() {
        val enabled = mutableSetOf<Int>()
        val excluded = mutableSetOf(2222)
        ForwardRules.addManualPort(2222, true, emptySet(), enabled, excluded)
        assertEquals(setOf(2222), enabled)
        assertTrue(excluded.isEmpty())
        assertTrue(ForwardRules.isPortForwarded(2222, true, emptySet(), enabled, excluded))
    }

    @Test
    fun removingSavedPortDeletesEntryInsteadOfExcludingIt() {
        val enabled = mutableSetOf(2222)
        val excluded = mutableSetOf(2222)
        ForwardRules.removeSavedPort(2222, true, setOf(8080), enabled, excluded)
        assertTrue(enabled.isEmpty())
        assertTrue(excluded.isEmpty())
    }

    @Test
    fun resolvePortsWithEmptyActiveStillUsesSavedPorts() {
        // Guests without a port reporter never report active ports; saved ports must still work.
        assertEquals(setOf(2222), ForwardRules.resolvePorts(true, emptySet(), setOf(2222), emptySet()))
    }

    @Test
    fun forwardTargetsIncludesSameNumberPortsAndMappings() {
        val targets = ForwardRules.forwardTargets(
            exposeAll = true,
            activePorts = setOf(8080),
            enabledPorts = setOf(2222),
            excludedPorts = setOf(9000),
            mappings = listOf(ForwardRules.Mapping(2222, 22, false)),
        )
        // TCP mapping 2222→22 overrides the auto-forwarded 2222→2222.
        assertEquals(
            listOf(
                ForwardRules.Target(2222, 22, false),
                ForwardRules.Target(8080, 8080, false),
            ),
            targets,
        )
    }

    @Test
    fun mappingCanOverrideActivePortAndUseDifferentProtocol() {
        val targets = ForwardRules.forwardTargets(
            exposeAll = false,
            activePorts = setOf(8080),
            enabledPorts = setOf(8080),
            excludedPorts = emptySet(),
            mappings = listOf(
                ForwardRules.Mapping(8080, 80, false),
                ForwardRules.Mapping(5353, 53, true),
                ForwardRules.Mapping(8080, 53, true),
            ),
        )
        assertEquals(
            listOf(
                ForwardRules.Target(5353, 53, true),
                ForwardRules.Target(8080, 80, false),
                ForwardRules.Target(8080, 53, true),
            ),
            targets,
        )
    }

    @Test
    fun invalidMappingsAreFiltered() {
        val targets = ForwardRules.forwardTargets(
            exposeAll = false,
            activePorts = emptySet(),
            enabledPorts = emptySet(),
            excludedPorts = emptySet(),
            mappings = listOf(
                ForwardRules.Mapping(80, 80, false),
                ForwardRules.Mapping(2222, 0, false),
                ForwardRules.Mapping(2222, 70000, false),
            ),
        )
        assertTrue(targets.isEmpty())
    }

    @Test
    fun validateMappingReportsSpecificErrors() {
        val existing = listOf(ForwardRules.Mapping(2222, 22, false))
        assertEquals(ForwardRules.MappingError.INVALID_HOST, ForwardRules.validateMapping(existing, 22, 22, false))
        assertEquals(ForwardRules.MappingError.INVALID_GUEST, ForwardRules.validateMapping(existing, 2223, 0, false))
        assertEquals(ForwardRules.MappingError.DUPLICATE, ForwardRules.validateMapping(existing, 2222, 22, false))
        assertNull(ForwardRules.validateMapping(existing, 2222, 53, true))
    }

    @Test
    fun lanFilterAcceptsLoopbackLinkLocalAndPrivateSources() {
        val private = listOf(
            "127.0.0.1", "10.0.0.5", "172.16.0.1", "172.31.255.254", "192.168.1.20",
            "169.254.1.2", "100.64.0.1", "::1", "fe80::1", "fc00::1", "fd12:3456::1",
        )
        for (text in private) {
            assertTrue("expected $text to be allowed", ForwardRules.isAllowedAddress(InetAddress.getByName(text), true))
        }
    }

    @Test
    fun lanFilterRejectsPublicSources() {
        val public = listOf("8.8.8.8", "1.1.1.1", "172.32.0.1", "192.169.0.1", "100.63.255.255", "2001:4860:4860::8888")
        for (text in public) {
            assertFalse("expected $text to be rejected", ForwardRules.isAllowedAddress(InetAddress.getByName(text), true))
        }
        assertFalse(ForwardRules.isAllowedAddress(null, true))
    }

    @Test
    fun lanFilterHandlesIpv4MappedIpv6Addresses() {
        fun mapped(vararg v4: Int): InetAddress {
            val bytes = ByteArray(16)
            bytes[10] = 0xFF.toByte()
            bytes[11] = 0xFF.toByte()
            for (i in v4.indices) bytes[12 + i] = v4[i].toByte()
            return Inet6Address.getByAddress(null, bytes, -1)
        }
        assertTrue(ForwardRules.isAllowedAddress(mapped(192, 168, 1, 5), true))
        assertFalse(ForwardRules.isAllowedAddress(mapped(8, 8, 8, 8), true))
    }

    @Test
    fun loopbackOnlyModeAllowsEverythingBecauseListenerIsNotExposed() {
        assertTrue(ForwardRules.isAllowedAddress(InetAddress.getByName("8.8.8.8"), false))
        assertTrue(ForwardRules.isAllowedAddress(null, false))
    }
}