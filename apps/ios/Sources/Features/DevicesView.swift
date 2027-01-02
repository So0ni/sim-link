import CoreImage
import CoreImage.CIFilterBuiltins
import SwiftUI

private struct PairTarget: Identifiable {
    let id = UUID()
    var device: String?
}

struct DevicesView: View {
    @Environment(Workspace.self) private var workspace
    @State private var target: PairTarget?
    @State private var removing: Device?
    @State private var recoverable: [RestorableDevice] = []

    var body: some View {
        let snapshot = workspace.snapshot
        List {
            SyncNotice()
            if snapshot.devices.isEmpty && !workspace.isSyncing {
                ContentUnavailableView {
                    Label("连接留守手机", systemImage: "iphone.gen3.radiowaves.left.and.right")
                } description: {
                    Text("用 Android 网关扫码配对")
                } actions: {
                    Button("生成配对码") { target = PairTarget() }
                        .buttonStyle(.glassProminent)
                }.listRowBackground(Color.clear)
            }
            ForEach(snapshot.devices) { device in
                Section {
                    GatewayHeader(device: device,
                                  recover: { target = PairTarget(device: device.id) },
                                  remove: { removing = device })
                    ForEach(snapshot.sims.filter {
                        $0.deviceId == device.id && $0.state != "inactive" && $0.state != "detached"
                    }) { sim in
                        NavigationLink { SIMEditor(card: sim) } label: { SIMCell(sim: sim) }
                    }
                }
            }
            let history = snapshot.sims.filter { $0.state == "inactive" || $0.state == "detached" }
            if !history.isEmpty {
                Section("历史 SIM") {
                    ForEach(history) { card in
                        NavigationLink { SIMEditor(card: card) } label: { SIMCell(sim: card) }
                    }
                }
            }
            if !recoverable.isEmpty {
                Section("恢复配对") {
                    ForEach(recoverable) { device in
                        Button { target = PairTarget(device: device.id) } label: {
                            Label(device.name, systemImage: "arrow.triangle.2.circlepath")
                        }
                    }
                }
            }
        }
        .navigationTitle("设备")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("添加留守手机", systemImage: "plus") { target = PairTarget() }
            }
        }
        .confirmationDialog("确定解除与 \(removing?.name ?? "手机") 的配对？",
                            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                            titleVisibility: .visible, presenting: removing) { device in
            Button("解除配对", role: .destructive) {
                Task {
                    if await workspace.edit("/devices/\(device.id)", method: "DELETE") { await loadRecovery() }
                }
            }
        } message: { _ in Text("将停止同步并取消待领取的短信。已同步记录保留。") }
        .sheet(item: $target) { item in PairingView(device: item.device) }
        .task { await loadRecovery() }
        .refreshable { await workspace.refresh(); await loadRecovery() }
    }

    private func loadRecovery() async {
        struct Page: Decodable { let devices: [RestorableDevice] }
        do {
            let page: Page = try await workspace.api.request("/devices/recoverable")
            recoverable = page.devices
        } catch let e as ClientError where e.status == 404 { recoverable = [] }
        catch { workspace.show(error) }
    }
}

private struct GatewayHeader: View {
    let device: Device
    let recover: () -> Void
    let remove: () -> Void

    private var presence: String {
        switch device.presence {
        case "online": "近期通信"
        case "offline": "长时间未通信"
        default: "尚未通信"
        }
    }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: "iphone.gen3.radiowaves.left.and.right")
                .font(.title2).foregroundStyle(.white).frame(width: 44, height: 44)
                .background(Color.brand.gradient, in: .rect(cornerRadius: 13))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 6) {
                Text(device.name).font(.headline)
                HStack(spacing: 5) {
                    Circle().fill(device.presence == "online" ? Color.green : Color.secondary)
                        .frame(width: 7, height: 7).accessibilityHidden(true)
                    Text(presence)
                    if let seen = device.lastSeenAt {
                        RowTime(time: seen)
                            .accessibilityLabel(seen.timestamp.formatted(date: .abbreviated, time: .standard))
                    }
                }
                .font(.caption).foregroundStyle(.secondary)
                Label(device.sendCapability == 1 ? "远程发送已开启" : "远程发送未开启", systemImage: "paperplane")
                    .font(.caption).foregroundStyle(.secondary)
                if device.inventoryStatus == "permission_required" {
                    Label("需授权读取 SIM", systemImage: "exclamationmark.triangle")
                        .font(.footnote).foregroundStyle(.orange)
                }
            }
            Spacer(minLength: 0)
            Menu {
                if let seen = device.lastSeenAt {
                    Text("上次联系 \(seen.timestamp.formatted(date: .abbreviated, time: .standard))")
                }
                Button("恢复配对", systemImage: "qrcode", action: recover)
                Button("解除配对", systemImage: "link.badge.minus", role: .destructive, action: remove)
            } label: {
                Image(systemName: "ellipsis.circle").font(.title3).frame(width: 44, height: 44)
            }
            .accessibilityLabel("管理 \(device.name)")
        }.padding(.vertical, 6)
    }
}

private struct SIMCell: View {
    let sim: SIM
    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "simcard.fill").foregroundStyle(Color.card(sim)).font(.title3)
                .frame(width: 44, height: 38).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text(sim.title)
                if !sim.name.isEmpty || !sim.phoneNumber.isEmpty {
                    HStack(spacing: 8) {
                        Text("卡槽 \(sim.slotIndex + 1)")
                        if !sim.name.isEmpty && !sim.phoneNumber.isEmpty { Text(sim.phoneNumber) }
                    }
                    .font(.caption).foregroundStyle(.secondary)
                }
            }
            Spacer()
            Text(sim.historyTargetId == nil ? sim.stateText : "已关联")
                .font(.footnote).foregroundStyle(.secondary)
        }
    }
}

private struct SIMEditor: View {
    @Environment(Workspace.self) private var workspace
    @Environment(\.dismiss) private var dismiss
    let card: SIM
    @State private var name: String
    @State private var number: String
    @State private var target: String
    @State private var saving = false

    init(card: SIM) {
        self.card = card
        _name = State(initialValue: card.name)
        _number = State(initialValue: card.phoneNumber)
        _target = State(initialValue: card.historyTargetId ?? "")
    }

    var body: some View {
        Form {
            Section {
                LabeledContent("运营商", value: card.carrier.isEmpty ? "未知" : card.carrier)
                LabeledContent("卡槽", value: String(card.slotIndex + 1))
                LabeledContent("状态", value: card.stateText)
            }
            Section {
                LabeledContent("名称") {
                    TextField("可选", text: $name).multilineTextAlignment(.trailing)
                }
                LabeledContent("手机号") {
                    TextField("可选", text: $number).keyboardType(.phonePad).multilineTextAlignment(.trailing)
                }
            } footer: {
                if name.count > 40 { Text("名称最多 40 个字符").foregroundStyle(.red) }
                if number.count > 32 { Text("手机号最多 32 个字符").foregroundStyle(.red) }
            }
            if card.state == "inactive" {
                Section {
                    Picker("关联到", selection: $target) {
                        Text("不关联").tag("")
                        ForEach(workspace.snapshot.sims.filter {
                            $0.deviceId == card.deviceId && $0.state == "active"
                        }) { item in Text(workspace.name(item)).tag(item.id) }
                    }
                } header: { Text("历史关联") } footer: {
                    Text("仅用于筛选，不改变原卡或发件目标。")
                }
            }
        }
        .navigationTitle("SIM 信息").navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                Button("保存") {
                    saving = true
                    Task {
                        defer { saving = false }
                        let path = "/sims/\(card.id)"
                        if name != card.name || number != card.phoneNumber {
                            guard await workspace.edit(path, body: ["name": name, "phoneNumber": number]) else { return }
                        }
                        if target != (card.historyTargetId ?? "") {
                            let value: Any = target.isEmpty ? NSNull() as Any : target as Any
                            guard await workspace.edit(path + "/history", body: ["targetId": value]) else { return }
                        }
                        dismiss()
                    }
                }.disabled(saving || name.count > 40 || number.count > 32)
            }
        }
    }
}

private struct PairingView: View {
    @Environment(Workspace.self) private var workspace
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    let device: String?
    @State private var invitation: Invitation?
    @State private var image: UIImage?
    @State private var error: String?
    @State private var loading = false

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    Label("用 SIMLink Gateway 扫码", systemImage: "qrcode.viewfinder").font(.headline)
                    Text(workspace.api.origin).font(.subheadline).foregroundStyle(.secondary)
                    if let invitation {
                        TimelineView(.periodic(from: .now, by: 1)) { tick in
                            let seconds = Int(invitation.expiresAt.timestamp.timeIntervalSince(tick.date))
                            if seconds > 0 && phase == .active {
                                if let image {
                                    Image(uiImage: image).interpolation(.none).resizable()
                                        .scaledToFit().frame(maxWidth: 260).padding(14)
                                        .background(.white, in: .rect(cornerRadius: 20))
                                        .accessibilityLabel("一次性配对二维码")
                                }
                                Label("一次性 · " + String(format: "%d:%02d", seconds / 60, seconds % 60),
                                      systemImage: "timer")
                                    .monospacedDigit().foregroundStyle(.secondary)
                                    .accessibilityLabel("一次性配对码，\(seconds) 秒后失效")
                                DisclosureGroup("显示配对码") {
                                    Text(invitation.pairingToken).font(.body.monospaced()).textSelection(.enabled)
                                        .padding(.top, 10)
                                }
                            } else {
                                Text("配对码已隐藏或失效").foregroundStyle(.secondary)
                            }
                        }
                    }
                    if let error { Text(error).foregroundStyle(.red) }
                    if loading { ProgressView("正在生成…") }
                    else { Button("重新生成") { Task { await generate() } }.buttonStyle(.glass) }
                }.multilineTextAlignment(.center).padding(24)
            }
            .navigationTitle(device == nil ? "添加留守手机" : "恢复配对")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("完成") { dismiss() } }
            .task { await generate() }
        }
    }

    private func generate() async {
        guard !loading else { return }
        loading = true
        defer { loading = false }
        error = nil
        do {
            let path = device.map { "/devices/\($0)/pairing" } ?? "/pairings"
            let info: Invitation = try await workspace.api.request(path, method: "POST")
            guard info.server == workspace.api.origin, info.apiVersion == 1 else { throw ClientError.invalidResponse }
            invitation = info
            let filter = CIFilter.qrCodeGenerator()
            filter.message = info.qrData ?? Data()
            image = nil
            if let output = filter.outputImage,
               let rendered = CIContext().createCGImage(output, from: output.extent) {
                image = UIImage(cgImage: rendered)
            }
        } catch { self.error = error.localizedDescription }
    }
}
