package com.mobiweave.phone.ui

import com.mobiweave.phone.protocol.GroupConfig
import org.junit.Assert.*
import org.junit.Test

class NodeSetupTest {
    private val leader = GroupConfig(7, GroupConfig.SLOT_A, GroupConfig.ROLE_LEADER)
    private val member = GroupConfig(7, GroupConfig.SLOT_C, GroupConfig.ROLE_MEMBER)
    private val session = V2Ui(active = true, bound = true, role = leader.role, groupId = 7)

    @Test fun memberCannotCreateOrUseSlotA() {
        assertFalse(NodeSetup.canCreate(member.role))
        assertTrue(NodeSetup.valid(member))
        assertTrue(NodeSetup.valid(member.copy(slot = GroupConfig.SLOT_B)))
        assertFalse(NodeSetup.valid(member.copy(slot = GroupConfig.SLOT_A)))
    }

    @Test fun hideCreateUntilRoleChangeIsConfirmed() {
        assertFalse(NodeSetup.showCreate(member.role, null))
        assertFalse(NodeSetup.showCreate(member.role, leader))
        assertFalse(NodeSetup.showCreate(leader.role, member))
        assertTrue(NodeSetup.showCreate(leader.role, null))
        assertTrue(NodeSetup.showCreate(leader.role, leader))
    }

    @Test fun leaderOnlyUsesA() {
        assertTrue(NodeSetup.canCreate(leader.role))
        assertTrue(NodeSetup.valid(leader))
        assertFalse(NodeSetup.valid(leader.copy(slot = GroupConfig.SLOT_B)))
        assertFalse(NodeSetup.valid(leader.copy(slot = GroupConfig.SLOT_C)))
    }

    @Test fun rejectInvalidInput() {
        listOf("", "1", "0000000000000000", "G000000000000000", "10000000000000000").forEach {
            assertNull(NodeSetup.parseId(it))
        }
        assertFalse(NodeSetup.valid(member.copy(groupId = 0)))
        assertFalse(NodeSetup.valid(member.copy(role = 9)))
    }

    @Test fun unsignedIdsRoundTrip() {
        assertEquals(7L, NodeSetup.parseId("0000000000000007"))
        assertEquals(-1L, NodeSetup.parseId("ffffffffffffffff"))
        assertEquals(Long.MIN_VALUE, NodeSetup.parseId(GroupConfig.hex(Long.MIN_VALUE)))
    }

    @Test fun publicationRequiresMatchingBoundLeader() {
        assertTrue(NodeSetup.canPublish(leader.role, leader, leader, session))
        assertFalse(NodeSetup.canPublish(member.role, leader, member, session))
        assertFalse(NodeSetup.canPublish(leader.role, member, leader, session))
        assertFalse(NodeSetup.canPublish(leader.role, leader, leader, session.copy(bound = false)))
        assertFalse(NodeSetup.canPublish(leader.role, leader, leader, session.copy(groupId = 8)))
        assertFalse(NodeSetup.canPublish(leader.role, leader, leader.copy(groupId = 8), session))
    }
}
