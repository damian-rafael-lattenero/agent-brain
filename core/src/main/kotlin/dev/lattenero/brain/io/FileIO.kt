package dev.lattenero.brain.io

import kotlinx.coroutines.CancellationException
import java.nio.charset.MalformedInputException
import java.nio.file.Files
import java.nio.file.Path

/** The outcome of reading one UTF-8 text file: text, invalid UTF-8 or another failure. */
sealed interface FileRead {
    fun <R> fold(
        read: (String) -> R,
        invalidUtf8: (MalformedInputException) -> R,
        failed: (Throwable) -> R,
    ): R

    data class Read(val text: String) : FileRead {
        override fun <R> fold(
            read: (String) -> R,
            invalidUtf8: (MalformedInputException) -> R,
            failed: (Throwable) -> R,
        ): R = read(text)
    }

    data class InvalidUtf8(val cause: MalformedInputException) : FileRead {
        override fun <R> fold(
            read: (String) -> R,
            invalidUtf8: (MalformedInputException) -> R,
            failed: (Throwable) -> R,
        ): R = invalidUtf8(cause)
    }

    data class Failed(val cause: Throwable) : FileRead {
        override fun <R> fold(
            read: (String) -> R,
            invalidUtf8: (MalformedInputException) -> R,
            failed: (Throwable) -> R,
        ): R = failed(cause)
    }
}

/** The filesystem edge: every blocking file call becomes a value-level result. */
object FileIO {
    fun readString(path: Path): Result<String> =
        runCatching { Files.readString(path) }

    @Suppress("TooGenericExceptionCaught") // edges classify every throwable; cancellation rethrows
    fun readUtf8(path: Path): FileRead = try {
        FileRead.Read(Files.readString(path))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: MalformedInputException) {
        FileRead.InvalidUtf8(e)
    } catch (e: Throwable) {
        FileRead.Failed(e)
    }

    fun deleteRecursively(path: Path): Result<Boolean> =
        runCatching { path.toFile().deleteRecursively() }
}
