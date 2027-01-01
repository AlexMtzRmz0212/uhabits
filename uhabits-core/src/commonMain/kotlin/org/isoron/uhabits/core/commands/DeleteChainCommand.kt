package org.isoron.uhabits.core.commands

import org.isoron.uhabits.core.database.ChainRepository
import org.isoron.uhabits.core.models.HabitList

/** Removes a chain. Its habits stay, as habits outside a chain. */
data class DeleteChainCommand(
    val chainRepository: ChainRepository,
    val habitList: HabitList,
    val uuid: String
) : Command {
    override fun run() {
        val steps = habitList.filter { it.chain == uuid }
        for (habit in steps) {
            habit.chain = ""
            habit.chainPosition = 0
            habit.chainWait = 0
        }
        if (steps.isNotEmpty()) habitList.update(steps)
        chainRepository.delete(uuid)
    }
}
