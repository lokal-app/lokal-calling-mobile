package com.lokalapps.sdk.calling.internal.summaries

import com.lokalapps.sdk.core.settings.SdkFile
import com.lokalapps.sdk.core.settings.SdkFiles

/**
 * The store's files, kept by Lokal Core's `SdkFiles` in the SDK's own folder: on this phone only, never in a backup,
 * and gone when the app is deleted. They outlive the process, so a summary waits through a restart.
 */
internal class CoreSummaryFiles : SummaryFiles {
    override suspend fun read(name: String): String? = when (val file = SdkFiles.read(FOLDER, name)) {
        is SdkFile.Found -> file.text
        SdkFile.NotStored -> null
        // As on an iPhone that hasn't been unlocked since it restarted. The file may well be there.
        SdkFile.Unavailable -> throw SummaryFilesUnavailable()
    }

    override suspend fun write(name: String, text: String): Boolean = SdkFiles.write(FOLDER, name, text)
    override suspend fun delete(name: String): Boolean = SdkFiles.delete(FOLDER, name)
    override suspend fun names(): Set<String> = SdkFiles.names(FOLDER)
    override suspend fun clear(): Boolean = SdkFiles.clear(FOLDER)

    private companion object {
        /** Never change it: an app update would lose the summaries its users have waiting. */
        const val FOLDER = "call-summaries"
    }
}
