import SwiftUI

struct SettingsView: View {
    @Environment(Workspace.self) private var workspace
    @State private var loggingOut = false
    @State private var clearing = false
    @State private var signingOut = false

    var body: some View {
        List {
            Section {
                HStack(spacing: 14) {
                    Image(systemName: "server.rack")
                        .font(.title2).foregroundStyle(.white)
                        .frame(width: 48, height: 48)
                        .background(Color.brand.gradient, in: .rect(cornerRadius: 13))
                    VStack(alignment: .leading, spacing: 3) {
                        Text(workspace.api.origin).font(.headline).textSelection(.enabled)
                        if let date = workspace.snapshot.lastSync, !workspace.missedRefresh {
                            Text("上次同步 \(date.formatted(date: .abbreviated, time: .shortened))")
                                .font(.caption).foregroundStyle(.secondary)
                        } else { Text("已登录").font(.caption).foregroundStyle(.secondary) }
                    }
                }
                SyncNotice()
            }
            Section {
                NavigationLink { NotificationSettings() } label: {
                    LabeledContent {
                        Text(workspace.credentials.subscription != nil ? "已订阅" :
                            (Notifications.configured ? "未订阅" : "未配置"))
                        .font(.subheadline)
                    } label: { Label("通知与快捷回复", systemImage: "bell.badge.fill") }
                }
                NavigationLink { SessionsView() } label: {
                    Label("登录设备", systemImage: "lock.shield.fill")
                }
            }
            Section {
                Button { clearing = true } label: { Label("清空本地缓存", systemImage: "internaldrive") }
                    .disabled(workspace.isSyncing)
                    .confirmationDialog("清空最近记录？", isPresented: $clearing, titleVisibility: .visible) {
                        Button("清空缓存", role: .destructive) { workspace.clearRecent() }
                    } message: { Text("仅清除本机加密缓存，保留服务器记录和待核对的发件。") }
                LabeledContent {
                    Text(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "")
                } label: { Label("SIMLink", systemImage: "info.circle") }
            }
            Section {
                Button(signingOut ? "正在退出…" : "退出登录", role: .destructive) { loggingOut = true }
                    .disabled(signingOut)
                    .confirmationDialog("退出当前服务器？", isPresented: $loggingOut, titleVisibility: .visible) {
                        Button("退出登录", role: .destructive) {
                            signingOut = true
                            Task { await workspace.logout(); signingOut = false }
                        }
                    } message: {
                        Text(workspace.pending == nil
                            ? "将清除本机缓存和通知，留守手机继续同步。"
                            : "仍有待核对短信。退出将清除本机缓存和通知，请先核对，勿直接重发。")
                    }
            }
        }
        .navigationTitle("设置")
    }
}

private struct NotificationSettings: View {
    @Environment(Workspace.self) private var workspace
    @State private var supported: Bool?
    @State private var busy = false
    @State private var testSent = false
    private let notifications = Notifications.shared

    var body: some View {
        List {
            Section {
                if let id = workspace.credentials.subscription {
                    Label("此 iPhone 已订阅", systemImage: "checkmark.circle")
                    Button("发送测试通知") {
                        busy = true
                        Task {
                            defer { busy = false }
                            do {
                                try await workspace.api.write("/push/native/\(id)/test")
                                testSent = true
                            } catch { workspace.show(error) }
                        }
                    }
                    if testSent { Text("测试通知已提交").font(.footnote) }
                    Button("停止接收通知", role: .destructive) {
                        busy = true
                        Task { await workspace.disableNotifications(); busy = false }
                    }
                } else if !Notifications.configured {
                    Label("此版本未启用 APNs", systemImage: "bell.slash")
                    Text("需安装带推送权限的签名版本。").font(.footnote)
                } else if let supported {
                    if supported {
                        Button(notifications.requested ? "正在注册…" : "开启此设备的通知") {
                            Task { await notifications.enable() }
                        }.disabled(notifications.requested)
                    } else { Text("当前服务器未配置 APNs。") }
                } else { ProgressView("正在检查服务器…") }
                if let failure = notifications.failure {
                    Text(failure).foregroundStyle(.red)
                    Button("打开系统设置") {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                }
            } header: { Text("新短信与未接来电") } footer: {
                if workspace.credentials.subscription != nil || supported == true {
                    Text("通知隐藏正文。长按回复只生成草稿，需解锁确认发送。")
                }
            }.disabled(busy)
        }
        .navigationTitle("通知与快捷回复").navigationBarTitleDisplayMode(.inline)
        .task {
            struct Capability: Decodable { let apns: Bool }
            guard Notifications.configured else { return }
            do {
                let result: Capability = try await workspace.api.request("/push/native")
                supported = result.apns
            } catch {
                supported = false
                if (error as? ClientError)?.status != 404 { workspace.show(error) }
            }
        }
    }
}

private struct SessionsView: View {
    @Environment(Workspace.self) private var workspace
    @State private var sessions: [LoginSession] = []
    @State private var revoking: LoginSession?
    @State private var loading = true

    var body: some View {
        List {
            if loading { ProgressView("正在读取登录记录…") }
            ForEach(sessions) { session in
                HStack {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(session.name).font(.headline)
                        if let active = session.lastActiveAt {
                            Text(active.timestamp.formatted(date: .abbreviated, time: .shortened))
                                .foregroundStyle(.secondary).font(.caption)
                        }
                    }
                    Spacer()
                    if session.current { Text("当前设备").foregroundStyle(.secondary).font(.subheadline) }
                    else {
                        Button("撤销", role: .destructive) { revoking = session }
                            .buttonStyle(.borderless).accessibilityLabel("撤销 \(session.name) 的登录")
                    }
                }
            }
        }
        .navigationTitle("登录设备")
        .task { await load() }
        .refreshable { await load() }
        .confirmationDialog("撤销 \(revoking?.name ?? "此设备") 的登录？", isPresented: Binding(
            get: { revoking != nil }, set: { if !$0 { revoking = nil } }
        ), titleVisibility: .visible, presenting: revoking) { item in
            Button("撤销登录", role: .destructive) {
                Task {
                    do { try await workspace.api.write("/auth/sessions/\(item.id)", method: "DELETE"); await load() }
                    catch { workspace.show(error) }
                }
            }
        }
    }

    private func load() async {
        struct Page: Decodable { let sessions: [LoginSession] }
        defer { loading = false }
        do {
            let result: Page = try await workspace.api.request("/auth/sessions")
            sessions = result.sessions
        } catch { workspace.show(error) }
    }
}
