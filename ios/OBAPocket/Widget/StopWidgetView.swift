import SwiftUI
import WidgetKit

/// The Home Screen and Lock Screen widget: a saved stop's next buses. In the
/// app's module (the widget extension compiles it too) so the app's tests
/// can render it.
struct StopWidgetView: View {
    let entry: StopWidgetEntry
    let family: WidgetFamily

    var body: some View {
        content
            // Past this, the small size can't fit a stop and its next bus;
            // the Lock Screen sizes grow further, dropping lines to fit.
            .dynamicTypeSize(...(family.isAccessory ? .accessibility3 : .xxxLarge))
            .widgetURL(entry.content.url)
    }

    @ViewBuilder private var content: some View {
        switch (entry.content, family) {
        case let (.board(board), .accessoryInline):
            InlineBoard(board: board)
        case let (.board(board), .accessoryRectangular):
            RectangularBoard(board: board)
        case let (.board(board), .systemMedium):
            MediumBoard(board: board)
        case let (.board(board), _):
            SmallBoard(board: board)
        case (_, .accessoryInline):
            Text(message)
        default:
            WidgetMessage(
                title: entry.content.messageTitle(), text: message, compact: family == .accessoryRectangular
            )
        }
    }

    private var message: String { entry.content.message() }
}

private extension WidgetFamily {
    var isAccessory: Bool {
        self == .accessoryRectangular || self == .accessoryInline
    }
}

/// "As of 8:52 PM", or "Scheduled times · 8:52 PM" without real-time:
/// widgets refresh when iOS allows, so the time always shows.
private func statusText(_ board: StopWidgetBoard) -> Text {
    Text(verbatim: board.status())
}

private var noBusesText: Text { Text(ArrivalWindow.noBuses) }

/// The stop's name, as the agency writes it.
private struct StopTitle: View {
    let title: String
    let font: Font

    var body: some View {
        Text(verbatim: title)
            .font(font)
            .lineLimit(1)
            .accessibilityAddTraits(.isHeader)
    }
}

/// Small: the next bus large, how it's running, then the two after it.
private struct SmallBoard: View {
    let board: StopWidgetBoard

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            StopTitle(title: board.title, font: .caption.weight(.semibold))
            if let coming = board.nextAndAfter {
                // As many of the following buses as fit the text size.
                ViewThatFits(in: .vertical) {
                    ForEach([2, 1, 0], id: \.self) { count in
                        buses(coming.next, Array(coming.after.prefix(count)))
                    }
                }
            } else {
                noBusesText
                    .font(.caption)
                    .foregroundStyle(Color.secondaryText)
                Spacer(minLength: 0)
            }
            statusText(board)
                .font(.caption2)
                .foregroundStyle(Color.secondaryText)
                .lineLimit(2)
                .fixedSize(horizontal: false, vertical: true)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .accessibilityElement(children: .combine)
    }

    private func badge(_ row: ArrivalRow) -> some View {
        RouteBadge(route: row.route, colors: row.badge, compact: true)
    }

    private func minutes(_ row: ArrivalRow) -> some View {
        MinutesText(
            row: row, numberFont: .title.weight(.semibold), unitFont: .caption.weight(.medium),
            color: .secondaryText
        )
    }

    private func buses(_ first: ArrivalRow, _ next: [ArrivalRow]) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            VStack(alignment: .leading, spacing: 0) {
                // The minutes go under the badge when both won't fit on a
                // line (long words for "min", large text).
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .center, spacing: 6) {
                        badge(first).fixedSize()
                        Spacer(minLength: 0)
                        minutes(first)
                    }
                    VStack(alignment: .leading, spacing: 0) {
                        badge(first)
                        minutes(first)
                    }
                }
                Text(first.status)
                    .font(.caption2.weight(.medium))
                    .foregroundStyle(Color.secondaryText)
                    .lineLimit(1)
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(first.accessibilityLabel)
            ForEach(next) { row in
                HStack(spacing: 4) {
                    Text(verbatim: row.route)
                        .font(.caption2.weight(.bold))
                        .strikethrough(row.isCanceled)
                        .lineLimit(1)
                        .environment(\.layoutDirection, .leftToRight)
                    Spacer(minLength: 2)
                    Text(row.minutes)
                        .font(.caption2.weight(.semibold))
                        .monospacedDigit()
                        .foregroundStyle(Color.secondaryText)
                        .lineLimit(1)
                        .fixedSize()
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(row.accessibilityLabel)
            }
            Spacer(minLength: 0)
        }
    }
}

/// Medium: up to four buses, each with its badge, headsign and minutes.
private struct MediumBoard: View {
    let board: StopWidgetBoard

    private var title: some View {
        StopTitle(title: board.title, font: .subheadline.weight(.semibold))
    }

    private var status: some View {
        statusText(board)
            .font(.caption2)
            .foregroundStyle(Color.secondaryText)
            .lineLimit(1)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            // The status under the stop's name when both won't fit beside
            // each other ("Scheduled times · 8:52 PM" at large text).
            // The name asks for only part of the width, so a long one
            // still truncates beside a status that fits, as before, rather
            // than stacking and costing a bus.
            ViewThatFits(in: .horizontal) {
                HStack(alignment: .firstTextBaseline) {
                    title.frame(idealWidth: 120, alignment: .leading)
                    Spacer(minLength: 8)
                    status.layoutPriority(1)
                }
                VStack(alignment: .leading, spacing: 0) {
                    title
                    status
                }
            }
            if board.rows.isEmpty {
                noBusesText
                    .font(.subheadline)
                    .foregroundStyle(Color.secondaryText)
                Spacer(minLength: 0)
            } else {
                ViewThatFits(in: .vertical) {
                    ForEach([4, 3, 2, 1], id: \.self) { count in
                        rows(Array(board.rows.prefix(count)))
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .accessibilityElement(children: .combine)
    }

    private func rows(_ rows: [ArrivalRow]) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            ForEach(rows) { row in
                HStack(spacing: 8) {
                    RouteBadge(route: row.route, colors: row.badge, compact: true, dimmed: row.isCanceled)
                    Text(verbatim: row.headsign)
                        .font(.footnote)
                        .strikethrough(row.isCanceled)
                        .foregroundStyle(row.isCanceled ? Color.secondaryText : Color.primary)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    MinutesText(
                        row: row, numberFont: .headline, unitFont: .caption.weight(.medium),
                        color: .secondaryText
                    )
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(row.accessibilityLabel)
            }
            Spacer(minLength: 0)
        }
    }
}

/// Lock Screen, rectangular: the next bus, where it's going, and the time.
private struct RectangularBoard: View {
    let board: StopWidgetBoard

    var body: some View {
        // At large text sizes, the headsign gives way, then the status's
        // second line (a long "Scheduled times" is cut short), then the
        // status.
        ViewThatFits(in: .vertical) {
            lines(headsign: true, statusLines: 2)
            lines(headsign: false, statusLines: 2)
            lines(headsign: false, statusLines: 1)
            lines(headsign: false, statusLines: 0)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .accessibilityElement(children: .combine)
    }

    private func lines(headsign: Bool, statusLines: Int) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if let first = board.nextAndAfter?.next {
                HStack(spacing: 4) {
                    Text(verbatim: first.route)
                        .fontWeight(.bold)
                        .environment(\.layoutDirection, .leftToRight)
                    Spacer(minLength: 2)
                    Text(first.minutes).monospacedDigit().fixedSize()
                }
                .font(.headline)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(first.accessibilityLabel)
                if headsign {
                    Text(verbatim: first.headsign)
                        .font(.caption)
                        .accessibilityHidden(true)
                }
            } else {
                StopTitle(title: board.title, font: .headline)
                if headsign { noBusesText.font(.caption) }
            }
            if statusLines > 0 {
                statusText(board).font(.caption2).lineLimit(statusLines)
            }
        }
        .lineLimit(1)
    }
}

/// Lock Screen, one line above the clock: "E Line · 4 min".
private struct InlineBoard: View {
    let board: StopWidgetBoard

    var body: some View {
        if let first = board.nextAndAfter?.next {
            Text(verbatim: "\(first.route) · \(first.minutes)")
                .accessibilityLabel(first.accessibilityLabel)
        } else {
            noBusesText
        }
    }
}

/// Why there are no buses to show, with the app's bus.
private struct WidgetMessage: View {
    /// Above the words ("Stop 431"), if anything.
    let title: String?
    let text: String
    let compact: Bool
    /// The bus grows with the text, as the symbol it replaced did.
    @ScaledMetric(relativeTo: .title2) private var busSize: CGFloat = 26

    var body: some View {
        // The bus gives way to the words at large text sizes.
        ViewThatFits(in: .vertical) {
            message(bus: !compact)
            message(bus: false)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }

    private func message(bus: Bool) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            if bus {
                // The app's own bus, as on the map's pins.
                BusGlyph()
                    .stroke(Color(Palette.accent), style: StrokeStyle(lineWidth: 2.2, lineCap: .round, lineJoin: .round))
                    .frame(width: busSize, height: busSize)
                    .accessibilityHidden(true)
            }
            if let title {
                Text(title)
                    .font(compact ? .caption.weight(.semibold) : .subheadline.weight(.semibold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
            }
            if compact {
                // The Lock Screen size is short: shrink rather than clip.
                Text(text)
                    .font(.caption)
                    .minimumScaleFactor(0.5)
            } else {
                Text(text)
                    .font(.footnote.weight(.medium))
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}
