import BlueChatAgentClient
import SwiftUI

struct ResponseStylePanel: View {
    let settings: ConversationSettingsResponse
    let pending: String?
    let error: String?
    let update: (String) async -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            VStack(alignment: .leading, spacing: 6) {
                Text("Response Style")
                    .font(.headline)
                Text(settings.currentResponsivenessLabel)
                    .font(.title3.weight(.semibold))
                Text("Choose how often BlueChatAI participates in this conversation.")
                    .font(.callout)
                    .foregroundStyle(.secondary)
            }
            VStack(spacing: 10) {
                ForEach(settings.options.filter(\.enabled), id: \.responsiveness) { option in
                    let key = option.responsiveness.rawValue
                    let selected = key == settings.currentResponsiveness.rawValue
                    Button {
                        Task { await update(key) }
                    } label: {
                        HStack(alignment: .top, spacing: 12) {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(option.label)
                                    .font(.callout.weight(.semibold))
                                Text(option.description)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer(minLength: 8)
                            if pending == key {
                                ProgressView()
                            } else {
                                Image(systemName: selected ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(selected ? .blue : .secondary)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(12)
                        .background(
                            RoundedRectangle(cornerRadius: 8)
                                .fill(selected ? Color.blue.opacity(0.14) : Color(.secondarySystemBackground))
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 8)
                                .stroke(selected ? Color.blue.opacity(0.6) : Color.secondary.opacity(0.16))
                        )
                    }
                    .buttonStyle(.plain)
                    .disabled(pending != nil || selected)
                }
            }
            if let error {
                Text(error)
                    .font(.callout)
                    .foregroundStyle(.red)
            }
        }
        .appClipPanel()
    }
}

struct GroupMemoryPanel: View {
    let memory: ConversationGroupMemorySetting
    let isUpdating: Bool
    let update: (Bool) async -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Collective Context")
                .font(.headline)
            Text(memory.label)
                .font(.title3.weight(.semibold))
            Text(memory.description)
                .font(.callout)
                .foregroundStyle(.secondary)
            InfoRow(label: "Status", value: memory.enabled ? "On" : "Off")
            if let startedAt = memory.collectionStartedAt {
                InfoRow(
                    label: "Collection started",
                    value: DateFormatter.localizedString(from: startedAt, dateStyle: .medium, timeStyle: .short)
                )
            }
            SettingsButton(
                title: memory.enabled ? "Turn memory off" : "Turn memory on",
                isUpdating: isUpdating
            ) { await update(!memory.enabled) }
            Text("The change is announced in this group. Enabling starts with new messages only.")
                .font(.caption)
                .foregroundStyle(.secondary)
        }
        .appClipPanel()
    }
}

struct CatchupsPanel: View {
    let catchups: ConversationPersonalCatchupSetting
    @Binding var timezone: String
    @Binding var quietStart: String
    @Binding var quietEnd: String
    let isUpdating: Bool
    let update: (Bool) async -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Personal Catch-ups")
                .font(.headline)
            Text(
                catchups.available
                    ? (catchups.enabled ? "On" : "Off")
                    : "Unavailable"
            )
            .font(.title3.weight(.semibold))
            Text(
                catchups.available
                    ? "Receive developments since your last catch-up in your personal chat."
                    : "Personal summaries require group memory and current membership."
            )
            .font(.callout)
            .foregroundStyle(.secondary)
            if catchups.available {
                TextField("IANA timezone", text: $timezone)
                    .textFieldStyle(.roundedBorder)
                    .disabled(isUpdating)
                HStack {
                    TextField("Quiet start (HH:mm)", text: $quietStart)
                        .textFieldStyle(.roundedBorder)
                    TextField("Quiet end (HH:mm)", text: $quietEnd)
                        .textFieldStyle(.roundedBorder)
                }
                .disabled(isUpdating)
                SettingsButton(
                    title: catchups.enabled ? "Turn personal catch-ups off" : "Turn personal catch-ups on",
                    isUpdating: isUpdating
                ) { await update(!catchups.enabled) }
                if catchups.enabled {
                    Button("Save quiet hours") {
                        Task { await update(true) }
                    }
                    .buttonStyle(.bordered)
                    .disabled(isUpdating)
                }
                Text("At most one summary per day for this group. Use an IANA timezone such as America/Los_Angeles.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .appClipPanel()
    }
}

private struct SettingsButton: View {
    let title: String
    let isUpdating: Bool
    let action: () async -> Void

    var body: some View {
        Button {
            Task { await action() }
        } label: {
            HStack {
                Text(title)
                Spacer()
                if isUpdating { ProgressView() }
            }
        }
        .buttonStyle(.borderedProminent)
        .disabled(isUpdating)
    }
}

struct ConversationPanel: View {
    let conversation: ConversationSummary

    private var participantCountTitle: String {
        guard let count = conversation.participantCount, count > 0 else {
            return "Participants unavailable"
        }
        return count == 1 ? "1 participant" : "\(count) participants"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Conversation")
                .font(.headline)
            InfoRow(label: "Name", value: conversation.displayName)
            InfoRow(label: "Type", value: conversation.isGroup == true ? "Group chat" : "Direct chat")
            InfoRow(label: "Participants", value: participantCountTitle)
            if let identifier = conversation.chatIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines),
               !identifier.isEmpty {
                InfoRow(label: "Identifier", value: identifier)
            }
            if !conversation.participants.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    Text("People")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    ForEach(conversation.participants.prefix(8), id: \.address) { participant in
                        Text(participant.address)
                            .font(.callout)
                            .textSelection(.enabled)
                    }
                }
            }
        }
        .appClipPanel()
    }
}
