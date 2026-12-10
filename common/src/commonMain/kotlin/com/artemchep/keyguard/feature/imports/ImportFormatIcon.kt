package com.artemchep.keyguard.feature.imports

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.service.imports.ImportFormatId
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.ic_logo_bitwarden
import com.artemchep.keyguard.res.ic_logo_chromium
import com.artemchep.keyguard.res.ic_logo_dashlane
import com.artemchep.keyguard.res.ic_logo_enpass
import com.artemchep.keyguard.res.ic_logo_firefox
import com.artemchep.keyguard.res.ic_logo_keepassxc
import com.artemchep.keyguard.res.ic_logo_keeper
import com.artemchep.keyguard.res.ic_logo_keyguard
import com.artemchep.keyguard.res.ic_logo_lastpass
import com.artemchep.keyguard.res.ic_logo_nordpass
import com.artemchep.keyguard.res.ic_logo_onepassword
import com.artemchep.keyguard.res.ic_logo_onepassword_dark
import com.artemchep.keyguard.res.ic_logo_protonpass
import com.artemchep.keyguard.ui.icons.KeyguardWebsite
import org.jetbrains.compose.resources.DrawableResource

/**
 * The icon of an import format: the product's logo, or a generic icon
 * where there is none we can use.
 */
@Immutable
sealed interface ImportFormatIcon {
    /**
     * The product's logo. [darkRes] is drawn on a dark theme.
     */
    data class Logo(
        val res: DrawableResource,
        val darkRes: DrawableResource = res,
    ) : ImportFormatIcon

    data class Vector(
        val imageVector: ImageVector,
    ) : ImportFormatIcon
}

/*
 * Where the logos come from:
 * - Chromium: the Chromium repository, BSD-3;
 * - Firefox: mozilla.org, the Protocol design system;
 * - 1Password: 1password.com, the site icons;
 * - Dashlane: dashlane.com, the site icon;
 * - Enpass: enpass.io, the app icon;
 * - KeePassXC: the KeePassXC repository, LGPL-2;
 * - Keeper: keepersecurity.com, the app icon;
 * - LastPass: lastpass.com, the brand icon;
 * - NordPass: nordpass.com;
 * - Proton Pass: proton.me, the Pass icon.
 *
 * The Chrome format is the one of every Chromium-based browser, so
 * it gets the Chromium logo. Safari gets a generic browser icon, as
 * Apple's guidelines restrict the use of its app icons.
 */
internal val ImportFormatId.icon: ImportFormatIcon
    get() = when (this) {
        ImportFormatId.Chromium -> ImportFormatIcon.Logo(Res.drawable.ic_logo_chromium)
        ImportFormatId.Firefox -> ImportFormatIcon.Logo(Res.drawable.ic_logo_firefox)
        ImportFormatId.Safari -> ImportFormatIcon.Vector(Icons.Outlined.KeyguardWebsite)
        ImportFormatId.OnePassword -> ImportFormatIcon.Logo(
            res = Res.drawable.ic_logo_onepassword,
            darkRes = Res.drawable.ic_logo_onepassword_dark,
        )

        ImportFormatId.Bitwarden -> ImportFormatIcon.Logo(Res.drawable.ic_logo_bitwarden)
        ImportFormatId.Dashlane -> ImportFormatIcon.Logo(Res.drawable.ic_logo_dashlane)
        ImportFormatId.Enpass -> ImportFormatIcon.Logo(Res.drawable.ic_logo_enpass)
        ImportFormatId.KeePassXc -> ImportFormatIcon.Logo(Res.drawable.ic_logo_keepassxc)
        ImportFormatId.Keeper -> ImportFormatIcon.Logo(Res.drawable.ic_logo_keeper)
        ImportFormatId.KeyguardZip -> ImportFormatIcon.Logo(Res.drawable.ic_logo_keyguard)
        ImportFormatId.LastPass -> ImportFormatIcon.Logo(Res.drawable.ic_logo_lastpass)
        ImportFormatId.NordPass -> ImportFormatIcon.Logo(Res.drawable.ic_logo_nordpass)
        ImportFormatId.Pass -> ImportFormatIcon.Vector(Icons.Outlined.Terminal)
        ImportFormatId.ProtonPass -> ImportFormatIcon.Logo(Res.drawable.ic_logo_protonpass)
    }
