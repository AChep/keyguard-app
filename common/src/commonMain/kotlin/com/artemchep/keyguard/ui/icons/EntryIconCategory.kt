package com.artemchep.keyguard.ui.icons

import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.res.*
import org.jetbrains.compose.resources.StringResource

/** Presentation order only. KeePass IDs stay in their original order, with Key reserved for Automatic. */
enum class EntryIconCategory(
    val label: StringResource,
    val icons: List<KeePassIcon>,
) {
    Accounts(
        Res.string.entry_icon_category_accounts,
        listOf(
            KeePassIcon.UserKey, KeePassIcon.Identity, KeePassIcon.PaperReady, KeePassIcon.MultiKeys,
            KeePassIcon.PaperLocked, KeePassIcon.LockOpen, KeePassIcon.Certificate, KeePassIcon.TerminalEncrypted,
        ),
    ),
    Internet(
        Res.string.entry_icon_category_internet,
        listOf(
            KeePassIcon.World, KeePassIcon.WorldStar, KeePassIcon.Wiki, KeePassIcon.UserCommunication,
            KeePassIcon.Email, KeePassIcon.EmailBox, KeePassIcon.EmailSearch, KeePassIcon.IRCommunication,
            KeePassIcon.WorldSocket, KeePassIcon.NetworkServer,
        ),
    ),
    Devices(
        Res.string.entry_icon_category_devices,
        listOf(
            KeePassIcon.WorldComputer, KeePassIcon.Monitor, KeePassIcon.Screen, KeePassIcon.BlackBerry,
            KeePassIcon.Digicam, KeePassIcon.Scanner, KeePassIcon.Printer, KeePassIcon.Drive,
            KeePassIcon.Disk, KeePassIcon.CDRom, KeePassIcon.Memory, KeePassIcon.DriveWindows,
            KeePassIcon.Apple, KeePassIcon.Tux, KeePassIcon.Console, KeePassIcon.ProgramIcons,
            KeePassIcon.Settings, KeePassIcon.Configuration, KeePassIcon.Tool, KeePassIcon.Parts,
        ),
    ),
    Files(
        Res.string.entry_icon_category_files,
        listOf(
            KeePassIcon.Folder, KeePassIcon.FolderOpen, KeePassIcon.MarkedDirectory, KeePassIcon.FolderPackage,
            KeePassIcon.Archive, KeePassIcon.Package, KeePassIcon.TrashBin, KeePassIcon.Notepad,
            KeePassIcon.Note, KeePassIcon.PaperNew, KeePassIcon.ClipboardReady, KeePassIcon.List,
            KeePassIcon.Book, KeePassIcon.Pen, KeePassIcon.Feather, KeePassIcon.Thumbnail,
        ),
    ),
    Other(
        Res.string.entry_icon_category_other,
        listOf(
            KeePassIcon.Home, KeePassIcon.HomeBanking, KeePassIcon.Money, KeePassIcon.Star,
            KeePassIcon.PaperFlag, KeePassIcon.Checked, KeePassIcon.Info, KeePassIcon.PaperQ,
            KeePassIcon.Warning, KeePassIcon.Energy, KeePassIcon.EnergyCareful, KeePassIcon.Clock,
            KeePassIcon.Expired, KeePassIcon.Run,
        ),
    ),
}
