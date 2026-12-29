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
                    Text("在 Android 手机上安装 SIMLink Gateway，扫描配对码开始同步。")
                } actions: {
                    Button("生成配对码") { target = PairTarget() }
                        .buttonStyle(.glassProminent)
                }.listRowBackground(Color.clear)
            }
            ForEach(snapshot.devices) { device in
                Section {
                    GatewayHeader(device: device)
                    ForEach(snapshot.sims.filter { $0.deviceId == device.id && $0.state != "inactive" }) { sim in
                        NavigationLink { SIMEditor(card: sim) } label: { SIMCell(sim: sim) }
                    }
                    Menu {
                        Button("生成恢复配对码", systemImage: "qrcode") { target = PairTarget(device: device.id) }
                        Button("解除配对", systemImage: "link.badge.minus", role: .destructive) { removing = device }
                    } label: { Label("管理网关", systemImage: "ellipsis.circle") }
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
                Section("恢复曾配对的留守手机") {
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
        } message: { _ in Text("此手机将停止同步，待领取的短信会取消。已同步记录仍会保留。") }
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
    private var presence: String {
        switch device.presence {
        case "online": "近期有通信"
        case "offline": "长时间未通信"
        default: "尚无通信记录"
        }
    }

    var body: some View {
        HStack(spacing: 16) {
            Image(systemName: "iphone.gen3").font(.system(size: 38)).foregroundStyle(Color.brand)
            VStack(alignment: .leading, spacing: 6) {
                Text(device.name).font(.headline)
                Text(presence).font(.subheadline)
                if let seen = device.lastSeenAt {
                    Text("上次联系 \(seen.timestamp.formatted(date: .abbreviated, time: .shortened))")
                }
                Text(device.sendCapability == 1 ? "远程发送已开启" : "远程发送未开启")
                if device.inventoryStatus == "permission_required" {
                    Text("网关需要 SIM 读取权限").foregroundStyle(.orange)
                }
            }.font(.footnote).foregroundStyle(.secondary)
        }.padding(.vertical, 6)
    }
}

private struct SIMCell: View {
    let sim: SIM
    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "simcard.fill").foregroundStyle(Color.card(sim)).font(.title2)
            VStack(alignment: .leading, spacing: 3) {
                Text(sim.title)
                if !sim.name.isEmpty && !sim.phoneNumber.isEmpty {
                    Text(sim.phoneNumber).font(.caption).foregroundStyle(.secondary)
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
            Section("本卡备注") {
                TextField("名称", text: $name)
                TextField("手机号（可选）", text: $number).keyboardType(.phonePad)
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
                    Text("仅用于短信和来电筛选，不更改原始记录或发件目标。")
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
                    Text("请在留守手机的 SIMLink Gateway 中扫码。")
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
                                Text("仅可使用一次 · \(seconds) 秒后失效").monospacedDigit()
                                DisclosureGroup("手动输入配对码") {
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
