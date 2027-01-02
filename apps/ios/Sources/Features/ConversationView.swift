import SwiftUI

struct ConversationView: View {
    @Environment(Workspace.self) private var workspace
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let route: MessageRoute
    @State private var seen = Set<Int>()
    @State private var visible = Set<Int>()
    @State private var focus: String?
    @State private var imported = false
    @State private var replaceDraft = false
    @State private var atBottom = true
    @State private var positioned = false
    @State private var onScreen = false
    var trackReading = true

    private var timeline: [Entry] {
        workspace.threads.first { $0.id == route.key }?.timeline ?? []
    }
    private var original: SIM? {
        workspace.snapshot.sim(device: route.key.deviceId, key: route.key.simKey)
    }
    private var text: Binding<String> {
        Binding(get: { workspace.drafts[route.key] ?? "" },
                set: { workspace.drafts[route.key] = $0 })
    }

    var body: some View {
        let events = timeline
        ScrollViewReader { reader in
            ScrollView {
                LazyVStack(spacing: 14) {
                    ForEach(Array(events.enumerated()), id: \.element.id) { index, event in
                        if index == 0 || !Calendar.current.isDate(events[index - 1].at.timestamp, inSameDayAs: event.at.timestamp) {
                            Text(event.at.timestamp, style: .date)
                                .font(.caption.weight(.medium)).foregroundStyle(.secondary).padding(.vertical, 4)
                        }
                        Bubble(event: event, focused: focus == event.id)
                            .id(event.id)
                            .onScrollVisibilityChange(threshold: 0.08) { showing in
                                if case .received(let row) = event {
                                    if showing { visible.insert(row.sequence) }
                                    else { visible.remove(row.sequence) }
                                    markVisible()
                                }
                            }
                    }
                    Color.clear.frame(height: 1).id("end")
                        .onScrollVisibilityChange { atBottom = $0 }
                }
                .padding(.horizontal, 18).padding(.vertical)
            }
            .defaultScrollAnchor(.bottom, for: .initialOffset)
            .scrollDismissesKeyboard(.interactively)
            .overlay(alignment: .bottomTrailing) {
                if !atBottom {
                    Button("最新消息", systemImage: "arrow.down") {
                        withAnimation(reduceMotion ? nil : .snappy) { reader.scrollTo("end", anchor: .bottom) }
                    }.labelStyle(.iconOnly).buttonStyle(.glass).controlSize(.large).padding()
                }
            }
            .task {
                if let target = route.target {
                    focus = target
                    reader.scrollTo(target, anchor: .center)
                }
                await Task.yield()
                positioned = true
                markVisible()
            }
            .onChange(of: phase) { markVisible() }
            .onChange(of: events.last?.id) {
                if atBottom { withAnimation(reduceMotion ? nil : .snappy) { reader.scrollTo("end", anchor: .bottom) } }
            }
            .safeAreaInset(edge: .bottom) { composer }
        }
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .tabBar)
        .toolbar {
            ToolbarItem(placement: .principal) {
                VStack(spacing: 1) {
                    Text(displayNumber(events)).font(.headline).lineLimit(1).truncationMode(.middle)
                    SIMLabel(device: route.key.deviceId, key: route.key.simKey)
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Menu("会话操作", systemImage: "ellipsis") {
                    CopyAction(value: route.key.number, label: "复制号码")
                }
            }
        }
        .onDisappear { onScreen = false }
        .onAppear {
            onScreen = true
            markVisible()
            if !imported, let reply = route.reply, !reply.isEmpty {
                imported = true
                if text.wrappedValue.isEmpty { text.wrappedValue = reply } else { replaceDraft = true }
            }
        }
        .confirmationDialog("使用通知回复替换当前草稿？", isPresented: $replaceDraft, titleVisibility: .visible) {
            Button("替换草稿") { text.wrappedValue = route.reply ?? "" }
            Button("保留原草稿", role: .cancel) {}
        }
    }

    private func displayNumber(_ events: [Entry]) -> String {
        for event in events.reversed() {
            if case .received(let item) = event { return item.sender }
        }
        return route.key.number
    }

    private func markVisible() {
        guard trackReading && onScreen && positioned && phase == .active else { return }
        let fresh = visible.subtracting(seen)
        guard !fresh.isEmpty else { return }
        seen.formUnion(fresh)
        let messages = fresh.compactMap { workspace.snapshot.messages[$0] }.filter { !$0.isRead }
        if !messages.isEmpty { Task { await workspace.mark(messages, read: true) } }
    }

    @ViewBuilder private var composer: some View {
        VStack(spacing: 8) {
            if workspace.pending != nil {
                PendingRow().padding().glassEffect(.regular, in: .rect(cornerRadius: 22))
            } else if Phone.international(route.key.number) == nil {
                hint("仅支持回复完整国际号码")
            } else if let original, original.state == "active" {
                if workspace.snapshot.canSend(original) {
                    GlassEffectContainer(spacing: 8) {
                        HStack(alignment: .bottom, spacing: 8) {
                            TextField("短信正文", text: text,
                                      prompt: Text("回复短信").foregroundColor(.secondary), axis: .vertical)
                                .lineLimit(1...5).padding(.horizontal, 16).padding(.vertical, 12)
                                .glassEffect(.regular, in: .rect(cornerRadius: 24))
                            Button("使用 \(workspace.name(original)) 发送短信", systemImage: "arrow.up") {
                                Task {
                                    _ = await workspace.send(sim: original, number: route.key.number,
                                                             text: text.wrappedValue, replyingTo: route.key)
                                }
                            }
                            .labelStyle(.iconOnly).font(.headline.bold())
                            .buttonStyle(.glassProminent).controlSize(.large)
                            .disabled(workspace.sending || text.wrappedValue.trimmed.isEmpty ||
                                      text.wrappedValue.unicodeScalars.count > 1600)
                        }
                    }
                    if text.wrappedValue.unicodeScalars.count > 1400 {
                        MessageLength(count: text.wrappedValue.unicodeScalars.count)
                    }
                    if route.reply != nil && !text.wrappedValue.isEmpty {
                        Text("通知回复草稿，请核对原 SIM 和号码。")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                } else { hint("请在留守手机开启远程发送") }
            } else { hint("原 SIM 不可用，无法回复") }
        }.padding(.horizontal, 14).padding(.vertical, 6)
    }

    private func hint(_ title: String) -> some View {
        Text(title).font(.subheadline).foregroundStyle(.secondary)
            .frame(maxWidth: .infinity).padding(14).glassEffect()
    }
}

private struct Bubble: View {
    let event: Entry
    let focused: Bool

    var body: some View {
        switch event {
        case .received:
            VStack(alignment: .leading, spacing: 5) {
                bubble(outgoing: false)
                Text(event.at.timestamp, style: .time)
                    .font(.caption).foregroundStyle(.secondary).padding(.leading, 5)
            }
            .frame(maxWidth: .infinity, alignment: .leading).padding(.trailing, 40)
        case .sent(let command):
            VStack(alignment: .trailing, spacing: 2) {
                bubble(outgoing: true)
                CommandFooter(command: command)
            }
            .frame(maxWidth: .infinity, alignment: .trailing).padding(.leading, 40)
        }
    }

    private func bubble(outgoing: Bool) -> some View {
        Text(event.body.isEmpty ? "（空短信）" : event.body)
            .textSelection(.enabled).padding(.horizontal, 14).padding(.vertical, 11)
            .foregroundStyle(outgoing ? Color.white : Color.primary)
            .background(outgoing ? Color.brand : Color(.secondarySystemBackground),
                        in: .rect(cornerRadius: 19))
            .overlay {
                if focused { RoundedRectangle(cornerRadius: 19).stroke(.orange, lineWidth: 2) }
            }
            .contextMenu { CopyAction(value: event.body) }
    }
}

private struct CommandFooter: View {
    @Environment(Workspace.self) private var workspace
    let command: Command
    @Environment(\.colorScheme) private var scheme
    @State private var details = false
    @State private var cancel = false

    private var color: Color {
        switch command.state {
        case "sent": scheme == .dark ? .green : Color(red: 0.09, green: 0.45, blue: 0.26)
        case "pending", "claimed", "unknown", "partial":
            scheme == .dark ? .orange : Color(red: 0.53, green: 0.32, blue: 0)
        case "failed", "rejected": .red
        default: .secondary
        }
    }

    var body: some View {
        Button {
            details.toggle()
        } label: {
            HStack(spacing: 5) {
                Text(command.createdAt.timestamp, style: .time)
                    .foregroundStyle(.secondary).monospacedDigit().fixedSize()
                if command.state == "sent" { Image(systemName: "checkmark") }
                Text(command.status).multilineTextAlignment(.trailing)
                Image(systemName: details ? "chevron.up" : "chevron.down")
                    .accessibilityHidden(true)
            }
            .font(.caption).foregroundStyle(color).padding(.horizontal, 5)
            .frame(minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityValue(details ? "已展开" : "已折叠")
        .accessibilityHint("查看发件详情")
        if details {
            VStack(alignment: .trailing, spacing: 5) {
                if command.state == "pending" {
                    Text("有效至 \(command.expiresAt.timestamp.formatted(date: .abbreviated, time: .shortened))")
                    Button("取消等待", role: .destructive) { cancel = true }
                        .confirmationDialog("取消这条待发短信？", isPresented: $cancel, titleVisibility: .visible) {
                            Button("取消发送", role: .destructive) { Task { await workspace.cancel(command) } }
                        }
                }
                if ["unknown", "partial"].contains(command.state) {
                    Text("请向收件人核对，不会自动重发。")
                }
                ForEach(command.parts.indices, id: \.self) { i in
                    let code = command.parts[i]
                    Text("第 \(i + 1) 段 · " + (code.map { $0 == -1 ? "系统已发送" : "系统失败（\($0)）" } ?? "待确认"))
                }
            }.font(.footnote).foregroundStyle(.secondary)
        }
    }
}
