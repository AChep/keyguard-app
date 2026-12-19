package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.feature.editor.OwnershipState
import com.artemchep.keyguard.platform.parcelize.LeParcelable
import com.artemchep.keyguard.platform.parcelize.LeParcelize

// Android restores the original Parcelable class by name from saved screen state.
typealias SendOwnershipData = SendAddOwnershipData

@kotlinx.serialization.Serializable
@LeParcelize
data class SendAddOwnershipData(override val accountId: String?) :
    LeParcelable,
    OwnershipState
