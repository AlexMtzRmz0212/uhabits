plugins {
    kotlin("jvm")
    application
    alias(libs.plugins.ktlint.plugin)
}

kotlin {
    jvmToolchain(17)
}

application {
    mainClass.set("org.isoron.uhabits.mcp.MainKt")
    // The MCP library logs every request in detail; keep only what went wrong.
    applicationDefaultJvmArgs = listOf("-Dorg.slf4j.simpleLogger.defaultLogLevel=warn")
}

// The database migrations live in the core module. Bundle them so the server finds them on the
// classpath, as the desktop app does.
sourceSets {
    main {
        resources {
            srcDir("../uhabits-core/assets/main")
            exclude("fonts/**")
        }
    }
}

dependencies {
    implementation(project(":uhabits-core"))
    implementation(libs.mcp.server)
    implementation(libs.ktor.server.cio)
    implementation(libs.sqlite.jdbc)
    implementation(libs.postgresql)
    // sqlite-jdbc, Ktor and the MCP library log through SLF4J.
    runtimeOnly("org.slf4j:slf4j-simple:2.0.17")
    implementation(libs.kotlinx.coroutines.core.jvm)

    testImplementation(kotlin("test"))
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.embedded.postgres)
}

tasks.register("printClasspath") {
    val classpath = configurations.runtimeClasspath
    doLast { classpath.get().forEach { println(it.absolutePath) } }
}
