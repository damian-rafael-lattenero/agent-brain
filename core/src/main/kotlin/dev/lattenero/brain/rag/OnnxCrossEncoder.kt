package dev.lattenero.brain.rag

import ai.djl.Device
import ai.djl.Model
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer
import ai.djl.inference.Predictor
import ai.djl.ndarray.NDList
import ai.djl.ndarray.NDManager
import ai.djl.translate.Batchifier
import ai.djl.translate.Translator
import ai.djl.translate.TranslatorContext
import ai.djl.util.PairList
import kap.catchingResult
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.Executors

private const val INFERENCE_FAILED_LINE = "cross-encoder inference failed: %s"
private const val LOAD_FAILED_LINE = "cross-encoder model failed to load: %s"
private const val CROSS_ENCODER_NAME = "cross-encoder"
private const val INTRA_OP_OPTION = "intraOpNumThreads"
private const val INTER_OP_OPTION = "interOpNumThreads"
private const val INTER_OP_THREADS = "1"
private const val OPT_LEVEL_OPTION = "optLevel"
private const val OPT_LEVEL_VALUE = "ALL_OPT"

private fun crossEncoderError(error: Throwable): CrossEncoderException =
    classifyCrossEncoderFailure(error).fold(
        inference = {
            CrossEncoderException(INFERENCE_FAILED_LINE.format(Locale.ROOT, it.cause.message), it.cause)
        },
        load = {
            CrossEncoderException(LOAD_FAILED_LINE.format(Locale.ROOT, it.cause.message), it.cause)
        },
        unexpected = { throw it.cause },
    )

/**
 * The production cross-encoder: bge-reranker-base exported to int8 ONNX. The
 * DJL engine owns the session and exposes typed [NDList] tensors — the model's
 * float logits are parsed by the tensor API, never by an executable downcast.
 * The tokenizer and session load once; inference runs on one dedicated daemon
 * thread, and pairs pad to the batch's longest sequence, never to the cap.
 */
class OnnxCrossEncoder private constructor(
    private val tokenizer: HuggingFaceTokenizer,
    private val model: Model,
    private val predictor: Predictor<NDList, NDList>,
    private val manager: NDManager,
    private val dispatcher: ExecutorCoroutineDispatcher,
) : CrossEncoder, AutoCloseable {
    override suspend fun score(query: String, passages: List<String>): List<Double> =
        withContext(dispatcher) {
            if (passages.isEmpty()) return@withContext emptyList()
            infer(query, passages)
        }

    private fun infer(query: String, passages: List<String>): List<Double> {
        val pairs = PairList<String, String>()
        passages.forEach { pairs.add(query, it) }
        val encodings = tokenizer.batchEncode(pairs, true, false)
        val width = encodings.maxOf { it.ids.size }
        val ids = Array(encodings.size) { LongArray(width) }
        val masks = Array(encodings.size) { LongArray(width) }
        encodings.forEachIndexed { row, encoding ->
            encoding.ids.copyInto(ids[row])
            encoding.attentionMask.copyInto(masks[row])
        }
        val input = NDList(manager.create(ids), manager.create(masks))
        return try {
            val output = catchingResult { predictor.predict(input) }
                .getOrElse { error -> throw crossEncoderError(error) }
            try {
                catchingResult { output.singletonOrThrow().toFloatArray().map { it.toDouble() } }
                    .getOrElse { error -> throw crossEncoderError(error) }
            } finally {
                output.close()
            }
        } finally {
            input.close()
        }
    }

    override fun close() {
        dispatcher.close()
        predictor.close()
        model.close()
        tokenizer.close()
    }

    companion object {
        private const val ENGINE = "OnnxRuntime"

        /** The model's position limit; a larger value would index past the graph. */
        const val MAX_MODEL_TOKENS = 512

        /**
         * Loads the artifact pair from [modelDir]. A missing file is a config
         * error (the stage was enabled without its model): fail loudly at
         * startup, never degrade silently on every query.
         */
        fun load(modelDir: Path, maxTokens: Int, threads: Int): OnnxCrossEncoder {
            val modelFile = modelDir.resolve("model-int8.onnx")
            val tokenizerFile = modelDir.resolve("tokenizer.json")
            if (!Files.isRegularFile(modelFile) || !Files.isRegularFile(tokenizerFile)) {
                throw CrossEncoderException(
                    "cross-encoder artifacts missing under $modelDir (model-int8.onnx + tokenizer.json)",
                )
            }
            require(maxTokens in 1..MAX_MODEL_TOKENS) {
                "rag_cross_max_tokens must be 1..$MAX_MODEL_TOKENS, got $maxTokens"
            }
            require(threads > 0) { "rag_cross_threads must be positive, got $threads" }
            val tokenizer = HuggingFaceTokenizer.builder()
                .optTokenizerPath(tokenizerFile)
                .optTruncation(true)
                .optMaxLength(maxTokens)
                .build()
            val model = loadModel(modelFile, threads)
            val predictor = model.newPredictor(PairTranslator)
            // A dedicated daemon thread owns every inference: the session already
            // uses its intra-op threads, and sharing the IO pool would let two
            // queries stack their CPU work. The dispatcher is closed with the encoder.
            val dispatcher = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "cross-encoder").apply { isDaemon = true }
            }.asCoroutineDispatcher()
            return OnnxCrossEncoder(tokenizer, model, predictor, model.ndManager, dispatcher)
        }

        /** DJL's loader: the one place its checked failures become our value. */
        private fun loadModel(modelFile: Path, threads: Int): Model =
            catchingResult {
                Model.newInstance(CROSS_ENCODER_NAME, Device.cpu(), ENGINE).apply {
                    load(
                        modelFile,
                        null,
                        mapOf(
                            INTRA_OP_OPTION to threads.toString(),
                            INTER_OP_OPTION to INTER_OP_THREADS,
                            OPT_LEVEL_OPTION to OPT_LEVEL_VALUE,
                        ),
                    )
                }
            }.getOrElse { error -> throw crossEncoderError(error) }
    }
}

/** Identity translator: the stage owns the tensors, so no pre/post-processing rides. */
private object PairTranslator : Translator<NDList, NDList> {
    /** The stage already batches its pairs; DJL must not stack another dimension. */
    override fun getBatchifier(): Batchifier? = null

    override fun processInput(ctx: TranslatorContext, input: NDList): NDList = input

    override fun processOutput(ctx: TranslatorContext, list: NDList): NDList = list
}
