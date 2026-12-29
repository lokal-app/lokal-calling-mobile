package com.lokalapps.sdk.calling.internal.summaries

/** Keeps the files in memory, so they are lost with the process. */
internal class MemorySummaryFiles : SummaryFiles {
    private val texts = mutableMapOf<String, String>()

    override suspend fun read(name: String): String? = texts[name]

    override suspend fun write(name: String, text: String): Boolean {
        texts[name] = text
        return true
    }

    override suspend fun delete(name: String): Boolean {
        texts.remove(name)
        return true
    }

    override suspend fun names(): Set<String> = texts.keys.toSet()

    override suspend fun clear(): Boolean {
        texts.clear()
        return true
    }
}
