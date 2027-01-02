import SwiftUI

// A search hit supplies the row, navigation anchor and copy action together.
struct ThreadPreview: Identifiable {
    let thread: ThreadSummary
    let item: Entry
    let target: String?
    var id: RecordKey { thread.id }

    init?(_ thread: ThreadSummary, search: String) {
        self.thread = thread
        if !search.isEmpty, let hit = thread.timeline.last(where: { $0.body.localizedStandardContains(search) }) {
            item = hit
            target = hit.id
        } else {
            let number = Phone.digits(search)
            guard search.isEmpty || thread.id.number.localizedStandardContains(search) ||
                (!number.isEmpty && thread.id.number.localizedStandardContains(number)) else { return nil }
            item = thread.last
            target = nil
        }
    }
}

struct InboxView: View {
    @Environment(Workspace.self) private var workspace
    var compose: () -> Void
    var showDevices: () -> Void = {}
    @State private var search = ""
    @State private var selection: String?
    @State private var unreadOnly = false

    private var results: [ThreadPreview] {
        workspace.threads.compactMap { thread in
            let key = thread.id
            guard workspace.snapshot.matches(device: key.deviceId, key: key.simKey, filter: selection),
                  !unreadOnly || !thread.unread.isEmpty else { return nil }
            return ThreadPreview(thread, search: search)
        }
    }

    var body: some View {
        let rows = results
        List {
            SyncNotice()
            CardStrip(selection: $selection)
                .listRowInsets(EdgeInsets()).listRowSeparator(.hidden, edges: .top)
            if workspace.pending != nil {
                PendingRow()
            }
            if rows.isEmpty { emptyState.listRowSeparator(.hidden) }
            ForEach(rows) { result in threadLink(result) }
        }
        .listStyle(.plain)
        .navigationTitle(unreadOnly ? "未读短信" : "短信")
        .searchable(text: $search, prompt: "号码或短信内容")
        .scrollDismissesKeyboard(.interactively)
        .refreshable { await workspace.refresh() }
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button(unreadOnly ? "显示全部" : "仅看未读",
                       systemImage: unreadOnly ? "line.3.horizontal.decrease.circle.fill" : "line.3.horizontal.decrease") {
                    unreadOnly.toggle()
                }
                .accessibilityValue(unreadOnly ? "仅显示未读" : "全部")
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button("新建短信", systemImage: "square.and.pencil", action: compose)
            }
        }
    }

    @ViewBuilder private var emptyState: some View {
        if workspace.isSyncing && workspace.snapshot.lastSync == nil {
            ProgressView("正在读取短信…").frame(maxWidth: .infinity)
        } else if !search.isEmpty || selection != nil || unreadOnly {
            ContentUnavailableView {
                Label(unreadOnly && search.isEmpty ? "没有未读短信" : "没有匹配的短信", systemImage: "magnifyingglass")
            } description: {
                EmptyView()
            } actions: {
                Button("清除筛选") { search = ""; selection = nil; unreadOnly = false }
                    .buttonStyle(.glass)
            }
        } else {
            ContentUnavailableView {
                Label("暂无短信", systemImage: "bubble.left.and.bubble.right")
            } description: {
                EmptyView()
            } actions: {
                if workspace.snapshot.devices.isEmpty && workspace.snapshot.lastSync != nil && !workspace.missedRefresh {
                    Button("配对留守手机", action: showDevices).buttonStyle(.glassProminent)
                }
            }
        }
    }

    private func threadLink(_ result: ThreadPreview) -> some View {
        let thread = result.thread
        let unread = thread.unread
        return NavigationLink(value: MessageRoute(key: result.id, target: result.target)) {
            ThreadRow(thread: thread, preview: result.item)
        }
        .swipeActions(edge: .leading) {
            if !thread.messages.isEmpty {
                Button(unread.isEmpty ? "标为未读" : "标为已读",
                       systemImage: unread.isEmpty ? "envelope.badge" : "envelope.open") {
                    let rows = unread.isEmpty ? Array(thread.messages.suffix(1)) : unread
                    Task { await workspace.mark(rows, read: !unread.isEmpty) }
                }.tint(.brand)
            }
        }
        .contextMenu {
            CopyAction(value: result.item.body)
            CopyAction(value: result.id.number, label: "复制号码")
        } preview: {
            VStack(alignment: .leading, spacing: 12) {
                Text(result.id.number).font(.headline)
                if result.target != nil {
                    Text(result.item.body).lineLimit(8)
                } else {
                    ForEach(thread.timeline.suffix(3)) { row in Text(row.body).lineLimit(4) }
                }
            }.padding().frame(maxWidth: 300, alignment: .leading)
        }
    }
}

private struct ThreadRow: View {
    @Environment(Workspace.self) private var workspace
    @Environment(\.dynamicTypeSize) private var typeSize
    let thread: ThreadSummary
    let preview: Entry

    var body: some View {
        let key = thread.id
        let card = workspace.snapshot.sim(device: key.deviceId, key: key.simKey)
        let unread = thread.unread.count
        HStack(alignment: .top, spacing: 12) {
            if !typeSize.isAccessibilitySize {
                ZStack {
                    Circle().fill(Color.card(card).opacity(0.12))
                    if key.number.first?.isLetter == true {
                        Text(String(key.number.prefix(1)).uppercased()).font(.title3.weight(.medium))
                    } else {
                        Image(systemName: "person.fill").font(.title3)
                    }
                }
                .foregroundStyle(Color.card(card)).frame(width: 44, height: 44)
                .accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 5) {
                RecordHeading(title: thread.messages.last?.sender ?? key.number, time: preview.at, emphasized: unread > 0)
                HStack(alignment: .firstTextBaseline, spacing: 4) {
                    if case .sent(let command) = preview {
                        Image(systemName: "arrow.up.right").font(.caption.bold())
                            .foregroundStyle(Color.brandInk).accessibilityLabel("发件，\(command.status)")
                    }
                    Text(preview.body.isEmpty ? "（空短信）" : preview.body)
                        .font(.subheadline).lineLimit(2)
                        .foregroundStyle(unread > 0 ? Color.primary : Color.secondary)
                }
                HStack {
                    SIMLabel(device: key.deviceId, key: key.simKey)
                    Spacer(minLength: 4)
                    if unread > 0 {
                        Text(unread.formatted()).font(.caption.bold()).monospacedDigit()
                            .foregroundStyle(.white).padding(.horizontal, 7).frame(minHeight: 20)
                            .background(Color.brand, in: Capsule())
                            .accessibilityLabel("\(unread) 条未读")
                    }
                }
            }
        }.padding(.vertical, 6)
    }
}
