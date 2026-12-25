package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.DCollection

/**
 * Gives a collection of a native account another name. The collection is as a screen read it: one
 * written since is handed back and nothing is written.
 */
interface RenameCollection : (DCollection, String) -> IO<Unit>
