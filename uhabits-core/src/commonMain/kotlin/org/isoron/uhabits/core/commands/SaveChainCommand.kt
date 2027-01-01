package org.isoron.uhabits.core.commands

import org.isoron.uhabits.core.database.ChainRepository
import org.isoron.uhabits.core.models.Chain
import org.isoron.uhabits.core.models.Habit
import org.isoron.uhabits.core.models.HabitList

/**
 * Creates or changes a chain so that its steps are [steps], in that order. Habits that are no
 * longer listed leave the chain; archived ones stay, to come back when they are unarchived.
 */
data class SaveChainCommand(
    val chainRepository: ChainRepository,
    val habitList: HabitList,
    val chain: Chain,
    val steps: List<Habit>,
    /** The minutes to wait before each step. Null keeps what the steps have. */
    val waits: List<Int>? = null
) : Command {
    override fun run() {
        if (chainRepository.find(chain.uuid) != chain) chainRepository.save(chain)
        val changed = mutableListOf<Habit>()
        val ids = steps.map { it.id }.toSet()
        for (habit in habitList) {
            if (habit.chain == chain.uuid && habit.id !in ids && !habit.isArchived) {
                habit.chain = ""
                habit.chainPosition = 0
                habit.chainWait = 0
                changed.add(habit)
            }
        }
        for ((index, habit) in steps.withIndex()) {
            val wait = waits?.get(index) ?: habit.chainWait
            if (habit.chain != chain.uuid || habit.chainPosition != index || habit.chainWait != wait) {
                habit.chain = chain.uuid
                habit.chainPosition = index
                habit.chainWait = wait
                changed.add(habit)
            }
        }
        if (changed.isNotEmpty()) habitList.update(changed)
    }
}
