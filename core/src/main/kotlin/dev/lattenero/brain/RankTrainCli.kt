package dev.lattenero.brain

import dev.lattenero.brain.rag.ListwiseRanker
import dev.lattenero.brain.rag.PairwiseTrainer
import dev.lattenero.brain.rag.RankerDatasetReader
import dev.lattenero.brain.rag.RankerModel
import kap.catchingResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

private const val RANK_TRAIN_FAIL_PREFIX = "rank-train: "

private sealed interface RankTrainFailure {
    val cause: Throwable

    fun <R> fold(expected: (Expected) -> R, unexpected: (Unexpected) -> R): R

    data class Expected(override val cause: Exception) : RankTrainFailure {
        override fun <R> fold(expected: (Expected) -> R, unexpected: (Unexpected) -> R): R = expected(this)
    }

    data class Unexpected(override val cause: Throwable) : RankTrainFailure {
        override fun <R> fold(expected: (Expected) -> R, unexpected: (Unexpected) -> R): R = unexpected(this)
    }
}

@Suppress("TooGenericExceptionCaught")
private fun classifyRankTrainFailure(error: Throwable): RankTrainFailure = try {
    throw error
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (e: IOException) {
    RankTrainFailure.Expected(e)
} catch (e: SerializationException) {
    RankTrainFailure.Expected(e)
} catch (e: IllegalArgumentException) {
    RankTrainFailure.Expected(e)
} catch (e: Throwable) {
    RankTrainFailure.Unexpected(e)
}

private val rankJson = Json { prettyPrint = true }

/**
 * `rank-train --out MODEL.json REPORT.json...`: train the pairwise listwise
 * ranker from spent eval reports only. The caller supplies the reports, so
 * dev and the untouched verifier can never enter by accident.
 */
fun rankTrain(args: List<String>): Int {
    val outIndex = args.indexOf("--out")
    if (outIndex < 0 || outIndex + 1 >= args.size) {
        println("rank-train: --out MODEL.json is required")
        return EXIT_FAIL
    }
    val out = Path.of(args[outIndex + 1])
    val reports = args.filterIndexed { index, _ -> index != outIndex && index != outIndex + 1 }
        .map { Path.of(it) }
    val missing = reports.filterNot { Files.isRegularFile(it) }
    return if (reports.isEmpty() || missing.isNotEmpty()) {
        println("rank-train: report files missing or none supplied: $missing")
        EXIT_FAIL
    } else {
        trainingExit(out, reports)
    }
}

private fun trainingExit(out: Path, reports: List<Path>): Int =
    catchingResult { train(out, reports) }.fold(
        onSuccess = { it },
        onFailure = { error ->
            classifyRankTrainFailure(error).fold(
                expected = { e ->
                    println(RANK_TRAIN_FAIL_PREFIX + e.cause.message)
                    EXIT_FAIL
                },
                unexpected = { e -> throw e.cause },
            )
        },
    )

private fun train(out: Path, reports: List<Path>): Int {
    val dataset = RankerDatasetReader.fromReports(reports)
    val split = PairwiseTrainer.split(dataset.pairs)
    if (split.training.isEmpty() || split.validation.isEmpty()) {
        println(
            "rank-train: split needs both partitions, got " +
                "training=${split.training.size} validation=${split.validation.size}",
        )
        return EXIT_FAIL
    }
    val model = PairwiseTrainer.train(dataset.pairs, dataset.sourceReports)
    Files.createDirectories(out.toAbsolutePath().parent)
    Files.writeString(out, rankJson.encodeToString(RankerModel.serializer(), model))
    val code = ListwiseRanker.parse(Files.readString(out)).fold(
        loaded = { EXIT_OK },
        rejected = { reason ->
            println("rank-train: wrote an invalid artifact: $reason")
            EXIT_FAIL
        },
    )
    println(
        "rank-train: pairs=${dataset.pairs.size} " +
            "trainingGroups=${model.receipt.trainingGroups} " +
            "validationGroups=${model.receipt.validationGroups} " +
            "validationAccuracy=${model.receipt.validationAccuracy} out=$out",
    )
    return code
}
