import SwiftUI

/// A route's name in its colours: "E Line" on red.
struct RouteBadge: View {
    let route: String
    let colors: RouteBadgeColors?
    var compact = false
    var dimmed = false
    @ScaledMetric(relativeTo: .subheadline) private var width: CGFloat = 52
    @ScaledMetric(relativeTo: .subheadline) private var height: CGFloat = 28
    @ScaledMetric(relativeTo: .footnote) private var compactWidth: CGFloat = 48
    @ScaledMetric(relativeTo: .footnote) private var compactHeight: CGFloat = 24
    /// The widest a long name gets (“South Lake Union Streetcar”) before it
    /// wraps, so the headsign beside it keeps room.
    @ScaledMetric(relativeTo: .subheadline) private var maxWidth: CGFloat = 80

    var body: some View {
        // At most `maxWidth`, but no wider than the name needs.
        CappedWidth(maxWidth: max(maxWidth, 80)) {
        // Route names are the agency's: shown as they are, in every language.
        Text(verbatim: route)
            .font((compact ? Font.footnote : .subheadline).weight(.bold))
            // At full size, up to two lines: a long name (route_long_name,
            // say) wraps, then ends in “…”, rather than squeezing the
            // headsign or pushing the minutes off the screen.
            .multilineTextAlignment(.center)
            .lineLimit(2)
            .fixedSize(horizontal: false, vertical: true)
            .foregroundStyle(colors.map { Color($0.text) } ?? Color(.systemBackground))
            .padding(.horizontal, 6)
            .frame(minWidth: min(compact ? compactWidth : width, 72), minHeight: compact ? compactHeight : height)
        }
            // Routes without a colour of their own: the reverse of the text.
            // The label colour, not `.primary`: that turns see-through on
            // the panel's glass.
            .background(colors.map { Color($0.background) } ?? Color(.label), in: .rect(cornerRadius: compact ? 5 : 6))
            .opacity(dimmed ? 0.45 : 1)
            // A route name reads left to right even in Arabic and Persian.
            .environment(\.layoutDirection, .leftToRight)
            // Its full width first; the headsign beside it gives way.
            .layoutPriority(1)
    }
}

/// Offers its view at most `maxWidth`, and is as wide as the view takes:
/// unlike `.frame(maxWidth:)`, which grows to fill it.
private struct CappedWidth: Layout {
    var maxWidth: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = min(proposal.width ?? .infinity, maxWidth)
        return subviews.first?.sizeThatFits(ProposedViewSize(width: width, height: proposal.height)) ?? .zero
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        subviews.first?.place(at: bounds.origin, proposal: ProposedViewSize(bounds.size))
    }
}

/// "4 min" with the number large: the unit may come before or after it, so
/// the number is found in the translated text.
struct MinutesText: View {
    let row: ArrivalRow
    let numberFont: Font
    let unitFont: Font
    var color: Color? = nil

    var body: some View {
        Text(styled)
            .monospacedDigit()
            .foregroundStyle(color ?? Color.tone(row.minutesTone))
            .lineLimit(1)
            .fixedSize()
    }

    private var styled: AttributedString {
        var text = AttributedString(row.minutes)
        guard let number = row.minutesNumber, let range = text.range(of: number) else {
            text.font = numberFont
            return text
        }
        text.font = unitFont
        text[range].font = numberFont
        return text
    }
}

/// One bus: badge, where it's going, when, and how it's running.
struct ArrivalRowView: View {
    let row: ArrivalRow
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        Group {
            if typeSize.isAccessibilitySize {
                // Too big for one line: badge and minutes, then the words.
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        badge
                        Spacer(minLength: 4)
                        minutes
                    }
                    words
                }
            } else {
                HStack(spacing: 12) {
                    badge
                    words
                    Spacer(minLength: 4)
                    minutes
                }
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(row.accessibilityLabel)
    }

    private var badge: some View {
        RouteBadge(route: row.route, colors: row.badge, dimmed: row.isCanceled)
    }

    private var words: some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(verbatim: row.headsign)
                .font(.body)
                .strikethrough(row.isCanceled)
                .foregroundStyle(row.isCanceled ? Color.secondaryText : Color.primary)
                .lineLimit(typeSize.isAccessibilitySize ? nil : 2)
            Text(row.detail)
                .font(.footnote)
                .foregroundStyle(Color.tone(row.tone))
        }
    }

    private var minutes: some View {
        MinutesText(row: row, numberFont: .title2.weight(.semibold), unitFont: .footnote.weight(.medium))
    }
}
