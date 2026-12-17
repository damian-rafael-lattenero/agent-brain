package dev.lattenero.brain.config

import dev.lattenero.brain.io.FileIO
import dev.lattenero.brain.json.JsonValues
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale

private const val CONFIG_UNREADABLE_LINE = "config unreadable: %s (%s)"
private const val CONFIG_INVALID_JSON_LINE = "config is not valid JSON: %s (%s)"

class ConfigException(message: String) : RuntimeException(message)

/** Environment over JSON over declared default, one reader per declared type. */
private class ConfigReader(
    private val env: Map<String, String>,
    private val file: JsonObject,
) {
    fun text(name: String): String =
        env[envKey(name)]
            ?: file[name]?.let {
                JsonValues.stringOrNull(it)
                    ?: invalid("$name expects a string in config.json, got $it")
            }
            ?: Config.TEXT_DEFAULTS[name]
            ?: invalid("no text default for $name")

    fun integer(name: String): Int =
        env[envKey(name)]?.let { raw ->
            raw.trim().toIntOrNull() ?: invalid("${envKey(name)} expects an integer, got '$raw'")
        }
            ?: file[name]?.let {
                JsonValues.intOrNull(it)
                    ?: invalid("$name expects an integer in config.json, got $it")
            }
            ?: Config.INT_DEFAULTS[name]
            ?: invalid("no integer default for $name")

    fun flag(name: String): Boolean =
        env[envKey(name)]?.let { raw -> envFlag(name, raw) }
            ?: file[name]?.let {
                JsonValues.booleanOrNull(it)
                    ?: invalid("$name expects true or false in config.json, got $it")
            }
            ?: Config.BOOLEAN_DEFAULTS[name]
            ?: invalid("no boolean default for $name")

    private fun envFlag(name: String, raw: String): Boolean = when (raw.trim().lowercase()) {
        "1", "true", "yes", "on" -> true
        "0", "false", "no", "off" -> false
        else -> invalid("${envKey(name)} expects true or false, got '$raw'")
    }

    private fun envKey(name: String): String = Config.ENV_PREFIX + name.uppercase()

    private fun invalid(message: String): Nothing = throw ConfigException(message)
}

/**
 * THE single source of agent-brain paths and knobs (ADR-002).
 *
 * One immutable object built once at startup and passed by constructor to
 * every component; tests build their own, subprocesses receive the same
 * values through `AB_*` environment variables (the only contract black-box
 * tests rely on). Resolution order per knob: `AB_<NAME>` env > config.json >
 * [DEFAULTS]. An unknown key in config.json fails loudly: a typo in a knob
 * name must not degrade into a silently applied default. Values with a closed
 * domain fail loudly too — `bus_transport` must name a real transport, a typo
 * would silently degrade into the file transport. Secrets
 * (OPENCODE_API_KEY, or the deprecated GLM_API_KEY) are environment-only on
 * purpose and never land in the file.
 */
/** OpenCode's Qwen embeddings: a first-class provider, not a renamed z.ai GLM. */
data class OpencodeConfig(
    val baseUrl: String = "https://opencode.ai/inference/go/openai/v1",
    val model: String = "qwen3-embedding-8b",
    val apiKey: String = "",
)

data class Config(
    val base: Path,
    val configPath: Path,
    val pgUrl: String,
    val pgUser: String,
    val pgPassword: String,
    val httpHost: String,
    val httpPort: Int,
    val embedProvider: String,
    val embedDim: Int,
    val embedBatch: Int,
    val ollamaBaseUrl: String,
    val ollamaModel: String,
    val glmBaseUrl: String,
    val glmModel: String,
    val glmApiKey: String,
    val opencode: OpencodeConfig = OpencodeConfig(),
    val chatProvider: String,
    val chatModel: String,
    val chatBaseUrl: String,
    val chatApiKey: String,
    val glmChatModel: String,
    val chatTimeoutS: Int,
    val judgeProvider: String,
    val judgeBaseUrl: String,
    val judgeModel: String,
    val judgeApiKey: String,
    val judgeTimeoutS: Int,
    val memoryWorker: Boolean,
    val memoryPollMs: Int,
    val memoryHalfLifeDays: Int,
    val extractionConcurrency: Int,
    val httpTimeoutS: Int,
    /** The READ path's per-call embed deadline: interactive callers cannot outlive a slow provider. */
    val readTimeoutS: Int,
    val busTransport: String,
    val busPollMs: Int,
    val indexDocConcurrency: Int,
    val ragContext: Boolean,
    val ragQuestions: Boolean,
    val ragContextConcurrency: Int,
    val ragContextPerMinute: Int,
    /** Runs the OR-lexeme leg on every production query (measured +5 canonical target). */
    val ragRelaxedLexical: Boolean = false,
    /** Chunks each retrieval leg may propose before selection; 0 = tie to k (the old behavior). */
    val ragRetrievalDepth: Int = 0,
    /** The second stage: listwise | cross | cross_then_listwise. */
    val ragRerankStage: String = "listwise",
    /** The cross-encoder's candidate window before it selects k. */
    val ragCrossDepth: Int = 20,
    /** The ONNX artifact directory, relative to [base] unless absolute. */
    val ragCrossModel: String = "models/bge-reranker-base",
    val ragCrossMaxTokens: Int = 512,
    val ragCrossThreads: Int = 4,
    val embedConcurrency: Int,
    val embedBreakerFailures: Int,
    val embedBreakerResetS: Int,
    val kafkaBootstrap: String,
    val kafkaTopic: String,
    val kafkaGroup: String,
    val kafkaPartitions: Int,
) {
    val opencodeBaseUrl: String get() = opencode.baseUrl
    val opencodeModel: String get() = opencode.model
    val opencodeApiKey: String get() = opencode.apiKey

    val stateDir: Path get() = base.resolve("state")
    val logDir: Path get() = base.resolve("logs")
    val busFile: Path get() = base.resolve("bus-events.jsonl")
    val corpusFile: Path get() = base.resolve("corpus.txt")

    /** The cross-encoder artifacts: an absolute knob stands, a relative one resolves under [base]. */
    fun crossModelPath(): Path = Paths.get(ragCrossModel).let { if (it.isAbsolute) it else base.resolve(it) }

    /** The effective knobs with secrets redacted, for /health and the CLI. */
    fun snapshot(): JsonObject = buildJsonObject {
        put("base", base.toString())
        put("config_path", configPath.toString())
        put("pg_url", pgUrl)
        put("pg_user", pgUser)
        put("pg_password_set", pgPassword.isNotEmpty())
        put("http", "$httpHost:$httpPort")
        put("embed_provider", embedProvider)
        put("embed_dim", embedDim)
        put("embed_batch", embedBatch)
        putJsonObject("ollama") {
            put("base_url", ollamaBaseUrl)
            put("model", ollamaModel)
        }
        putJsonObject("glm") {
            put("base_url", glmBaseUrl)
            put("model", glmModel)
            put("chat_model", glmChatModel)
            put("key_set", glmApiKey.isNotEmpty())
        }
        putJsonObject("opencode") {
            put("base_url", opencodeBaseUrl)
            put("model", opencodeModel)
            put("key_set", opencodeApiKey.isNotEmpty())
        }
        putJsonObject("chat") {
            put("provider", chatProvider)
            put("model", chatModel)
        }
        put("memory_worker", memoryWorker)
        put("bus_transport", busTransport)
        putJsonObject("kafka") {
            put("bootstrap", kafkaBootstrap)
            put("topic", kafkaTopic)
            put("group", kafkaGroup)
        }
        put("bus_poll_ms", busPollMs)
        put("rag_context", ragContext)
        put("rag_questions", ragQuestions)
        put("rag_relaxed_lexical", ragRelaxedLexical)
        put("rag_retrieval_depth", ragRetrievalDepth)
        put("rag_rerank_stage", ragRerankStage)
        put("rag_cross_depth", ragCrossDepth)
        put("rag_cross_model", ragCrossModel)
        put("rag_cross_max_tokens", ragCrossMaxTokens)
        put("rag_cross_threads", ragCrossThreads)
        put("rag_context_concurrency", ragContextConcurrency)
        put("rag_context_per_minute", ragContextPerMinute)
        put("bus_file", busFile.toString())
        put("corpus_file", corpusFile.toString())
    }

    companion object {
        const val ENV_PREFIX = "AB_"
        const val MIGRATION_LOCK_ID = 727001L

        /** The transports the bus accepts (the [dev.lattenero.brain.bus.BusPipeline] switch). */
        const val BUS_TRANSPORT_FILE = "file"
        const val BUS_TRANSPORT_KAFKA = "kafka"
        val BUS_TRANSPORTS: Set<String> = setOf(BUS_TRANSPORT_FILE, BUS_TRANSPORT_KAFKA)

        /** The read path's embed deadline knob: env AB_READ_TIMEOUT_S over config.json over 20 s. */
        const val READ_TIMEOUT_S = "read_timeout_s"

        val TEXT_DEFAULTS: Map<String, String> = linkedMapOf(
            "pg_url" to "jdbc:postgresql://127.0.0.1:5433/agent_brain",
            "pg_user" to "brain",
            "pg_password" to "brain",
            "http_host" to "127.0.0.1",
            "embed_provider" to "ollama",
            "ollama_base_url" to "http://127.0.0.1:11434",
            "ollama_model" to "nomic-embed-text",
            "glm_base_url" to "https://api.z.ai/api/paas/v4",
            "glm_model" to "embedding-3",
            "opencode_base_url" to "https://opencode.ai/inference/go/openai/v1",
            "opencode_model" to "qwen3-embedding-8b",
            "chat_provider" to "ollama", // ollama | glm | openai | fake
            "chat_model" to "qwen2.5:1.5b",
            "chat_base_url" to "", // openai shape: blank = unused by ollama/glm
            "glm_chat_model" to "glm-5.3-flash",
            "judge_provider" to "", // blank = same chat as the extractor
            "judge_base_url" to "", // blank = the provider's own default
            "judge_model" to "",
            "bus_transport" to "file",
            "kafka_bootstrap" to "127.0.0.1:19092",
            "kafka_topic" to "agent-brain.bus",
            "kafka_group" to "agent-brain",
            "rag_rerank_stage" to "listwise", // listwise | cross | cross_then_listwise
            "rag_cross_model" to "models/bge-reranker-base",
        )

        val INT_DEFAULTS: Map<String, Int> = linkedMapOf(
            "http_port" to 8765,
            "embed_dim" to 768,
            "embed_batch" to 32,
            // 240: a capped giant-chunk generation measures 90-130 s —
            // 120 left zero headroom and opened the breaker on every replay.
            "chat_timeout_s" to 240,
            "judge_timeout_s" to 120,
            "memory_poll_ms" to 2000,
            "memory_half_life_days" to 30,
            // turns extracted at a time; the chat runner is ONE ollama process.
            "extraction_concurrency" to 1,
            "http_timeout_s" to 60,
            "bus_poll_ms" to 500,
            "index_doc_concurrency" to 2,
            "rag_retrieval_depth" to 0,
            // The cross-encoder window: 20 candidates, the measured dev ceiling.
            "rag_cross_depth" to 20,
            "rag_cross_max_tokens" to 512,
            // The session's intra-op threads; one inference runs at a time.
            "rag_cross_threads" to 4,
            // one in-flight call: a remote judge provider raises this in config.json.
            "rag_context_concurrency" to 1,
            // 0 = unbounded; the remote provider's measured per-minute admission cap.
            "rag_context_per_minute" to 0,
            "embed_concurrency" to 2,
            "embed_breaker_failures" to 5,
            "embed_breaker_reset_s" to 30,
            "kafka_partitions" to 3,
            READ_TIMEOUT_S to 20,
        )

        val BOOLEAN_DEFAULTS: Map<String, Boolean> = linkedMapOf(
            "memory_worker" to true,
            "rag_context" to false,
            "rag_questions" to false,
            "rag_relaxed_lexical" to false,
        )

        val DEFAULT_KEYS: Set<String> =
            TEXT_DEFAULTS.keys + INT_DEFAULTS.keys + BOOLEAN_DEFAULTS.keys

        fun load(
            env: Map<String, String> = System.getenv(),
            home: Path = Paths.get(System.getProperty("user.home")),
        ): Config {
            val base = env["AB_BASE"]?.let(Paths::get) ?: home.resolve(".zcode").resolve("agent-brain")
            val configPath = env["AB_CONFIG"]?.let(Paths::get) ?: base.resolve("config.json")
            val fileCfg = readFile(configPath)
            requireKnownKeys(configPath, fileCfg)
            return configFrom(base, configPath, env, fileCfg)
        }

        private fun configFrom(
            base: Path,
            configPath: Path,
            env: Map<String, String>,
            fileCfg: JsonObject,
        ): Config = assemble(base, configPath, env, ConfigReader(env, fileCfg))

        /** The keys resolved once: secrets never land in the file, and the chat falls back to the judge. */
        private data class ApiKeys(val judge: String, val chat: String, val opencode: String, val glm: String)

        private fun apiKeys(env: Map<String, String>, base: Path): ApiKeys {
            fun secret(name: String): String = env[name]?.trim().takeUnless { it.isNullOrEmpty() }.orEmpty()
            val judge = secret("JUDGE_API_KEY").ifBlank { judgeKeyFile(base) }
            return ApiKeys(
                judge = judge,
                chat = secret("OPENAI_API_KEY").ifBlank { judge },
                opencode = opencodeKey(env),
                glm = env["GLM_API_KEY"] ?: env["ZAI_API_KEY"] ?: "",
            )
        }

        private fun assemble(
            base: Path,
            configPath: Path,
            env: Map<String, String>,
            reader: ConfigReader,
        ): Config {
            val str: (String) -> String = reader::text
            val int: (String) -> Int = reader::integer
            val bool: (String) -> Boolean = reader::flag
            val keys = apiKeys(env, base)
            return Config(
                base = base,
                readTimeoutS = int(READ_TIMEOUT_S),
                configPath = configPath,
                pgUrl = str("pg_url"),
                pgUser = str("pg_user"),
                pgPassword = str("pg_password"),
                httpHost = str("http_host"),
                httpPort = int("http_port"),
                embedProvider = str("embed_provider"),
                embedDim = int("embed_dim"),
                embedBatch = int("embed_batch"),
                ollamaBaseUrl = str("ollama_base_url"),
                ollamaModel = str("ollama_model"),
                glmBaseUrl = str("glm_base_url"),
                glmModel = str("glm_model"),
                glmApiKey = keys.glm,
                opencode = OpencodeConfig(str("opencode_base_url"), str("opencode_model"), keys.opencode),
                chatProvider = str("chat_provider"),
                chatModel = str("chat_model"),
                chatBaseUrl = str("chat_base_url"),
                chatApiKey = keys.chat,
                glmChatModel = str("glm_chat_model"),
                chatTimeoutS = int("chat_timeout_s"),
                judgeProvider = str("judge_provider"),
                judgeBaseUrl = str("judge_base_url"),
                judgeModel = str("judge_model"),
                judgeApiKey = keys.judge,
                judgeTimeoutS = int("judge_timeout_s"),
                memoryWorker = bool("memory_worker"),
                memoryPollMs = int("memory_poll_ms"),
                memoryHalfLifeDays = int("memory_half_life_days"),
                extractionConcurrency = int("extraction_concurrency"),
                httpTimeoutS = int("http_timeout_s"),
                busTransport = validTransport(str("bus_transport")),
                busPollMs = int("bus_poll_ms"),
                indexDocConcurrency = int("index_doc_concurrency"),
                ragContext = bool("rag_context"),
                ragQuestions = bool("rag_questions"),
                ragRelaxedLexical = bool("rag_relaxed_lexical"),
                ragRetrievalDepth = int("rag_retrieval_depth"),
                ragRerankStage = str("rag_rerank_stage"), ragCrossDepth = int("rag_cross_depth"),
                ragCrossModel = str("rag_cross_model"), ragCrossMaxTokens = int("rag_cross_max_tokens"),
                ragCrossThreads = int("rag_cross_threads"),
                ragContextConcurrency = int("rag_context_concurrency"),
                ragContextPerMinute = int("rag_context_per_minute"),
                embedConcurrency = int("embed_concurrency"),
                embedBreakerFailures = int("embed_breaker_failures"),
                embedBreakerResetS = int("embed_breaker_reset_s"),
                kafkaBootstrap = str("kafka_bootstrap"),
                kafkaTopic = str("kafka_topic"),
                kafkaGroup = str("kafka_group"),
                kafkaPartitions = int("kafka_partitions"),
            )
        }

        /** An unknown config key is a typo, not a silent default: fail loudly naming the allowed set. */
        private fun requireKnownKeys(configPath: Path, fileCfg: JsonObject) {
            val unknown = (fileCfg.keys - DEFAULT_KEYS).sorted()
            if (unknown.isEmpty()) return
            throw ConfigException(
                "unknown keys in $configPath: ${unknown.joinToString()} " +
                    "(known: ${DEFAULT_KEYS.sorted().joinToString()})",
            )
        }

        /** OPENCODE_API_KEY is the account's real name; GLM_API_KEY is the deprecated z.ai alias. */
        private fun opencodeKey(env: Map<String, String>): String =
            (env["OPENCODE_API_KEY"] ?: env["GLM_API_KEY"] ?: env["ZAI_API_KEY"]).orEmpty()

        /** `bus_transport` selects a real transport; anything else fails loudly naming the key and the valid values. */
        private fun validTransport(value: String): String {
            if (value !in BUS_TRANSPORTS) {
                throw ConfigException("bus_transport must be ${BUS_TRANSPORTS.joinToString(" | ")}, got '$value'")
            }
            return value
        }

        /**
         * The durable judge key (env first, then base/judge-api-key): the store a plist rewrite
         * cannot lose (16/11 measured: the plist envs vanished in a deploy and the judge silently
         * fell back to the primary chat). The chat key rides the same relay: its own env, else this.
         */
        private fun judgeKeyFile(base: Path): String {
            val keyFile = base.resolve("judge-api-key")
            return if (Files.exists(keyFile)) Files.readString(keyFile).trim() else ""
        }

        private fun readFile(path: Path): JsonObject {
            if (!Files.exists(path)) return JsonObject(emptyMap())
            val element = parseJson(readText(path), path)
            return JsonValues.objectOrNull(element)
                ?: throw ConfigException("config must be a JSON object: $path")
        }

        private fun readText(path: Path): String =
            FileIO.readString(path).getOrElse { e ->
                throw ConfigException(CONFIG_UNREADABLE_LINE.format(Locale.ROOT, path, e.message))
            }

        private fun parseJson(text: String, path: Path): JsonElement =
            JsonValues.parse(text).getOrElse { e ->
                throw ConfigException(CONFIG_INVALID_JSON_LINE.format(Locale.ROOT, path, e.message))
            }
    }
}
