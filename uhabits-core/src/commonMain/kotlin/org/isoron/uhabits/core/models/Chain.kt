package org.isoron.uhabits.core.models

import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * A routine made of habits done one after another. The habits point to their chain through
 * [Habit.chain] and are ordered by [Habit.chainPosition]; they keep their own type and history. A
 * habit that points to a chain that does not exist is not in a chain.
 */
data class Chain(
    val uuid: String = newUuid(),
    val name: String = "",
    /** Whether the list shows only the current step instead of every step. */
    val oneStepAtATime: Boolean = false
) {
    companion object {
        @OptIn(ExperimentalUuidApi::class)
        private fun newUuid() = Uuid.random().toHexString()
    }
}
