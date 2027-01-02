import SwiftUI

enum Area: Hashable { case inbox, calls, devices, settings }
struct MessageRoute: Hashable {
    let key: RecordKey
    var target: String?
    var reply: String?
}

struct MainTabs: View {
    @Environment(Workspace.self) private var workspace
    @State private var tab: Area

    init(initial: Area = .inbox) {
        _tab = State(initialValue: initial)
    }

    @State private var messages: [MessageRoute] = []
    @State private var calls: [Int] = []
    @State private var composing = false
    private let notifications = Notifications.shared

    var body: some View {
        TabView(selection: $tab) {
            Tab("短信", systemImage: "message.fill", value: Area.inbox) {
                NavigationStack(path: $messages) {
                    InboxView(compose: { composing = true }, showDevices: { tab = .devices })
                        .navigationDestination(for: MessageRoute.self) { ConversationView(route: $0) }
                }
            }.badge(workspace.unread)
            Tab("来电", systemImage: "phone.fill", value: Area.calls) {
                NavigationStack(path: $calls) {
                    CallsView().navigationDestination(for: Int.self) { CallDetail(id: $0) }
                }
            }
            Tab("设备", systemImage: "iphone.gen3", value: Area.devices) {
                NavigationStack { DevicesView() }
            }
            Tab("设置", systemImage: "gearshape.fill", value: Area.settings) {
                NavigationStack { SettingsView() }
            }
        }
        .tabBarMinimizeBehavior(.onScrollDown)
        .sheet(isPresented: $composing) {
            ComposeView { key in
                composing = false
                messages = [MessageRoute(key: key)]
            }
        }
        .alert("SIMLink", isPresented: Binding(
            get: { workspace.alert != nil && !composing },
            set: { if !$0 { workspace.alert = nil } }
        )) { Button("好") {} } message: { Text(workspace.alert ?? "") }
        .task(id: notifications.route?.id) {
            guard let event = notifications.route else { return }
            await open(event)
            if notifications.route == event { notifications.route = nil }
        }
        .task(id: notifications.registrationID) {
            guard let token = notifications.token else { return }
            await workspace.setRegistration(token, force: notifications.requested)
            notifications.requested = false
        }
    }

    private func open(_ event: RemoteEvent) async {
        guard event.sessionID == workspace.credentials.sessionID else { return }
        do {
            if event.key.hasPrefix("test:") {
                tab = .settings
                return
            }
            guard let id = event.sequence else { return }
            composing = false
            if event.key.hasPrefix("message:") {
                let message = try await workspace.resolveMessage(id)
                try Task.checkCancellation()
                tab = .inbox
                messages = [MessageRoute(key: message.key, target: event.key, reply: event.reply)]
            } else {
                try await workspace.resolveCall(id)
                try Task.checkCancellation()
                tab = .calls
                calls = [id]
            }
        } catch { workspace.show(error) }
    }
}

extension Color {
    static let brand = Color(red: 8.0 / 255, green: 102.0 / 255, blue: 230.0 / 255)
    static let brandInk = Color(uiColor: UIColor { traits in
        if traits.userInterfaceStyle == .dark { return UIColor(red: 0.38, green: 0.65, blue: 1, alpha: 1) }
        return UIColor(red: 8 / 255, green: 102 / 255, blue: 230 / 255, alpha: 1)
    })
    static let cardColors: [Color] = [.brandInk, .indigo, .teal, .purple, .orange]
    static func card(_ sim: SIM?) -> Color {
        guard let sim else { return .secondary }
        return cardColors[sim.slotIndex % cardColors.count]
    }
}

struct SyncNotice: View {
    @Environment(Workspace.self) private var workspace

    var body: some View {
        if workspace.missedRefresh {
            Button {
                Task { await workspace.refresh() }
            } label: {
                HStack {
                    Image(systemName: "wifi.exclamationmark")
                    VStack(alignment: .leading) {
                        Text(workspace.isSyncing ? "正在同步…" : "同步中断").fontWeight(.medium)
                        if let last = workspace.snapshot.lastSync {
                            Text("上次同步 \(last.formatted(date: .abbreviated, time: .shortened))")
                                .foregroundStyle(.secondary)
                        }
                    }
                    Spacer()
                    Label("重试", systemImage: "arrow.clockwise").labelStyle(.titleAndIcon)
                }.font(.subheadline)
            }
            .disabled(workspace.isSyncing)
            .accessibilityHint("重新同步")
        }
    }
}

struct CardStrip: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(Workspace.self) private var workspace
    @Binding var selection: String?
    @Namespace private var indicator
    private var active: [SIM] { workspace.snapshot.sims.filter { $0.state == "active" } }

    var body: some View {
        ScrollViewReader { reader in
            ScrollView(.horizontal) {
                HStack(spacing: 22) {
                    item(nil, title: "全部 SIM").id("")
                    ForEach(active) { card in
                        item(card.id, title: workspace.name(card), color: .card(card)).id(card.id)
                    }
                    item("history", title: "历史与未知").id("history")
                }
                .padding(.horizontal, 20)
            }
            .scrollIndicators(.hidden)
            .onChange(of: selection) {
                withAnimation(reduceMotion ? nil : .snappy) {
                    reader.scrollTo(selection ?? "", anchor: .center)
                }
            }
        }
        .onChange(of: active.map(\.id)) {
            if let selection, selection != "history", !active.contains(where: { $0.id == selection }) {
                self.selection = nil
            }
        }
    }

    private func item(_ id: String?, title: String, color: Color? = nil) -> some View {
        Button {
            withAnimation(reduceMotion ? nil : .snappy) { selection = id }
        } label: {
            HStack(spacing: 6) {
                if let color { Circle().fill(color).frame(width: 7, height: 7) }
                Text(title).lineLimit(1).font(.subheadline.weight(selection == id ? .bold : .medium))
            }
            .foregroundStyle(selection == id ? Color.brandInk : Color.secondary)
            .frame(minHeight: 48)
            .overlay(alignment: .bottom) {
                if selection == id {
                    Capsule().fill(Color.brandInk).frame(height: 3).matchedGeometryEffect(id: "sim", in: indicator)
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selection == id ? .isSelected : [])
    }
}

struct SIMLabel: View {
    @Environment(Workspace.self) private var workspace
    let device: String
    let key: String?

    var body: some View {
        let card = workspace.snapshot.sim(device: device, key: key)
        HStack(spacing: 5) {
            Image(systemName: "simcard").foregroundStyle(Color.card(card))
            Text(card.map { workspace.name($0) } ?? "SIM 未知").lineLimit(1)
        }.font(.caption.weight(.medium)).foregroundStyle(.secondary)
    }
}

/// Keep the full number visible when Dynamic Type leaves too little room for the clock.
struct RecordHeading: View {
    let title: String
    let time: Int
    var emphasized = false
    var color = Color.primary

    private var name: some View {
        Text(title).font(.body.weight(emphasized ? .semibold : .medium)).foregroundStyle(color)
    }

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                name.fixedSize()
                Spacer(minLength: 0)
                RowTime(time: time).fixedSize()
            }
            VStack(alignment: .leading, spacing: 3) {
                name.lineLimit(2).truncationMode(.middle)
                RowTime(time: time)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct RowTime: View {
    let time: Int
    var body: some View {
        Text(time.timestamp, style: Calendar.current.isDateInToday(time.timestamp) ? .time : .date)
            .font(.caption).foregroundStyle(.secondary).monospacedDigit().lineLimit(1)
    }
}

struct CopyAction: View {
    let value: String
    var label = "复制正文"

    var body: some View {
        Button(label, systemImage: "doc.on.doc") {
            UIPasteboard.general.setItems([["public.utf8-plain-text": value]], options: [
                .localOnly: true, .expirationDate: Date().addingTimeInterval(120)
            ])
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            UIAccessibility.post(notification: .announcement, argument: "已复制")
        }
    }
}
