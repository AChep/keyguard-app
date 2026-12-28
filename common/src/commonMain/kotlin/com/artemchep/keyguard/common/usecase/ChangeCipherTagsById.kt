package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO

interface ChangeCipherTagsById : (
    Map<String, List<String>>,
) -> IO<Unit> {
    /**
     * As [invoke], decided on the rows of the revisions [reads], by cipher id, as a screen
     * read them: a row of a native account written since is handed back.
     */
    fun withReads(
        cipherIdsToTags: Map<String, List<String>>,
        reads: Map<String, Long>,
    ): IO<Unit> = invoke(cipherIdsToTags)

    /**
     * As [withReads], for a dialog opened on the items with the tags [opened] that gives every
     * item the list it ends with. A row of a native account gets only the difference, the tags
     * added and taken out; the other rows get the whole list.
     */
    fun fromDialog(
        cipherIdsToTags: Map<String, List<String>>,
        opened: List<String>,
        reads: Map<String, Long>,
    ): IO<Unit> = withReads(cipherIdsToTags, reads)
}
