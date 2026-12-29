import SwiftUI

struct InboxView: View {
    @Environment(Workspace.self) private var workspace
    var compose: () -> Void
    @State private var search = ""
    @State private var selection: String?
    @State private var unreadOnly = false

    private var results: [ThreadSummary] {
        workspace.threads.filter { thread in
            let key = thread.id
            return workspace.snapshot.matches(device: key.deviceId, key: key.simKey, filter: selection)
                && (!unreadOnly || !thread.unread.isEmpty)
                && (search.isEmpty || key.number.localizedStandardContains(search)
                    || thread.timeline.contains { $0.body.localizedStandardContains(search) })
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
            if rows.isEmpty {
                if workspace.isSyncing && workspace.snapshot.lastSync == nil {
                    HStack { Spacer(); ProgressView("正在读取短信…"); Spacer() }
                        .listRowSeparator(.hidden)
                } else {
                    let filtered = !search.isEmpty || selection != nil || unreadOnly
                    ContentUnavailableView(filtered ? "没有匹配的短信" : "还没有短信",
                        systemImage: filtered ? "magnifyingglass" : "bubble.left.and.bubble.right",
                        description: Text(filtered ? "试试其他关键词或筛选条件。" : "在设备页配对留守手机后，新的短信会出现在这里。"))
                        .listRowSeparator(.hidden)
                }
            }
            ForEach(rows) { thread in
                threadLink(thread)
            }
        }
        .listStyle(.plain)
        .navigationTitle(unreadOnly ? "未读短信" : "短信")
        .searchable(text: $search, prompt: "号码或短信内容")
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

    private func threadLink(_ thread: ThreadSummary) -> some View {
        let match = search.isEmpty ? nil : thread.timeline.last { $0.body.localizedStandardContains(search) }
        let unread = thread.unread
        return NavigationLink(value: MessageRoute(key: thread.id, target: match?.id)) {
            ThreadRow(thread: thread, preview: match ?? thread.last)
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
            CopyAction(value: thread.last.body)
            CopyAction(value: thread.id.number, label: "复制发件人")
        } preview: {
            VStack(alignment: .leading, spacing: 12) {
                Text(thread.id.number).font(.headline)
                ForEach(thread.timeline.suffix(3)) { row in
                    Text(row.body).lineLimit(4)
                }
            }.padding().frame(maxWidth: 300, alignment: .leading)
        }
    }
}

private struct ThreadRow: View {
    @Environment(Workspace.self) private var workspace
    let thread: ThreadSummary
    let preview: Entry

    var body: some View {
        let key = thread.id
        let card = workspace.snapshot.sim(device: key.deviceId, key: key.simKey)
        HStack(alignment: .top, spacing: 12) {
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
            VStack(alignment: .leading, spacing: 5) {
                HStack {
                    Text(thread.messages.last?.sender ?? key.number).font(.headline).lineLimit(1)
                    Spacer(minLength: 6)
                    RowTime(time: preview.at)
                }
                Text(preview.body.isEmpty ? "（空短信）" : preview.body)
                    .font(.subheadline).lineLimit(2).foregroundStyle(.secondary)
                HStack {
                    SIMLabel(device: key.deviceId, key: key.simKey)
                    Spacer()
                    if !thread.unread.isEmpty {
                        Text(thread.unread.count.formatted()).font(.caption2.bold()).monospacedDigit()
                            .foregroundStyle(.white).padding(.horizontal, 7).frame(minHeight: 18)
                            .background(Color.brand, in: Capsule())
                            .accessibilityLabel("\(thread.unread.count) 条未读")
                    }
                }
            }
        }.padding(.vertical, 6)
    }
}
