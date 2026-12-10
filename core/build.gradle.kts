plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.sqldelight)
    application
}

kotlin {
    jvmToolchain {
        languageVersion = JavaLanguageVersion.of(25)
        vendor = JvmVendorSpec.AMAZON
    }
    compilerOptions {
        allWarningsAsErrors = true
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.bundles.ktor.server)
    implementation(libs.bundles.ktor.client)
    implementation(libs.bundles.db)
    implementation(libs.sqldelight.jdbc.driver)
    implementation(libs.kafka.clients)
    implementation(libs.bundles.logging)
    implementation(libs.bundles.kap)
    implementation(libs.kap.fs)
    // The local cross-encoder: the DJL ONNX engine runs the int8 model through
    // its typed NDList API, the DJL tokenizer builds the pair inputs.
    implementation(libs.onnxruntime)
    implementation(libs.djl.api)
    implementation(libs.djl.tokenizers)
    implementation(libs.djl.onnxruntime)
    // The Meter SPI's exporter side (kap 5.4.0): the worker's cycle counters
    // ride the standard Meter and the Prometheus registry renders them into
    // the existing /metrics exposition.
    implementation(libs.kap.micrometer)
    implementation(libs.micrometer.registry.prometheus)
    implementation(libs.ktor.server.status.pages)
    ksp(libs.kap.ksp)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.assertj.core)
    testImplementation(libs.awaitility)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.kap.kotest)
    testImplementation(libs.kotest.property)
}

// Dry-run of the KAP builders: ./gradlew :core:kspKotlin -PkapDump
ksp {
    if (project.hasProperty("kapDump")) arg("kap.dump", "true")
}

// Compile-time checked SQL (P0 spike → docs/spike-sqldelight.md): the .sq
// queries parse under the PostgreSQL dialect at build time and generate typed
// functions under dev.lattenero.brain.db.sq. The .sq CREATE TABLE blocks are
// TYPING-ONLY — the runtime schema stays owned by db/Migrator (ADR-001:
// advisory-locked plain .sql files with the __EMBED_DIM__ renderer, which
// SQLDelight cannot express). No verifyMigrations, no .sqm: schema
// generation is simply never invoked.
sqldelight {
    databases {
        create("BrainDb") {
            packageName.set("dev.lattenero.brain.db.sq")
            // U5 fork dialect (~/Projects/sqldelight, branch damian): parses
            // pgvector's <=>, FILTER-without-OVER aggregates, the SELECT-level
            // WINDOW clause and CASE nullability. M5 (16/11): the fork lives
            // on Maven Central under the GitHub-verified kap namespace, so the
            // build resolves it like any dependency — no vendored copy.
            dialect("io.github.damian-rafael-lattenero:postgresql-dialect:2.4.1-brain2")
        }
    }
}

application {
    applicationName = "agent-brain"
    mainClass = "dev.lattenero.brain.MainKt"
    // The corpus is held in memory during a scan. `index` reads a handful of
    // docs, but `index-repos` walks whole repositories (the ZCode checkout is
    // ~150 MB of text), so 256m ran out of heap on the default repo set.
    // The ONNX Runtime JNI load is a restricted method on JDK 25: grant it
    // explicitly instead of riding a warning that a future JDK turns fatal.
    applicationDefaultJvmArgs = listOf("-Xmx768m", "-XX:+UseSerialGC", "--enable-native-access=ALL-UNNAMED")
}

val serviceEnv = mapOf(
    "AB_PG_URL" to System.getenv("AB_PG_URL"),
    "AB_PG_USER" to System.getenv("AB_PG_USER"),
    "AB_PG_PASSWORD" to System.getenv("AB_PG_PASSWORD"),
    "AB_OLLAMA_BASE_URL" to System.getenv("AB_OLLAMA_BASE_URL"),
    "AB_REQUIRE_SERVICES" to System.getenv("AB_REQUIRE_SERVICES"),
    "GLM_API_KEY" to System.getenv("GLM_API_KEY"),
).filterValues { it != null }.mapValues { it.value!! }

// The eval suites and the declared price table are versioned at the repo root
// (`evals/suites/*.json`, `evals/prices.json`) and shipped inside the jar, so
// a suite is a reviewable file and the CLI still finds it without a path.
tasks.processResources {
    from(project.rootDir.resolve("evals/suites")) { into("eval/suites") }
    from(project.rootDir.resolve("evals/prices.json")) { into("eval") }
}

fun Test.commonTestSetup() {
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = false
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    environment(serviceEnv)
}

// Unit + integration + e2e: the default `test` task excludes the black-box tiers.
tasks.test {
    useJUnitPlatform { excludeTags("bb-local", "bb-real") }
    commonTestSetup()
}

// Tier 4: real processes, real database, only the Telegram wire virtualized.
tasks.register<Test>("bbLocal") {
    description = "Black-box local tier: spawns the installed distribution against real services"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("bb-local") }
    commonTestSetup()
    dependsOn(tasks.installDist)
    val launcher = layout.buildDirectory.file("install/agent-brain/bin/agent-brain")
    systemProperty("ab.dist", launcher.get().asFile.absolutePath)
    environment("AB_REQUIRE_SERVICES", "1")
    outputs.upToDateWhen { false }
}

// Tier 5: drives and observes a real Telegram account over MTProto.
tasks.register<Test>("e2eReal") {
    description = "Black-box real tier: your Telegram account over MTProto (tools/e2e-real/driver.py)"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("bb-real") }
    commonTestSetup()
    systemProperty("ab.repoRoot", rootDir.absolutePath)
    listOf("AB_TG_API_ID", "AB_TG_API_HASH", "AB_TG_SESSION", "AB_TG_BOT", "AB_TG_TIMEOUT_S", "AB_E2E_PYTHON")
        .forEach { name -> System.getenv(name)?.let { environment(name, it) } }
    environment("AB_REQUIRE_SERVICES", "1")
    outputs.upToDateWhen { false }
}
