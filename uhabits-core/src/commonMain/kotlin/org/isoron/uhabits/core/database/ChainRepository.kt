package org.isoron.uhabits.core.database

import org.isoron.platform.io.Database
import org.isoron.platform.io.query
import org.isoron.platform.io.run
import org.isoron.uhabits.core.models.Chain
import org.isoron.uhabits.core.sync.SyncRepository

class ChainRepository(private val db: Database, private val sync: SyncRepository? = null) {
    fun findAll(): List<Chain> {
        val result = mutableListOf<Chain>()
        db.query("select uuid, name, one_step from Chains order by name, uuid") {
            result.add(Chain(it.getText(0), it.getText(1), it.getInt(2) != 0))
        }
        return result
    }

    fun find(uuid: String): Chain? = findAll().firstOrNull { it.uuid == uuid }

    /** Adds the chain, or replaces the one with the same uuid. */
    fun save(chain: Chain) {
        db.run("insert or replace into Chains(uuid, name, one_step) values (?, ?, ?)") {
            bindText(1, chain.uuid)
            bindText(2, chain.name)
            bindInt(3, if (chain.oneStepAtATime) 1 else 0)
        }
        sync?.touchChain(chain.uuid)
    }

    /** Removes the chain only. Its habits stay and are no longer in a chain. */
    fun delete(uuid: String) {
        sync?.deleteChain(uuid)
        db.run("delete from Chains where uuid = ?") { bindText(1, uuid) }
    }
}
