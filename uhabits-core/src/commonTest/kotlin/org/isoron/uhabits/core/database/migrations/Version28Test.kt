package org.isoron.uhabits.core.database.migrations

import kotlinx.coroutines.test.runTest
import org.isoron.platform.io.Database
import org.isoron.platform.io.format
import org.isoron.platform.io.migrateTo
import org.isoron.platform.io.query
import org.isoron.platform.io.queryLong
import org.isoron.uhabits.core.BaseUnitTest
import kotlin.test.Test
import kotlin.test.assertEquals

class Version28Test : BaseUnitTest() {

    private lateinit var db: Database

    private suspend fun migrateTo(version: Int) {
        db.migrateTo(version) { v ->
            val path = "migrations/${format("%02d.sql", v)}"
            fileOpener.openResourceFile(path).lines().joinToString("\n")
        }
    }

    @Test
    fun testMigrateTo28AddsChainsAndLeavesHabitsOutOfThem() = runTest {
        db = openDatabaseResource("/databases/022.db")
        migrateTo(27)
        val habits = db.queryLong("select count(*) from Habits")
        migrateTo(28)
        db.query("select uuid, name, one_step from Chains") {}
        assertEquals(habits, db.queryLong("select count(*) from Habits where chain = '' and chain_position = 0"))
        assertEquals(0L, db.queryLong("select count(*) from Chains"))
    }
}
