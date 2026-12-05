package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.ArgbColor

interface PutAccountColorById : (
    Map<AccountId, ArgbColor>,
) -> IO<Unit>
