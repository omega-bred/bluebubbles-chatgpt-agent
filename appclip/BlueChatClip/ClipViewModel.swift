import BlueChatAgentClient
import Combine
import Foundation

@MainActor
final class ClipViewModel: ObservableObject {
    @Published private(set) var session: AppClipSessionResponse?
    @Published var isLoading = false
    @Published var modelSelectionInProgress = false
    @Published var responsivenessSelectionInProgress: String?
    @Published var groupMemoryUpdateInProgress = false
    @Published var catchupUpdateInProgress = false
    @Published var catchupTimezone = "UTC"
    @Published var catchupQuietStart = "22:00"
    @Published var catchupQuietEnd = "08:00"
    @Published var errorMessage: String?
    @Published var modelErrorMessage: String?

    private var displayedSessionID = GeneratedAPIConfiguration.sessionID

    private enum BootstrapSource: String {
        case link
        case stored
    }

    init() {
        GeneratedAPIConfiguration.configure()
    }

    var title: String {
        if session == nil {
            return errorMessage == nil ? "Waiting for link" : "Link needs refresh"
        }
        if isConversationSettingsSession {
            return "Conversation settings"
        }
        return session?.subscription.isPremium == true ? "Premium is active" : "Free access"
    }

    var subtitle: String {
        if session == nil {
            return errorMessage == nil
                ? "Open your BlueChatAI link from Messages."
                : "Ask BlueChatAI to send a fresh link, then open it from Messages."
        }
        if isConversationSettingsSession {
            return "Choose how BlueChatAI participates in this chat."
        }
        return "Your account is ready."
    }

    var accountDisplayName: String {
        firstNonBlank(session?.account.displayName, session?.account.email, primaryIdentity?.identifier)
            ?? "BlueChat account"
    }

    var accountSubtitle: String {
        if isConversationSettingsSession {
            return conversationDisplayName
        }
        return firstNonBlank(session?.account.email, primaryIdentity?.identifier)
            ?? "App Clip session"
    }

    var accountEmail: String? {
        firstNonBlank(session?.account.email)
    }

    var selectableModels: [WebsiteModelOption] {
        (modelAccess?.availableModels ?? [])
            .filter { $0.enabled && $0.model != "local" }
    }

    var canChangeModel: Bool {
        modelAccess?.isPremium == true
            && modelAccess?.modelSelectionConfigurable == true
            && !selectableModels.isEmpty
    }

    var selectedModelTitle: String {
        guard let access = modelAccess else {
            return "Select model"
        }
        return selectableModels
            .first(where: { $0.model == access.currentModel })
            .map { modelDisplayName($0.label) }
            ?? modelDisplayName(access.currentModelLabel)
    }

    var modelReadOnlyReason: String? {
        guard let access = modelAccess else {
            return nil
        }
        if !access.isPremium {
            return access.readOnlyReason ?? "Free accounts use the included model."
        }
        if access.modelSelectionConfigurable != true {
            return access.readOnlyReason ?? "Model selection is managed on the website."
        }
        return nil
    }

    var linkedIdentities: [WebsiteAccountIdentity] {
        dedupe(session?.linkedAccounts.integrations.flatMap { $0.link.identities } ?? []) {
            $0.type.rawValue + ":" + $0.normalizedIdentifier
        }
    }

    var linkedIntegrationAccounts: [WebsiteLinkedIntegrationAccount] {
        dedupe(session?.linkedAccounts.integrations.flatMap(\.linkedAccounts) ?? []) {
            $0.type.rawValue + ":" + $0.accountKey
        }
    }

    var primaryUsageLimit: WebsiteUsageLimitSummary? {
        session?.linkedAccounts.usageLimits.first
    }

    var modelAccess: WebsiteModelAccessSummary? {
        session?.linkedAccounts.integrations.compactMap(\.modelAccess).first
    }

    var isConversationSettingsSession: Bool {
        session?.purpose == .conversationSettings
    }

    var conversationSettings: ConversationSettingsResponse? {
        session?.conversationSettings
    }

    var conversationDisplayName: String {
        firstNonBlank(conversationSettings?.conversation.displayName) ?? "Conversation settings"
    }

    var billingSummary: String {
        guard let session else {
            return "Premium can be managed from the BlueChatAI app or website."
        }
        guard session.subscription.isPremium else {
            return "Premium upgrades are available in the BlueChatAI app or website."
        }
        return hasAppleSubscription
            ? "Premium is active through Apple in the BlueChatAI app."
            : "Premium is active. Billing is managed on the website."
    }

    var billingManagementTitle: String {
        if session?.subscription.isPremium == true {
            return hasAppleSubscription ? "Premium active" : "Managed on Website"
        }
        return "Open the app or website to upgrade"
    }

    private var primaryIdentity: WebsiteAccountIdentity? {
        linkedIdentities.first
    }

    private var hasAppleSubscription: Bool {
        session?.subscription.subscriptions.contains {
            firstNonBlank($0.provider)?.lowercased() == "apple"
        } == true
    }

    // MARK: - App Clip entry points

    func handleInvocation(_ url: URL) {
        guard let token = URLComponents(url: url, resolvingAgainstBaseURL: false)?
            .queryItems?
            .first(where: { $0.name == "token" })?
            .value
        else {
            errorMessage = session == nil
                ? "This link is missing its token. Ask BlueChatAI to send a fresh link."
                : nil
            return
        }
        Task {
            await bootstrap(linkToken: token)
        }
    }

    func restoreSessionIfPossible() async {
        guard session == nil, GeneratedAPIConfiguration.hasSession else {
            return
        }
        await bootstrap()
    }

    // MARK: - Display values

    func identityLabel(_ identity: WebsiteAccountIdentity) -> String {
        switch identity.type {
        case .imessageEmail:
            return "BlueChat email"
        case .imessagePhone:
            return "BlueChat phone"
        case .lxmfAddress:
            return "LXMF address"
        }
    }

    func integrationLabel(_ account: WebsiteLinkedIntegrationAccount) -> String {
        switch account.type {
        case .gcal:
            return "Google Calendar"
        }
    }

    func integrationIdentifier(_ account: WebsiteLinkedIntegrationAccount) -> String {
        firstNonBlank(account.email, account.accountKey, account.label) ?? "Linked account"
    }

    func identityIdentifier(_ identity: WebsiteAccountIdentity) -> String {
        firstNonBlank(identity.identifier, identity.normalizedIdentifier) ?? "Linked address"
    }

    func modelDisplayName(_ value: String) -> String {
        firstNonBlank(value) ?? "Unknown"
    }

    // MARK: - Session updates

    private struct UpdateEvents {
        let started: String
        let updated: String
        let failed: String
        let properties: [String: String]
    }

    func updatePreferredModel(_ modelKey: String) async {
        guard let session, session.purpose == .accountLink,
              modelKey != modelAccess?.currentModel else { return }
        guard let model = WebsiteModelSelectionRequest.Model(rawValue: modelKey) else {
            modelErrorMessage = "This model is not available in the App Clip yet."
            return
        }
        modelSelectionInProgress = true
        defer { modelSelectionInProgress = false }
        let events = UpdateEvents(
            started: "appclip_model_selection_started",
            updated: "appclip_model_selection_updated",
            failed: "appclip_model_selection_failed",
            properties: ["model": modelKey]
        )
        await updateSession(session, events: events) { sessionID in
            _ = try await GeneratedAPIConfiguration.executeWithSession(for: sessionID) {
                WebsiteAccountAPI.websiteAccountUpdateModelWithRequestBuilder(
                    websiteModelSelectionRequest: WebsiteModelSelectionRequest(model: model)
                )
            }
            return try await GeneratedAPIConfiguration.executeWithSession(for: sessionID) {
                AppClipAPI.appClipGetSessionWithRequestBuilder()
            }
        }
    }

    func updateConversationResponsiveness(_ key: String) async {
        guard let session, session.purpose == .conversationSettings,
              key != conversationSettings?.currentResponsiveness.rawValue else { return }
        guard let value = ConversationSettingsUpdateRequest.Responsiveness(rawValue: key) else {
            modelErrorMessage = "This response style is not available in the App Clip yet."
            return
        }
        responsivenessSelectionInProgress = key
        defer { responsivenessSelectionInProgress = nil }
        let events = UpdateEvents(
            started: "appclip_conversation_responsiveness_started",
            updated: "appclip_conversation_responsiveness_updated",
            failed: "appclip_conversation_responsiveness_failed",
            properties: ["responsiveness": key]
        )
        await updateConversation(session, events: events) {
            ConversationSettingsAPI.conversationSettingsUpdateResponsivenessWithRequestBuilder(
                conversationSettingsUpdateRequest: ConversationSettingsUpdateRequest(responsiveness: value)
            )
        }
    }

    func updateGroupMemory(_ enabled: Bool) async {
        guard let session, session.purpose == .conversationSettings,
              enabled != conversationSettings?.groupMemory.enabled else { return }
        groupMemoryUpdateInProgress = true
        defer { groupMemoryUpdateInProgress = false }
        let events = UpdateEvents(
            started: "appclip_group_memory_update_started",
            updated: "appclip_group_memory_updated",
            failed: "appclip_group_memory_update_failed",
            properties: ["enabled": String(enabled)]
        )
        await updateConversation(session, events: events, syncCatchups: true) {
            ConversationSettingsAPI.conversationSettingsUpdateGroupMemoryWithRequestBuilder(
                conversationGroupMemoryUpdateRequest: ConversationGroupMemoryUpdateRequest(enabled: enabled)
            )
        }
    }

    func updateCatchups(_ enabled: Bool) async {
        guard let session, session.purpose == .conversationSettings else { return }
        let request = ConversationCatchupPreferencesUpdateRequest(
            enabled: enabled,
            timezone: catchupTimezone,
            quietStart: catchupQuietStart,
            quietEnd: catchupQuietEnd
        )
        catchupUpdateInProgress = true
        defer { catchupUpdateInProgress = false }
        let events = UpdateEvents(
            started: "appclip_personal_catchups_update_started",
            updated: "appclip_personal_catchups_updated",
            failed: "appclip_personal_catchups_failed",
            properties: ["enabled": String(enabled)]
        )
        await updateConversation(session, events: events, syncCatchups: true) {
            ConversationSettingsAPI.conversationSettingsUpdateCatchupsWithRequestBuilder(
                conversationCatchupPreferencesUpdateRequest: request
            )
        }
    }

    private func updateConversation(
        _ session: AppClipSessionResponse,
        events: UpdateEvents,
        syncCatchups: Bool = false,
        request: @escaping @MainActor () -> RequestBuilder<ConversationSettingsUpdateResponse>
    ) async {
        await updateSession(session, events: events, syncCatchups: syncCatchups) { sessionID in
            let response = try await GeneratedAPIConfiguration.executeWithSession(
                for: sessionID, requestBuilder: request
            )
            var refreshed = session
            refreshed.conversationSettings = response.settings
            return refreshed
        }
    }

    private func updateSession(
        _ session: AppClipSessionResponse,
        events: UpdateEvents,
        syncCatchups: Bool = false,
        perform: (UUID) async throws -> AppClipSessionResponse
    ) async {
        let sessionID = displayedSessionID
        modelErrorMessage = nil
        func track(_ name: String, for session: AppClipSessionResponse) {
            var properties = eventContext(for: session)
            properties.merge(events.properties) { _, new in new }
            trackAppClipEvent(name, properties: properties)
        }
        track(events.started, for: session)
        do {
            let refreshed = try await perform(sessionID)
            guard sessionID == displayedSessionID else { return }
            self.session = refreshed
            if syncCatchups { syncCatchupDraft(from: refreshed) }
            track(events.updated, for: refreshed)
        } catch {
            guard sessionID == displayedSessionID else { return }
            track(events.failed, for: session)
            modelErrorMessage = error.localizedDescription
        }
    }

    // MARK: - Session bootstrap

    private func bootstrap(linkToken: String? = nil) async {
        let source: BootstrapSource = linkToken == nil ? .stored : .link
        isLoading = true
        errorMessage = nil
        modelErrorMessage = nil
        defer { isLoading = false }
        do {
            let session: AppClipSessionResponse
            let sessionID: UUID
            if let linkToken {
                (session, sessionID) = try await GeneratedAPIConfiguration.createSession(linkToken: linkToken)
            } else {
                sessionID = GeneratedAPIConfiguration.sessionID
                session = try await GeneratedAPIConfiguration.executeWithSession(for: sessionID) {
                    AppClipAPI.appClipGetSessionWithRequestBuilder()
                }
            }
            guard sessionID == GeneratedAPIConfiguration.sessionID else { return }
            displayedSessionID = sessionID
            self.session = session
            syncCatchupDraft(from: session)
            errorMessage = nil
            var properties = eventContext(for: session)
            properties["launch_source"] = source.rawValue
            trackAppClipEvent(
                source == .link ? "appclip_session_created" : "appclip_session_restored",
                properties: properties
            )
        } catch {
            setBootstrapError(error, source: source)
        }
    }

    private func syncCatchupDraft(from session: AppClipSessionResponse) {
        guard let settings = session.conversationSettings?.personalCatchups else {
            return
        }
        catchupTimezone = settings.timezone
        catchupQuietStart = settings.quietStart
        catchupQuietEnd = settings.quietEnd
    }

    // MARK: - Diagnostics and events

    private func trackAppClipEvent(
        _ eventName: String,
        properties: [String: String] = [:]
    ) {
        guard GeneratedAPIConfiguration.hasSession else {
            return
        }
        let sessionID = displayedSessionID
        Task {
            _ = try? await GeneratedAPIConfiguration.executeWithSession(for: sessionID) {
                AppClipAPI.appClipCreateEventWithRequestBuilder(
                    appClipEventRequest: GeneratedAPIConfiguration.appClipEventRequest(
                        eventName: eventName,
                        properties: properties
                    )
                )
            }
        }
    }

    private func setBootstrapError(_ error: Error, source: BootstrapSource) {
        let diagnostic = bootstrapDiagnostic(for: error)
        errorMessage = session == nil ? bootstrapErrorMessage(for: diagnostic.reason, source: source) : nil
        var properties = [
            "launch_source": source.rawValue,
            "reason": diagnostic.reason,
        ]
        if let status = diagnostic.status {
            properties["http_status"] = String(status)
        }
        Task {
            GeneratedAPIConfiguration.configure()
            _ = try? await AppClipAPI.appClipCreateBootstrapEvent(
                appClipEventRequest: GeneratedAPIConfiguration.appClipEventRequest(
                    eventName: "appclip_bootstrap_failed",
                    properties: properties
                )
            )
        }
    }

    private func bootstrapErrorMessage(for reason: String, source: BootstrapSource) -> String? {
        if source == .stored, ["invalid_session", "forbidden", "not_found", "expired"].contains(reason) {
            return nil
        }
        switch reason {
        case "network":
            return "BlueChatAI could not be reached. Check your connection and open the link again."
        case "bad_request", "not_found", "expired", "conflict":
            return "This BlueChatAI link is expired or already used. Ask BlueChatAI to send a fresh link."
        case "decode":
            return "BlueChatAI returned account info this App Clip cannot read yet. Install the latest TestFlight build and try again."
        case "server":
            return "BlueChatAI could not open this link right now. Try again in a moment."
        default:
            return "BlueChatAI could not open this link. Ask BlueChatAI to send a fresh link."
        }
    }

    private func bootstrapDiagnostic(for error: Error) -> (status: Int?, reason: String) {
        if error is GeneratedAPIConfiguration.SessionError {
            return (401, "invalid_session")
        }
        guard case let ErrorResponse.error(status, _, _, underlying) = error else {
            return (nil, "local")
        }
        if status == 200 {
            return (status, "decode")
        }
        switch status {
        case -2:
            return (status, "missing_response")
        case -1:
            return (status, "network")
        case 400:
            return (status, "bad_request")
        case 401:
            return (status, "invalid_session")
        case 403:
            return (status, "forbidden")
        case 404:
            return (status, "not_found")
        case 409:
            return (status, "conflict")
        case 410:
            return (status, "expired")
        case 500 ... 599:
            return (status, "server")
        default:
            if underlying is DecodingError {
                return (status, "decode")
            }
            return (status, "http_error")
        }
    }

    private func eventContext(for session: AppClipSessionResponse) -> [String: String] {
        var properties: [String: String] = [
            "purpose": session.purpose.rawValue,
            "is_premium": String(session.subscription.isPremium),
            "billing_source": session.subscription.entitlementSource,
        ]
        if let model = session.linkedAccounts.integrations.compactMap(\.modelAccess).first?.currentModel {
            properties["model"] = model
        }
        if let responsiveness = session.conversationSettings?.currentResponsiveness.rawValue {
            properties["responsiveness"] = responsiveness
        }
        if let usage = session.linkedAccounts.usageLimits.first {
            properties["usage_exhausted"] = String(usage.exhausted)
            properties["usage_percent"] = String(usage.wholePercent)
        }
        return properties
    }

    private func firstNonBlank(_ values: String?...) -> String? {
        values
            .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }
            .first { !$0.isEmpty }
    }

    private func dedupe<T, K: Hashable>(_ values: [T], by key: (T) -> K) -> [T] {
        var seen = Set<K>()
        return values.filter { value in
            seen.insert(key(value)).inserted
        }
    }
}

extension WebsiteUsageLimitSummary {
    var fractionUsed: Double { max(0, min(1, percentage)) }
    var wholePercent: Int { Int((fractionUsed * 100).rounded()) }
}
