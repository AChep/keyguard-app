package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey

/**
 * Returns the private keys of the vault that may decrypt an OpenPGP
 * message, such as an entry of a pass store: those of the GPG keys the
 * GPG agent and the GPG tools use, i.e. neither trashed nor archived.
 */
interface GetGpgDecryptionKeys : () -> IO<List<GpgOpenPgpPrivateKey>>
