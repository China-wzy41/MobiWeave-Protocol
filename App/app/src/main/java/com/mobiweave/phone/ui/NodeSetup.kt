package com.mobiweave.phone.ui

import com.mobiweave.phone.protocol.GroupConfig

internal object NodeSetup {
    fun slots(role: Int) = when (role) {
        GroupConfig.ROLE_LEADER -> listOf(GroupConfig.SLOT_A)
        GroupConfig.ROLE_MEMBER -> listOf(GroupConfig.SLOT_C, GroupConfig.SLOT_B)
        else -> emptyList()
    }

    fun canCreate(role: Int) = role == GroupConfig.ROLE_LEADER

    fun showCreate(role: Int, board: GroupConfig?) =
        canCreate(role) && board?.role != GroupConfig.ROLE_MEMBER

    fun parseId(text: String): Long? = text.takeIf { it.matches(Regex("[0-9a-fA-F]{16}")) }
        ?.toULongOrNull(16)?.toLong()?.takeUnless { it == 0L }

    fun valid(config: GroupConfig) = config.groupId != 0L && config.slot in slots(config.role)

    fun canPublish(role: Int, board: GroupConfig?, draft: GroupConfig?, session: V2Ui) =
        canCreate(role) && board != null && board == draft && board.role == role &&
            session.active && session.bound && session.role == role && session.groupId == board.groupId
}
