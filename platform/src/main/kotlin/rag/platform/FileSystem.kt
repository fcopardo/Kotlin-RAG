package rag.platform

/** What a path names, without following a symbolic link. */
enum class EntryKind { FILE, FOLDER, LINK, OTHER }

/**
 * Read access to files and folders by string path (SPEC §23), for platforms that have a file system: the JVM, Android,
 * iOS. Paths are the platform's own (absolute or relative to the working folder); [child] builds them, so core never
 * joins paths by hand. Nothing here writes: the store writes through its own driver.
 */
interface FileSystem {
    /** What [path] is, without following a link; null when nothing is there. */
    fun kind(path: String): EntryKind?

    /** The names in [folder] (not paths), in no particular order; empty when [folder] isn't a readable folder. */
    fun list(folder: String): List<String>

    /** The path of [name] inside [folder]. */
    fun child(folder: String, name: String): String

    /** The last part of [path], e.g. `book.pdf` for `/books/book.pdf`. */
    fun name(path: String): String

    /** The file at [path] as a [BookInput] (its [BookInput.path] is [path]); it throws when there is no file there. */
    fun open(path: String): BookInput
}
