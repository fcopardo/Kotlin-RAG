package rag.platform.jvm

import rag.BookFormat
import rag.BookFormats
import rag.BookReader
import rag.BookSource
import rag.RagException
import rag.ReadOptions
import rag.StructuredBook
import rag.embed.Embedder
import rag.extract.DocumentCharset
import rag.index.FolderFile
import rag.index.IndexResult
import rag.index.Indexer
import rag.platform.BookInput
import rag.search.EvalQuestion
import rag.search.Evaluation
import java.io.File

/*
 * The `java.io.File` overloads of core's API (SPEC §23, D11). Core itself takes a [BookInput] or a string path, so it
 * builds for any platform; on the JVM and Android these keep `File` callers as they were, with one import. This folder
 * is the one place in core where Java is allowed (checkCoreJava); in a multiplatform build it is the JVM source set.
 */

/** [this] as a [BookInput]: a folder, or the file; anything else is [RagException.BookUnreadable] ("Not a file"). */
fun File.bookInput(): BookInput = try {
    toBookInput()
} catch (e: IllegalArgumentException) {
    throw RagException.BookUnreadable("Not a file: $this", e)
}

fun BookSource.read(file: File, options: ReadOptions = ReadOptions()): StructuredBook = read(file.bookInput(), options)

fun BookSource.fingerprint(file: File): String? = fingerprint(file.bookInput())

fun BookReader.read(file: File, tocPages: Set<Int>? = null, options: ReadOptions = ReadOptions(tocPages = tocPages)): StructuredBook =
    read(file.bookInput(), tocPages, options)

fun BookReader.fingerprint(file: File): String = fingerprint(file.bookInput())

fun BookReader.sourceFor(file: File): BookSource = sourceFor(file.bookInput())

fun BookFormats.sniff(file: File): BookFormat = sniff(file.bookInput())

/** The SHA-256 of [file]'s bytes, as hex. */
fun Indexer.Companion.sha256(file: File): String = BookReader.sha256(file.bookInput())

fun Indexer.index(
    file: File,
    tocPages: Set<Int>? = null,
    reindex: Boolean = false,
    embedder: Embedder? = null,
    embedDim: Int = Indexer.DEFAULT_DIM,
    locationSize: Int = ReadOptions.DEFAULT_LOCATION_SIZE,
    language: String? = null,
    onBatch: (done: Int, total: Int) -> Unit = { _, _ -> },
): IndexResult = index(file.bookInput(), tocPages, reindex, embedder, embedDim, locationSize, language, onBatch)

fun Indexer.indexFolder(
    dir: File,
    reindex: Boolean = false,
    embedder: Embedder? = null,
    embedDim: Int = Indexer.DEFAULT_DIM,
    locationSize: Int = ReadOptions.DEFAULT_LOCATION_SIZE,
    language: String? = null,
    onFile: (FolderFile) -> Unit = {},
): List<FolderFile> = indexFolder(dir.path, reindex, embedder, embedDim, locationSize, language, onFile)

fun DocumentCharset.read(file: File): String = decode(file.readBytes())

/** Reads a JSON Lines file ([Evaluation.parse]). */
fun Evaluation.load(file: File): List<EvalQuestion> = parse(file.readText())
