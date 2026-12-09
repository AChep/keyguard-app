package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO

interface PutAutofillKeyboardMoveToNextField : (Boolean) -> IO<Unit>
