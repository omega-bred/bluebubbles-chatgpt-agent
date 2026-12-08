import BlueChatAgentClient
import SwiftUI

struct UsagePanel: View {
    let usage: WebsiteUsageLimitSummary

    private var title: String {
        let label = usage.limitLabel.trimmingCharacters(in: .whitespacesAndNewlines)
        return label.isEmpty ? "Monthly assistant responses" : label
    }

    private var summary: String {
        usage.exhausted
            ? "Monthly responses are used up until the reset."
            : "\(formatCount(usage.remaining)) responses remain this month."
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .top, spacing: 14) {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Usage")
                        .font(.headline)
                    Text(title)
                        .font(.subheadline.weight(.semibold))
                    Text(summary)
                        .font(.callout)
                        .foregroundStyle(.secondary)
                }
                Spacer(minLength: 8)
                UsageBadge(usage: usage)
            }
            UsageBar(fraction: usage.fractionUsed)
            HStack(spacing: 10) {
                UsageMetric(label: "Used", value: formatCount(usage.used))
                UsageMetric(label: "Remaining", value: formatCount(usage.remaining))
                UsageMetric(label: "Limit", value: formatCount(usage.limit))
            }
            Text("Resets \(DateFormatter.localizedString(from: usage.windowEnd, dateStyle: .medium, timeStyle: .short))")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding()
        .background(
            LinearGradient(
                colors: [
                    Color.green.opacity(0.18),
                    Color.blue.opacity(0.10),
                    Color(.secondarySystemBackground),
                ],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
        )
        .clipShape(RoundedRectangle(cornerRadius: 8))
    }

    private func formatCount(_ value: Int64) -> String {
        NumberFormatter.localizedString(from: NSNumber(value: value), number: .decimal)
    }
}

private struct UsageBadge: View {
    let usage: WebsiteUsageLimitSummary

    var body: some View {
        ZStack {
            Circle()
                .stroke(Color.secondary.opacity(0.18), lineWidth: 9)
            Circle()
                .trim(from: 0, to: usage.fractionUsed)
                .stroke(
                    AngularGradient(
                        colors: [.green, .blue, .green],
                        center: .center
                    ),
                    style: StrokeStyle(lineWidth: 9, lineCap: .round)
                )
                .rotationEffect(.degrees(-90))
            VStack(spacing: 1) {
                Text("\(usage.wholePercent)%")
                    .font(.headline.weight(.bold))
                Text("used")
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(.secondary)
            }
        }
        .frame(width: 72, height: 72)
        .accessibilityLabel("\(usage.wholePercent) percent used")
    }
}

private struct UsageBar: View {
    let fraction: Double

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(Color.secondary.opacity(0.16))
                Capsule()
                    .fill(
                        LinearGradient(
                            colors: [.green, .blue],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                    )
                    .frame(width: fillWidth(in: proxy.size.width))
            }
        }
        .frame(height: 10)
        .accessibilityHidden(true)
    }

    private func fillWidth(in width: CGFloat) -> CGFloat {
        fraction <= 0 ? 0 : max(8, width * fraction)
    }
}

private struct UsageMetric: View {
    let label: String
    let value: String

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(label)
                .font(.caption2.weight(.bold))
                .foregroundStyle(.secondary)
            Text(value)
                .font(.caption.weight(.semibold))
                .lineLimit(1)
                .minimumScaleFactor(0.75)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
