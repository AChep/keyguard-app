package com.artemchep.keyguard.apple.core

import com.artemchep.keyguard.apple.account.AccountsController
import com.artemchep.keyguard.apple.add.AddItemController
import com.artemchep.keyguard.apple.auth.AuthController
import com.artemchep.keyguard.apple.auth.AuthPromptHost
import com.artemchep.keyguard.apple.auth.MessagesController
import com.artemchep.keyguard.apple.authrequest.AuthRequestsController
import com.artemchep.keyguard.apple.billing.SubscriptionsController
import com.artemchep.keyguard.apple.cli.CliAgentController
import com.artemchep.keyguard.apple.dialog.DialogController
import com.artemchep.keyguard.apple.directory.ServiceDirectoryController
import com.artemchep.keyguard.apple.filter.CipherFiltersController
import com.artemchep.keyguard.apple.generator.EmailRelayController
import com.artemchep.keyguard.apple.generator.GeneratorController
import com.artemchep.keyguard.apple.generator.GeneratorHistoryController
import com.artemchep.keyguard.apple.generator.WordlistController
import com.artemchep.keyguard.apple.gpgagent.GpgAgentController
import com.artemchep.keyguard.apple.icon.IconImageBridge
import com.artemchep.keyguard.apple.lists.AutofillController
import com.artemchep.keyguard.apple.lists.PasskeyController
import com.artemchep.keyguard.apple.lists.ReadOnlyListsController
import com.artemchep.keyguard.apple.onboarding.OnboardingController
import com.artemchep.keyguard.apple.send.SendDetailController
import com.artemchep.keyguard.apple.send.SendListController
import com.artemchep.keyguard.apple.settings.AppInformationController
import com.artemchep.keyguard.apple.settings.AppUpdateController
import com.artemchep.keyguard.apple.settings.AppearanceController
import com.artemchep.keyguard.apple.settings.AutofillSettingsController
import com.artemchep.keyguard.apple.settings.BackupsController
import com.artemchep.keyguard.apple.settings.ChangeKdfController
import com.artemchep.keyguard.apple.settings.ChangePasswordController
import com.artemchep.keyguard.apple.settings.DebugSettingsController
import com.artemchep.keyguard.apple.settings.FeedbackController
import com.artemchep.keyguard.apple.settings.LaunchAtLoginController
import com.artemchep.keyguard.apple.settings.NavItemsController
import com.artemchep.keyguard.apple.settings.SecurityController
import com.artemchep.keyguard.apple.settings.StaticDataController
import com.artemchep.keyguard.apple.sshagent.SshAgentController
import com.artemchep.keyguard.apple.vault.CipherDetailController
import com.artemchep.keyguard.apple.vault.CollectionsController
import com.artemchep.keyguard.apple.vault.DownloadsController
import com.artemchep.keyguard.apple.vault.EquivalentDomainsController
import com.artemchep.keyguard.apple.vault.ExportController
import com.artemchep.keyguard.apple.vault.FoldersController
import com.artemchep.keyguard.apple.vault.ImportController
import com.artemchep.keyguard.apple.vault.OrganizationsController
import com.artemchep.keyguard.apple.vault.QuickCopyController
import com.artemchep.keyguard.apple.vault.QuickSearchController
import com.artemchep.keyguard.apple.vault.RecentsController
import com.artemchep.keyguard.apple.watchtower.WatchtowerController
import com.artemchep.keyguard.feature.home.settings.component.formatAppUpdateDelay
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.platform.LeContext
import org.koin.core.scope.Scope

/**
 * The controllers behind [com.artemchep.keyguard.apple.KeyguardCore], created once per core and
 * shared by its facades. Declaration order matters: the `init` blocks read lazies declared above them.
 */
internal class CoreControllers(runtime: KeyguardRuntime, initialScenePhase: KeyguardScenePhase) {
    val context = CoreContext(runtime)

    val authPromptHost = AuthPromptHost(context, com.artemchep.keyguard.util.yubikey.NativeYubiKeyClient())

    val dialogController by lazy { DialogController(context, authPromptHost) }

    val generatorController by lazy { GeneratorController(context) }

    val appLifecycleController = AppLifecycleController(context, initialScenePhase)

    val iconImageBridge by lazy { IconImageBridge(context.koin.get()) }

    val quickCopyController by lazy { QuickCopyController(context) }

    val launchAtLoginController by lazy { LaunchAtLoginController(context) }

    val onboardingController by lazy { OnboardingController(context) }

    val quickSearchController by lazy { QuickSearchController(context) }

    val sshAgentController by lazy { SshAgentController(context) }

    val cliAgentController by lazy { CliAgentController(context) }

    val gpgAgentController by lazy { GpgAgentController(context) }

    val autofillController by lazy { AutofillController(context) }

    val passkeyController by lazy { PasskeyController(context) }

    val fido2PromptHost by lazy { com.artemchep.keyguard.apple.auth.Fido2PromptController(context) }

    val authController by lazy {
        AuthController(context, authPromptHost, fido2PromptHost, appLifecycleController.lifecycleStateFlow)
    }

    val recentsController by lazy { RecentsController(context) }

    val messagesController by lazy { MessagesController(context) }

    val loginRequests = com.artemchep.keyguard.apple.auth.LoginRequests()

    /** A dialog host owned by one form presentation, so form dialogs never outlive or cross forms. */
    fun newFormDialogController() = DialogController(context, authPromptHost).apply {
        openUrl = navigationStackController::openUrl
    }

    /** Form dialogs first; everything else goes to the navigation stack. */
    fun formNavigationInterceptor(dialogs: DialogController, sessionKoin: Scope): (NavigationIntent) -> Boolean {
        val local = dialogs.navigationInterceptor(sessionKoin, formDialogsOnly = true)
        val stack = navigationStackController.interceptor(sessionKoin)
        return { local(it) || stack(it) }
    }

    val cipherDetailController by lazy { CipherDetailController(context, dialogController) }

    val sendListController by lazy { SendListController(context) }

    val sendDetailController by lazy { SendDetailController(context, dialogController) }

    val addItemController by lazy { AddItemController(context) }

    val watchtowerController by lazy { WatchtowerController(context) }

    val serviceDirectoryController by lazy { ServiceDirectoryController(context) }

    val organizationsController by lazy { OrganizationsController(context) }

    val collectionsController by lazy { CollectionsController(context) }

    val foldersController by lazy { FoldersController(context) }

    val equivalentDomainsController by lazy { EquivalentDomainsController(context) }

    val exportController by lazy { ExportController(context) }

    val importController by lazy { ImportController(context) }

    val cipherFiltersController by lazy { CipherFiltersController(context) }

    val downloadsController by lazy { DownloadsController(context) }

    val feedbackController by lazy { FeedbackController(context) }

    // Declared here (after every controller it references) so its property
    // initializer doesn't forward-reference an uninitialized controller.
    val navigationStackController by lazy {
        NavigationStackController(
            context,
            dialogController,
            cipherDetailController,
            watchtowerController,
            serviceDirectoryController,
            organizationsController,
            collectionsController,
            foldersController,
            equivalentDomainsController,
            exportController,
            importController,
            cipherFiltersController,
            downloadsController,
            feedbackController,
            addItemController,
            sendListController,
        )
    }

    init {
        if (context.runtime == KeyguardRuntime.APP) {
            dialogController.openUrl = navigationStackController::openUrl
            navigationStackController.bitwardenLoginRequestHandler = loginRequests::put
            // Late-bind the producers' interceptor to the stack so their full-screen
            // routes push instead of being dropped. Done here to break the
            // controller <-> stack reference cycle.
            val provider: (Scope) -> ((NavigationIntent) -> Boolean) = { sessionKoin ->
                navigationStackController.interceptor(sessionKoin)
            }
            quickCopyController.navigationInterceptorProvider = provider
            cipherDetailController.navigationInterceptorProvider = provider
            watchtowerController.navigationInterceptorProvider = provider
            generatorController.navigationInterceptorProvider = { sessionKoin ->
                val stackInterceptor = provider(sessionKoin)
                val interceptor: (NavigationIntent) -> Boolean = { intent ->
                    addItemController.interceptDateTimePicker(intent) || stackInterceptor(intent)
                }
                interceptor
            }
            sendDetailController.navigationInterceptorProvider = provider
            sendListController.navigationInterceptorProvider = provider
        }
    }

    val accountsController by lazy { AccountsController(context, dialogController) }

    val authRequestsController by lazy { AuthRequestsController(context, dialogController) }

    init {
        if (context.runtime == KeyguardRuntime.APP) {
            // Late-bind here (a second init block) because these controllers are declared
            // after the navigation stack.
            val provider: (Scope) -> ((NavigationIntent) -> Boolean) = { sessionKoin ->
                navigationStackController.interceptor(sessionKoin)
            }
            accountsController.navigationInterceptorProvider = provider
            authRequestsController.navigationInterceptorProvider = provider
        }
    }

    val emailRelayController by lazy { EmailRelayController(context) }

    val generatorHistoryController by lazy { GeneratorHistoryController(context, dialogController) }

    val readOnlyListsController by lazy { ReadOnlyListsController(context, dialogController) }

    val appInformationController by lazy { AppInformationController(context) }

    val appUpdateController by lazy {
        val leContext = context.koin.get<LeContext>()
        AppUpdateController(
            getAppUpdate = context.koin.get(),
            getAppUpdateLevel = context.koin.get(),
            putAppUpdateLevel = context.koin.get(),
            getAppUpdateDelay = context.koin.get(),
            getAppUpdateDelayVariants = context.koin.get(),
            putAppUpdateDelay = context.koin.get(),
            scope = context.backgroundScope,
            text = { textResource(it, leContext) },
            formatDelay = { formatAppUpdateDelay(it, leContext) },
        )
    }

    val staticDataController by lazy { StaticDataController(context) }

    val wordlistController by lazy { WordlistController(context) }

    val securityController by lazy { SecurityController(context) }

    val autofillSettingsController by lazy {
        val leContext = context.koin.get<LeContext>()
        AutofillSettingsController(
            getAutofillCopyTotp = context.koin.get(),
            putAutofillCopyTotp = context.koin.get(),
            getAutofillSaveRequest = context.koin.get(),
            putAutofillSaveRequest = context.koin.get(),
            getAutofillSaveUri = context.koin.get(),
            putAutofillSaveUri = context.koin.get(),
            getAutofillDefaultMatchDetection = context.koin.get(),
            putAutofillDefaultMatchDetection = context.koin.get(),
            scope = context.backgroundScope,
            text = { textResource(it, leContext) },
        )
    }

    val subscriptionsController by lazy { SubscriptionsController(context) }

    val changePasswordController by lazy { ChangePasswordController(context) }

    val changeKdfController by lazy { ChangeKdfController(context) }

    val debugSettingsController by lazy {
        DebugSettingsController(
            getDebugPremium = context.koin.get(),
            putDebugPremium = context.koin.get(),
            scope = context.scope,
        )
    }

    val appearanceController by lazy { AppearanceController(context) }

    val navItemsController by lazy { NavItemsController(context, dialogController) }

    val backupsController by lazy {
        BackupsController(
            ctx = context,
            navigationInterceptor = navigationStackController::interceptor,
        )
    }
}
