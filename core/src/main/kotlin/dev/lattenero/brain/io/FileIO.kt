package dev.lattenero.brain.io

import java.nio.file.Files
import java.nio.file.Path

/** The filesystem edge: every blocking file call becomes a value-level result. */
object FileIO {
    fun readString(path: Path): Result<String> =
        runCatching { Files.readString(path) }

    fun deleteRecursively(path: Path): Result<Boolean> =
        runCatching { path.toFile().deleteRecursively() }
}
