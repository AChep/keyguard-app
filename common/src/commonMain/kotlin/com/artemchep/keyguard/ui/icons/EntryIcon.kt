package com.artemchep.keyguard.ui.icons

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DirectionsRun
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.outlined.Note
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AssignmentTurnedIn
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DesktopMac
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ElectricBolt
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.EnhancedEncryption
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FolderSpecial
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.MarkunreadMailbox
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Monitor
import androidx.compose.material.icons.outlined.Paid
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Scanner
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material.icons.outlined.Window
import androidx.compose.material.icons.outlined.WorkspacePremium
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.res.*
import compose.icons.FeatherIcons
import compose.icons.feathericons.Feather
import org.jetbrains.compose.resources.StringResource

/** The default KeePass key means automatic icon selection in Keyguard. */
class EntryIcon(
    val label: StringResource,
    val symbol: String,
    val vector: () -> ImageVector,
)

fun KeePassIcon.presentation(): EntryIcon = entryIcons.getValue(this)

// Keep the two renderers and their accessible label together. Resolve vectors only on demand.
private val entryIcons = KeePassIcon.entries.associateWith { icon ->
    when (icon) {
        KeePassIcon.Key -> EntryIcon(Res.string.entry_icon_automatic, "wand.and.stars") { Icons.Outlined.AutoAwesome }
        KeePassIcon.World -> EntryIcon(Res.string.entry_icon_world, "globe") { Icons.Outlined.Language }
        KeePassIcon.Warning ->
            EntryIcon(Res.string.entry_icon_warning, "exclamationmark.triangle") { Icons.Outlined.Warning }
        KeePassIcon.NetworkServer ->
            EntryIcon(Res.string.entry_icon_network_server, "server.rack") { Icons.Outlined.Dns }
        KeePassIcon.MarkedDirectory ->
            EntryIcon(Res.string.entry_icon_marked_directory, "folder.badge.plus") { Icons.Outlined.FolderSpecial }
        KeePassIcon.UserCommunication ->
            EntryIcon(Res.string.entry_icon_user_communication, "bubble.left.and.bubble.right") { Icons.Outlined.Forum }
        KeePassIcon.Parts -> EntryIcon(Res.string.entry_icon_parts, "puzzlepiece") { Icons.Outlined.Extension }
        KeePassIcon.Notepad -> EntryIcon(Res.string.entry_icon_notepad, "doc.text") { Icons.Outlined.Description }
        KeePassIcon.WorldSocket -> EntryIcon(Res.string.entry_icon_world_socket, "network") { Icons.Outlined.Hub }
        KeePassIcon.Identity ->
            EntryIcon(Res.string.entry_icon_identity, "person.text.rectangle") { Icons.Outlined.Badge }
        KeePassIcon.PaperReady ->
            EntryIcon(Res.string.entry_icon_paper_ready, "book.closed") { Icons.Outlined.Contacts }
        KeePassIcon.Digicam -> EntryIcon(Res.string.entry_icon_digicam, "camera") { Icons.Outlined.PhotoCamera }
        KeePassIcon.IRCommunication -> EntryIcon(Res.string.entry_icon_ircommunication, "wifi") { Icons.Outlined.Wifi }
        KeePassIcon.MultiKeys -> EntryIcon(Res.string.entry_icon_multi_keys, "key") { Icons.Outlined.VpnKey }
        KeePassIcon.Energy -> EntryIcon(Res.string.entry_icon_energy, "bolt") { Icons.Outlined.Bolt }
        KeePassIcon.Scanner -> EntryIcon(Res.string.entry_icon_scanner, "scanner") { Icons.Outlined.Scanner }
        KeePassIcon.WorldStar -> EntryIcon(Res.string.entry_icon_world_star, "bookmark") { Icons.Outlined.Bookmark }
        KeePassIcon.CDRom -> EntryIcon(Res.string.entry_icon_cdrom, "opticaldisc") { Icons.Outlined.Album }
        KeePassIcon.Monitor -> EntryIcon(Res.string.entry_icon_monitor, "display") { Icons.Outlined.Monitor }
        KeePassIcon.Email -> EntryIcon(Res.string.entry_icon_email, "envelope") { Icons.Outlined.Email }
        KeePassIcon.Configuration ->
            EntryIcon(Res.string.entry_icon_configuration, "slider.horizontal.3") { Icons.Outlined.Tune }
        KeePassIcon.ClipboardReady ->
            EntryIcon(Res.string.entry_icon_clipboard_ready, "checkmark.rectangle") {
                Icons.Outlined.AssignmentTurnedIn
            }
        KeePassIcon.PaperNew ->
            EntryIcon(Res.string.entry_icon_paper_new, "doc.badge.plus") { Icons.AutoMirrored.Outlined.NoteAdd }
        KeePassIcon.Screen -> EntryIcon(Res.string.entry_icon_screen, "desktopcomputer") { Icons.Outlined.DesktopMac }
        KeePassIcon.EnergyCareful ->
            EntryIcon(Res.string.entry_icon_energy_careful, "bolt.trianglebadge.exclamationmark") {
                Icons.Outlined.ElectricBolt
            }
        KeePassIcon.EmailBox ->
            EntryIcon(Res.string.entry_icon_email_box, "tray.full") { Icons.Outlined.MarkunreadMailbox }
        KeePassIcon.Disk -> EntryIcon(Res.string.entry_icon_disk, "internaldrive") { Icons.Outlined.Save }
        KeePassIcon.Drive -> EntryIcon(Res.string.entry_icon_drive, "externaldrive") { Icons.Outlined.Storage }
        KeePassIcon.PaperQ -> EntryIcon(Res.string.entry_icon_paper_q, "questionmark.folder") { Icons.Outlined.Quiz }
        KeePassIcon.TerminalEncrypted ->
            EntryIcon(Res.string.entry_icon_terminal_encrypted, "lock.shield") { Icons.Outlined.EnhancedEncryption }
        KeePassIcon.Console -> EntryIcon(Res.string.entry_icon_console, "terminal") { Icons.Outlined.Terminal }
        KeePassIcon.Printer -> EntryIcon(Res.string.entry_icon_printer, "printer") { Icons.Outlined.Print }
        KeePassIcon.ProgramIcons ->
            EntryIcon(Res.string.entry_icon_program_icons, "square.grid.3x3") { Icons.Outlined.Apps }
        KeePassIcon.Run ->
            EntryIcon(Res.string.entry_icon_run, "figure.run") { Icons.AutoMirrored.Outlined.DirectionsRun }
        KeePassIcon.Settings -> EntryIcon(Res.string.entry_icon_settings, "gearshape") { Icons.Outlined.Settings }
        KeePassIcon.WorldComputer ->
            EntryIcon(Res.string.entry_icon_world_computer, "laptopcomputer") { Icons.Outlined.Devices }
        KeePassIcon.Archive -> EntryIcon(Res.string.entry_icon_archive, "archivebox") { Icons.Outlined.Archive }
        KeePassIcon.HomeBanking ->
            EntryIcon(Res.string.entry_icon_home_banking, "building.columns") { Icons.Outlined.AccountBalance }
        KeePassIcon.DriveWindows ->
            EntryIcon(Res.string.entry_icon_drive_windows, "square.split.2x2") { Icons.Outlined.Window }
        KeePassIcon.Clock -> EntryIcon(Res.string.entry_icon_clock, "clock") { Icons.Outlined.Schedule }
        KeePassIcon.EmailSearch ->
            EntryIcon(Res.string.entry_icon_email_search, "envelope.badge") { Icons.AutoMirrored.Outlined.ManageSearch }
        KeePassIcon.PaperFlag -> EntryIcon(Res.string.entry_icon_paper_flag, "flag") { Icons.Outlined.Flag }
        KeePassIcon.Memory -> EntryIcon(Res.string.entry_icon_memory, "memorychip") { Icons.Outlined.Memory }
        KeePassIcon.TrashBin -> EntryIcon(Res.string.entry_icon_trash_bin, "trash") { Icons.Outlined.Delete }
        KeePassIcon.Note -> EntryIcon(Res.string.entry_icon_note, "note.text") { Icons.AutoMirrored.Outlined.Note }
        KeePassIcon.Expired -> EntryIcon(Res.string.entry_icon_expired, "hourglass") { Icons.Outlined.HourglassEmpty }
        KeePassIcon.Info -> EntryIcon(Res.string.entry_icon_info, "info.circle") { Icons.Outlined.Info }
        KeePassIcon.Package -> EntryIcon(Res.string.entry_icon_package, "shippingbox") { Icons.Outlined.Inventory2 }
        KeePassIcon.Folder -> EntryIcon(Res.string.entry_icon_folder, "folder") { Icons.Outlined.Folder }
        KeePassIcon.FolderOpen ->
            EntryIcon(Res.string.entry_icon_folder_open, "folder.fill") { Icons.Outlined.FolderOpen }
        KeePassIcon.FolderPackage ->
            EntryIcon(Res.string.entry_icon_folder_package, "archivebox.fill") { Icons.Outlined.FolderZip }
        KeePassIcon.LockOpen -> EntryIcon(Res.string.entry_icon_lock_open, "lock.open") { Icons.Outlined.LockOpen }
        KeePassIcon.PaperLocked -> EntryIcon(Res.string.entry_icon_paper_locked, "lock") { Icons.Outlined.Lock }
        KeePassIcon.Checked ->
            EntryIcon(Res.string.entry_icon_checked, "checkmark.circle") { Icons.Outlined.CheckCircle }
        KeePassIcon.Pen -> EntryIcon(Res.string.entry_icon_pen, "pencil") { Icons.Outlined.Edit }
        KeePassIcon.Thumbnail -> EntryIcon(Res.string.entry_icon_thumbnail, "photo") { Icons.Outlined.Image }
        KeePassIcon.Book -> EntryIcon(Res.string.entry_icon_book, "books.vertical") { Icons.Outlined.Book }
        KeePassIcon.List -> EntryIcon(Res.string.entry_icon_list, "list.bullet") { Icons.AutoMirrored.Outlined.List }
        KeePassIcon.UserKey ->
            EntryIcon(Res.string.entry_icon_user_key, "person.badge.key") { Icons.Outlined.ManageAccounts }
        KeePassIcon.Tool -> EntryIcon(Res.string.entry_icon_tool, "wrench") { Icons.Outlined.Build }
        KeePassIcon.Home -> EntryIcon(Res.string.entry_icon_home, "house") { Icons.Outlined.Home }
        KeePassIcon.Star -> EntryIcon(Res.string.entry_icon_star, "star") { Icons.Outlined.Star }
        KeePassIcon.Tux -> EntryIcon(Res.string.entry_icon_tux, "pawprint") { Icons.Outlined.Computer }
        KeePassIcon.Feather -> EntryIcon(Res.string.entry_icon_feather, "pencil.tip") { FeatherIcons.Feather }
        KeePassIcon.Apple -> EntryIcon(Res.string.entry_icon_apple, "apple.logo") { Icons.Outlined.LaptopMac }
        KeePassIcon.Wiki -> EntryIcon(Res.string.entry_icon_wiki, "globe.americas") { Icons.Outlined.Public }
        KeePassIcon.Money -> EntryIcon(Res.string.entry_icon_money, "dollarsign.circle") { Icons.Outlined.Paid }
        KeePassIcon.Certificate ->
            EntryIcon(Res.string.entry_icon_certificate, "seal") { Icons.Outlined.WorkspacePremium }
        KeePassIcon.BlackBerry -> EntryIcon(Res.string.entry_icon_black_berry, "iphone") { Icons.Outlined.Smartphone }
    }
}
