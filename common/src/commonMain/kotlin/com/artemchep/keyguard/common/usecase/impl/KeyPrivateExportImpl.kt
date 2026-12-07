package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.KeyPair
import com.artemchep.keyguard.common.service.dirs.DirsService
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.KeyPrivateExport
import com.artemchep.keyguard.util.io.writeText
import kotlin.time.Clock

class KeyPrivateExportImpl(
    private val dirsService: DirsService,
    private val dateFormatter: DateFormatter,
) : KeyPrivateExport {
    override fun invoke(
        parameter: KeyPair.KeyParameter,
    ): IO<String?> = ioEffect {
        val filePrefix = sshKeyFileName(parameter.type)
        val fileName = kotlin.run {
            val now = Clock.System.now()
            val dt = dateFormatter.formatDateTimeMachine(now)
            "${filePrefix}_$dt"
        }
        dirsService.saveToDownloads(fileName) { os ->
            os.writeText(parameter.ssh)
        }.bind()
    }
}
