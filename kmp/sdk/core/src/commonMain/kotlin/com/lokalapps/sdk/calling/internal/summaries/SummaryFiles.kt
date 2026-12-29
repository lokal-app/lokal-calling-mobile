package com.lokalapps.sdk.calling.internal.summaries

/** The five file operations the store needs. Only [read] throws. */
internal interface SummaryFiles {
    /**
     * The file's text, or null when there is none. Throws [SummaryFilesUnavailable] when storage can't be read right
     * now: the file may be there, so nothing is dropped for it.
     */
    suspend fun read(name: String): String?

    /** Saves [text] as [name], replacing what was there. False when it wasn't saved. */
    suspend fun write(name: String, text: String): Boolean

    /** True when the file is gone, also when it was never there. */
    suspend fun delete(name: String): Boolean

    /** The name of every file in the folder. */
    suspend fun names(): Set<String>

    /** Removes every file. True when none is left. */
    suspend fun clear(): Boolean
}

/** Storage can't be read right now. A file that seems missing may be there. */
internal class SummaryFilesUnavailable : Exception("Storage can't be read right now.")
