#if os(macOS)
import SwiftUI

/// The helper must run in Terminal; a child process would inherit the app sandbox.
struct AgentSetupWizard: View {
    @Environment(\.dismiss) private var dismiss
    @State private var state: AgentSetupWizardState
    @State private var confirmingDiscard = false
    let executable: String
    let enabled: Bool
    private var setupAllowed: Bool { enabled || state.mode == .undo || state.step == .check }

    init(agent: AgentSetupWizardState.Agent, mode: AgentSetupWizardState.Mode, executable: String, enabled: Bool) {
        self.executable = executable
        self.enabled = enabled
        _state = State(initialValue: AgentSetupWizardState(agent: agent, mode: mode))
    }

    var body: some View {
        NavigationStack {
            Form {
                if setupAllowed {
                    WizardHeaderSection {
                        WizardHeader(
                            title: heading,
                            subtitle: subtitle,
                            systemImage: stepSymbol,
                            step: state.stepNumber,
                            stepCount: state.stepCount
                        )
                    }
                    switch state.step {
                    case .settings: settings
                    case .run: run
                    case .check: check
                    }
                } else {
                    Label(L10n.agentAutoSetupEnableRequired(state.agent.protocolName), systemImage: "info.circle")
                        .foregroundStyle(.wizardDetail)
                }
            }
            .wizardFormStyle()
            .navigationTitle(title)
            .wizardFooter {
                if setupAllowed {
                    WizardPrimaryButton(defaultAction: false) {
                        if state.step == .check { dismiss() } else { state.next() }
                    } label: {
                        Text(state.step == .check ? L10n.done : L10n.continue)
                    }
                    .disabled(!state.canContinue)
                } else {
                    Button(action: goBack) {
                        Text(L10n.additemKeyGeneratorBackTitle)
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 4)
                    }
                    .controlSize(.large)
                    .buttonStyle(.bordered)
                }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(
                        state.step == .run && state.mode == .configure ? L10n.additemKeyGeneratorBackTitle : L10n.cancel
                    ) { goBack() }
                }
            }
            .confirmationDialog(L10n.agentAutoSetupDiscardTitle, isPresented: $confirmingDiscard) {
                Button(L10n.agentAutoSetupDiscardAction, role: .destructive) { dismiss() }
                Button(L10n.cancel, role: .cancel) {}
            } message: {
                Text(L10n.agentAutoSetupDiscardMessage)
            }
        }
        .interactiveDismissDisabled(state.needsDiscardConfirmation)
        .frame(minWidth: 480, idealWidth: 540, minHeight: 520, idealHeight: 660)
    }

    private func goBack() {
        switch state.back() {
        case .stay: break
        case .dismiss: dismiss()
        case .confirmDiscard: confirmingDiscard = true
        }
    }

    private var settings: some View {
        Group {
            if state.agent.isSsh {
                Section(L10n.agentAutoSetupHostsLabel) {
                    Picker(
                        L10n.agentAutoSetupHostLabel,
                        selection: Binding(
                            get: { state.oneHost }, set: { state.setOneHost($0) }
                        )
                    ) {
                        Text(L10n.agentAutoSetupHostsAll).tag(false)
                        Text(L10n.agentAutoSetupHostsOne).tag(true)
                    }
                    .pickerStyle(.radioGroup)
                    .labelsHidden()
                    if state.oneHost {
                        TextField(
                            L10n.agentAutoSetupHostLabel,
                            text: Binding(
                                get: { state.host }, set: { state.setHost($0) }
                            ))
                        if !state.host.isEmpty && !state.hostValid {
                            WizardErrorLabel(message: L10n.agentAutoSetupHostError)
                        }
                    }
                }
            }
            Section {
                ForEach(AgentSetupWizardState.shells, id: \.self) { shell in
                    Toggle(
                        shell == "powershell" ? "PowerShell 7" : shell.capitalized,
                        isOn: Binding(
                            get: { state.selectedShells.contains(shell) },
                            set: { state.setShell(shell, selected: $0) }
                        )
                    )
                    .toggleStyle(.checkbox)
                }
            }
        }
    }

    private var run: some View {
        Group {
            Section {
                Label(L10n.agentAutoSetupMacosShellNote, systemImage: "info.circle")
                    .foregroundStyle(.wizardDetail)
            }
            if state.mode == .configure, case .gpg(_, let command) = state.agent, let command {
                Section(L10n.agentAutoSetupMacosGpgPrepareTitle) {
                    Text(L10n.agentAutoSetupMacosGpgPrepareDetail).foregroundStyle(.wizardDetail)
                    GpgAgentCommandBlock(text: command)
                }
            }
            Section {
                GpgAgentCommandBlock(text: state.command(executable: executable))
            }
        }
    }

    private var check: some View {
        Section {
            Label(L10n.agentAutoSetupExternalUnverifiedNote, systemImage: "info.circle")
                .foregroundStyle(.wizardDetail)
            if state.mode == .configure {
                Text(L10n.agentAutoSetupExternalCheckText)
                Text(L10n.agentAutoSetupMacosShellNote).foregroundStyle(.wizardDetail)
                GpgAgentCommandBlock(text: state.checkCommand)
                Text(L10n.agentAutoSetupStepCheckDetail).foregroundStyle(.wizardDetail)
            }
        }
    }

    private var title: String {
        let name = state.agent.protocolName
        return state.mode == .undo ? L10n.agentAutoSetupWizardUndoTitle(name) : L10n.agentAutoSetupWizardTitle(name)
    }

    private var stepSymbol: String {
        switch state.step {
        case .settings: "slider.horizontal.3"
        case .run: "terminal"
        case .check: state.mode == .undo ? "checkmark" : "network"
        }
    }

    private var heading: String {
        switch state.step {
        case .settings: L10n.agentAutoSetupStepSettingsTitle
        case .run: state.mode == .undo ? L10n.agentAutoSetupStepUndoTitle : L10n.agentAutoSetupStepRunTitle
        case .check: state.mode == .undo ? L10n.agentAutoSetupStepFinishTitle : L10n.agentAutoSetupStepCheckTitle
        }
    }

    private var subtitle: String {
        switch state.step {
        case .settings:
            state.agent.isSsh ? L10n.agentAutoSetupStepSettingsDetail : L10n.agentAutoSetupStepTerminalsDetail
        case .run: state.mode == .undo ? L10n.agentAutoSetupStepUndoDetail : L10n.agentAutoSetupStepRunDetail
        case .check: ""
        }
    }
}

extension AgentSetupWizardState.Agent {
    var protocolName: String { isSsh ? L10n.protocolSsh : L10n.protocolGpg }
}
#endif
