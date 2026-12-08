import BlueChatAgentClient
import SwiftUI

struct ClipRootView: View {
    @ObservedObject var model: ClipViewModel

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    header
                    statusPanel
                    if model.isConversationSettingsSession {
                        if let settings = model.conversationSettings {
                            ResponseStylePanel(
                                settings: settings,
                                pending: model.responsivenessSelectionInProgress,
                                error: model.modelErrorMessage,
                                update: model.updateConversationResponsiveness
                            )
                            if settings.groupMemory.available {
                                GroupMemoryPanel(
                                    memory: settings.groupMemory,
                                    isUpdating: model.groupMemoryUpdateInProgress,
                                    update: model.updateGroupMemory
                                )
                            }
                            CatchupsPanel(
                                catchups: settings.personalCatchups,
                                timezone: $model.catchupTimezone,
                                quietStart: $model.catchupQuietStart,
                                quietEnd: $model.catchupQuietEnd,
                                isUpdating: model.catchupUpdateInProgress,
                                update: model.updateCatchups
                            )
                            ConversationPanel(conversation: settings.conversation)
                        }
                    } else if model.session != nil {
                        if let usage = model.primaryUsageLimit {
                            UsagePanel(usage: usage)
                        }
                        accountPanel
                        modelPanel
                        billingPanel
                        linkedServicesPanel
                        linkedAddressesPanel
                    }
                }
                .padding(20)
            }
            .navigationTitle("BlueChatAI")
            .task {
                await model.restoreSessionIfPossible()
            }
        }
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: 6) {
            Label("BlueChatAI", systemImage: "message.fill")
                .font(.title.weight(.semibold))
            Text(model.accountSubtitle)
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
    }

    private var statusPanel: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(model.title)
                .font(.headline)
            Text(model.subtitle)
                .font(.body)
                .foregroundStyle(.secondary)
            if model.isLoading {
                ProgressView()
            }
            if let error = model.errorMessage {
                Text(error)
                    .font(.callout)
                    .foregroundStyle(.red)
            }
        }
        .appClipPanel()
    }

    private var billingPanel: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Billing")
                .font(.headline)
            Text(model.billingSummary)
                .foregroundStyle(.secondary)
            Text(model.billingManagementTitle)
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 10)
                .background(Color.secondary.opacity(0.12))
                .clipShape(Capsule())
        }
        .appClipPanel()
    }

    private var accountPanel: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Website Account")
                .font(.headline)
            InfoRow(label: "Name", value: model.accountDisplayName)
            if let email = model.accountEmail {
                InfoRow(label: "Email", value: email)
            }
        }
        .appClipPanel()
    }

    @ViewBuilder
    private var modelPanel: some View {
        if let access = model.modelAccess {
            VStack(alignment: .leading, spacing: 12) {
                Text("Assistant Model")
                    .font(.headline)
                InfoRow(label: "Current", value: model.modelDisplayName(access.currentModelLabel))
                if model.canChangeModel {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Select model")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.secondary)
                        Menu {
                            ForEach(model.selectableModels, id: \.model) { option in
                                Button {
                                    Task {
                                        await model.updatePreferredModel(option.model)
                                    }
                                } label: {
                                    Label(
                                        model.modelDisplayName(option.label),
                                        systemImage: option.model == access.currentModel
                                            ? "checkmark"
                                            : "circle"
                                    )
                                }
                                .disabled(model.modelSelectionInProgress)
                            }
                        } label: {
                            HStack {
                                Text(model.selectedModelTitle)
                                Spacer()
                                if model.modelSelectionInProgress {
                                    ProgressView()
                                } else {
                                    Image(systemName: "chevron.down")
                                        .font(.caption.weight(.semibold))
                                }
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .buttonStyle(.bordered)
                    }
                } else if let reason = model.modelReadOnlyReason {
                    Text(reason)
                        .font(.callout)
                        .foregroundStyle(.secondary)
                }
                if let error = model.modelErrorMessage {
                    Text(error)
                        .font(.callout)
                        .foregroundStyle(.red)
                }
            }
            .appClipPanel()
        }
    }

    private var linkedServicesPanel: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Linked Services")
                .font(.headline)
            if model.linkedIntegrationAccounts.isEmpty {
                Text("No OAuth integrations linked.")
                    .foregroundStyle(.secondary)
            } else {
                ForEach(model.linkedIntegrationAccounts, id: \.accountKey) { account in
                    InfoRow(
                        label: model.integrationLabel(account),
                        value: model.integrationIdentifier(account)
                    )
                }
            }
        }
        .appClipPanel()
    }

    private var linkedAddressesPanel: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Linked Chat Addresses")
                .font(.headline)
            if model.linkedIdentities.isEmpty {
                Text("No chat addresses linked yet.")
                    .foregroundStyle(.secondary)
            } else {
                ForEach(model.linkedIdentities, id: \.normalizedIdentifier) { identity in
                    InfoRow(label: model.identityLabel(identity), value: model.identityIdentifier(identity))
                }
            }
        }
        .appClipPanel()
    }
}

extension View {
    func appClipPanel() -> some View {
        frame(maxWidth: .infinity, alignment: .leading)
            .padding()
            .background(.thinMaterial)
            .clipShape(RoundedRectangle(cornerRadius: 8))
    }
}

struct InfoRow: View {
    let label: String
    let value: String

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(label)
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)
            Text(value)
                .font(.callout)
                .textSelection(.enabled)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
