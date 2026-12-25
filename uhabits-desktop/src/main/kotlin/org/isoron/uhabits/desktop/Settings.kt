package org.isoron.uhabits.desktop

import org.isoron.uhabits.core.models.HabitList
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Properties

/** Small settings file (`config.properties`) kept next to the database. */
class Settings(dbPath: Path) {
    private val file: Path = dbPath.resolveSibling("config.properties")

    private fun load(): Properties {
        val props = Properties()
        if (Files.exists(file)) Files.newInputStream(file).use { props.load(it) }
        return props
    }

    private fun store(props: Properties) {
        Files.createDirectories(file.parent)
        Files.newOutputStream(file).use { props.store(it, "My Habits desktop settings") }
    }

    /** The folder to sync through, or null when there is none or the server is used instead. */
    fun savedFolder(): Path? {
        val props = load()
        if (props.getProperty("syncWith") == "server") return null
        return props.getProperty("syncFolder")?.let { Paths.get(it) }
    }

    fun saveFolder(folder: Path) {
        store(
            load().apply {
                setProperty("syncFolder", folder.toAbsolutePath().toString())
                setProperty("syncWith", "folder")
            }
        )
    }

    /** Address and password of the server to sync through, or null when it is not in use. */
    fun savedServer(): Pair<String, String>? {
        val props = load()
        if (props.getProperty("syncWith") != "server") return null
        val address = props.getProperty("serverAddress") ?: return null
        return address to props.getProperty("serverPassword", "")
    }

    fun saveServer(address: String, password: String) {
        store(
            load().apply {
                setProperty("serverAddress", address)
                setProperty("serverPassword", password)
                setProperty("syncWith", "server")
            }
        )
    }

    /** Interface zoom (1.0 = normal), changed with Ctrl+scroll or Ctrl +/-. */
    var zoom: Float
        get() = load().getProperty("zoom")?.toFloatOrNull()?.coerceIn(0.6f, 2.5f) ?: 1f
        set(value) = store(load().apply { setProperty("zoom", value.toString()) })

    /** How the list is sorted. */
    var primaryOrder: HabitList.Order
        get() = order("primaryOrder", HabitList.Order.BY_POSITION)
        set(value) = store(load().apply { setProperty("primaryOrder", value.name) })

    /** Breaks ties of [primaryOrder]. */
    var secondaryOrder: HabitList.Order
        get() = order("secondaryOrder", HabitList.Order.BY_NAME_ASC)
        set(value) = store(load().apply { setProperty("secondaryOrder", value.name) })

    private fun order(key: String, fallback: HabitList.Order): HabitList.Order {
        val name = load().getProperty(key)
        return HabitList.Order.entries.firstOrNull { it.name == name } ?: fallback
    }

    /** True once the user chose to use the app without a sync folder. */
    var skippedSync: Boolean
        get() = load().getProperty("skippedSync") == "true"
        set(value) = store(load().apply { setProperty("skippedSync", value.toString()) })
}
