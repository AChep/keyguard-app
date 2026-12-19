package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.common.service.editor.EditorDraftStore
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.AddSend
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetMarkdown
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.send.view.SendViewRouteFactory

class SendEditorDependencies(
    val drafts: EditorDraftStore,
    val getAccounts: GetAccounts,
    val getCanWrite: GetCanWrite,
    val confirmation: ConfirmationRouteFactory,
    val getProfiles: GetProfiles,
    val getCiphers: GetCiphers,
    val getSends: GetSends,
    val getMarkdown: GetMarkdown,
    val dateFormatter: DateFormatter,
    val addSend: AddSend,
    val sendViewRouteFactory: SendViewRouteFactory,
    val fileService: FileService,
)

fun org.koin.core.scope.Scope.sendEditorDependencies() = SendEditorDependencies(
    drafts = get(),
    getAccounts = get(),
    getCanWrite = get(),
    confirmation = get(),
    getProfiles = get(),
    getCiphers = get(),
    getSends = get(),
    getMarkdown = get(),
    dateFormatter = get(),
    addSend = get(),
    sendViewRouteFactory = get(),
    fileService = get(),
)
