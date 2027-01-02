import SwiftUI

@main
struct SIMLinkApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @State private var account = Account()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            Group {
                if let session = account.session {
                    MainTabs()
                        .environment(session)
                        .id(session.credentials.sessionID)
                        .task(id: phase) {
                            if phase == .active { await session.runForeground() }
                        }
                } else if account.opening {
                    ProgressView("正在验证登录…")
                } else {
                    LoginView(account: account)
                }
            }
            .tint(Color.brandInk)
            .task { if account.opening { await account.restore() } }
            .overlay {
                if phase != .active {
                    ZStack {
                        Color(.systemBackground).ignoresSafeArea()
                        BrandMark()
                    }
                }
            }
        }
    }
}

@MainActor @Observable
final class Account {
    var opening = true
    var session: Workspace?
    var address = UserDefaults.standard.string(forKey: "origin") ?? ""
    var reconnect = false
    var error: String?
    var busy = false

    func restore() async {
        guard session == nil, !busy else { return }
        busy = true
        opening = true
        defer {
            busy = false
            opening = false
        }
        do {
            guard let saved = try Keychain.load() else { return }
            address = saved.origin
            reconnect = true
            let api = try API(saved.origin, cookie: saved.cookie)
            do {
                let info = try await api.verify()
                guard info.id == saved.sessionID else { throw ClientError.changedAccount }
                try open(api, saved: saved)
            } catch {
                api.stop()
                throw error
            }
        } catch {
            if (error as? ClientError)?.status == 401 {
                forget()
            }
            self.error = error.localizedDescription
        }
    }

    func login(_ password: String) async {
        guard !busy else { return }
        busy = true
        error = nil
        defer { busy = false }
        do {
            let api = try API(address)
            do {
                try await api.login(password: password)
                let info = try await api.verify()
                let saved = Credentials(origin: api.origin, cookie: api.cookie, sessionID: info.id)
                try open(api, saved: saved)
            } catch {
                if !api.cookie.isEmpty { try? await api.write("/auth/logout") }
                api.stop()
                throw error
            }
        } catch { self.error = error.localizedDescription }
    }

    private func open(_ api: API, saved: Credentials) throws {
        let storage = try LocalStore(saved)
        let workspace = try Workspace(api: api, credentials: saved, cache: storage)
        try Keychain.save(saved)
        api.unauthorized = { [weak workspace] in workspace?.close() }
        workspace.stop = { [weak self] in self?.session = nil }
        address = api.origin
        UserDefaults.standard.set(address, forKey: "origin")
        error = nil
        reconnect = false
        session = workspace
    }

    func forget() {
        if let saved = try? Keychain.load() { try? LocalStore(saved).clear() }
        Keychain.clear()
        Notifications.shared.signOut()
        reconnect = false
        error = nil
    }
}

struct BrandMark: View {
    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: 22, style: .continuous).fill(Color.brand.gradient)
            Image(systemName: "simcard.2.fill")
                .font(.system(size: 42, weight: .medium)).foregroundStyle(.white)
        }
        .frame(width: 82, height: 82)
        .shadow(color: Color.brand.opacity(0.18), radius: 15, y: 8)
        .accessibilityHidden(true)
    }
}

struct LoginView: View {
    private enum Field: Hashable { case address, password }
    @Bindable var account: Account
    @State private var password = ""
    @State private var forgetting = false
    @FocusState private var focused: Field?

    var body: some View {
        ScrollView {
            VStack(spacing: 24) {
                VStack(spacing: 12) {
                    BrandMark()
                    Text("SIMLink").font(.largeTitle.bold())
                }
                .padding(.vertical, 20)
                if account.reconnect {
                    Label(account.address, systemImage: "lock.shield")
                    Button("重新连接") { Task { await account.restore() } }
                        .buttonStyle(.glassProminent).controlSize(.large)
                    Button("移除本机登录", role: .destructive) { forgetting = true }
                        .confirmationDialog("清除本机缓存？服务器会话仍有效，请在其他客户端撤销。",
                                            isPresented: $forgetting, titleVisibility: .visible) {
                            Button("移除本机登录", role: .destructive) { account.forget() }
                        }
                } else {
                    fields.disabled(account.busy)
                    Button(action: connect) {
                        HStack {
                            if account.busy { ProgressView().tint(.white) }
                            Text(account.busy ? "正在登录…" : "登录").bold()
                        }.frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.glassProminent).controlSize(.large)
                    .disabled(account.address.trimmed.isEmpty || password.isEmpty || account.busy)
                }
                if let error = account.error {
                    Label(error, systemImage: "exclamationmark.circle").font(.subheadline).foregroundStyle(.red)
                }
            }
            .frame(maxWidth: 460).padding(.horizontal, 24).padding(.vertical, 36)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .background {
            LinearGradient(colors: [Color.brand.opacity(0.12), Color(.systemBackground)],
                           startPoint: .topLeading, endPoint: .center).ignoresSafeArea()
        }
    }

    private var fields: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label("HTTPS 服务器", systemImage: "server.rack").font(.subheadline.weight(.medium))
            HStack(spacing: 4) {
                TextField("服务器地址", text: $account.address,
                          prompt: Text(verbatim: "https://sim.example.com").foregroundColor(.secondary))
                    .keyboardType(.URL).textContentType(.URL).textInputAutocapitalization(.never)
                    .autocorrectionDisabled().submitLabel(.next).focused($focused, equals: .address)
                    .onSubmit { focused = .password }
                if focused == .address && !account.address.isEmpty {
                    Button("清除服务器地址", systemImage: "xmark.circle.fill") { account.address = "" }
                        .labelStyle(.iconOnly).foregroundStyle(.secondary).frame(minWidth: 44, minHeight: 44)
                }
            }
            .loginField(active: focused == .address)
            Label("管理员密码", systemImage: "key").font(.subheadline.weight(.medium)).padding(.top, 12)
            SecureField("管理员密码", text: $password, prompt: Text("输入密码").foregroundColor(.secondary))
                .textContentType(.password).focused($focused, equals: .password).submitLabel(.go)
                .onSubmit { connect() }.loginField(active: focused == .password)
        }
    }

    private func connect() {
        guard !password.isEmpty, !account.address.trimmed.isEmpty, !account.busy else { return }
        focused = nil
        Task { await account.login(password); if account.session != nil { password = "" } }
    }
}

private extension View {
    func loginField(active: Bool) -> some View {
        padding(.horizontal, 15).frame(minHeight: 52)
            .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: 15))
            .overlay {
                RoundedRectangle(cornerRadius: 15)
                    .stroke(active ? Color.brandInk : Color.secondary.opacity(0.24), lineWidth: active ? 1.5 : 1)
                    .allowsHitTesting(false)
            }
    }
}
