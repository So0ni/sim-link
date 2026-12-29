import SwiftUI

extension String {
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}

struct PendingRow: View {
    @Environment(Workspace.self) private var workspace
    @State private var confirming = false

    var body: some View {
        if let request = workspace.pending {
            let card = workspace.snapshot.sims.first { $0.id == request.simId }
            VStack(alignment: .leading, spacing: 6) {
                if workspace.sending { ProgressView("正在提交…") }
                else {
                    Label("有一条短信待核对", systemImage: "clock.badge.questionmark").font(.headline)
                    Text("\(card?.title ?? "原 SIM") → \(request.recipient)").font(.subheadline)
                    Text(request.body).font(.subheadline).lineLimit(2).foregroundStyle(.secondary)
                    Button("核对原请求并继续") { confirming = true }
                        .buttonStyle(.bordered)
                        .confirmationDialog("先查询原请求。若服务器没有这条记录，将按原卡、原号码和原内容继续提交。",
                                            isPresented: $confirming, titleVisibility: .visible) {
                            Button("核对并继续") { Task { _ = await workspace.resolvePending() } }
                        } message: { Text(request.body) }
                }
            }
        }
    }
}

struct ComposeView: View {
    @Environment(Workspace.self) private var workspace
    @Environment(\.dismiss) private var dismiss
    let submitted: (RecordKey) -> Void
    @State private var confirm = false

    private var selected: SIM? { workspace.canSend.first { $0.id == workspace.composeSIM } }
    private var valid: Bool {
        selected != nil && Phone.international(workspace.composeRecipient) != nil &&
        !workspace.composeText.trimmed.isEmpty && workspace.composeText.unicodeScalars.count <= 1600
    }

    var body: some View {
        @Bindable var model = workspace
        NavigationStack {
            Form {
                if workspace.pending != nil {
                    Section { PendingRow() }
                } else {
                    Section {
                        Picker("发送卡", selection: $model.composeSIM) {
                            Text("请选择 SIM").tag("")
                            ForEach(workspace.canSend) { card in Text(workspace.name(card)).tag(card.id) }
                        }
                        TextField("收件号码（含国家区号）", text: $model.composeRecipient)
                            .keyboardType(.phonePad).textContentType(.telephoneNumber)
                    } footer: {
                        if workspace.canSend.isEmpty { Text("暂无可用的发送卡，请在网关开启远程发送。") }
                        else if !workspace.composeRecipient.isEmpty && Phone.international(workspace.composeRecipient) == nil {
                            Text("请输入完整的国际号码，例如 +1 202 555 0100。")
                        }
                    }
                    Section {
                        TextField("输入短信正文", text: $model.composeText, axis: .vertical)
                            .lineLimit(5...12)
                    } footer: {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("\(workspace.composeText.unicodeScalars.count) / 1600")
                            Text("实体 SIM 发送可能产生费用。手机一小时内未领取，任务将自动取消。")
                            if let selected,
                               workspace.snapshot.devices.first(where: { $0.id == selected.deviceId })?.recentlyPolled != true {
                                Text("手机近期未检查发件，提交后将排队。")
                            }
                        }
                    }
                    Button {
                        confirm = true
                    } label: {
                        Label("发送短信", systemImage: "arrow.up").frame(maxWidth: .infinity).fontWeight(.semibold)
                    }
                    .buttonStyle(.glassProminent).controlSize(.large).disabled(!valid || workspace.sending)
                    .listRowBackground(Color.clear)
                    .confirmationDialog("确认使用 \(selected?.title ?? "原 SIM") 发送？",
                                        isPresented: $confirm, titleVisibility: .visible) {
                        Button("发送至 \(workspace.composeRecipient)") {
                            guard let selected else { return }
                            Task {
                                if let key = await workspace.send(sim: selected, number: workspace.composeRecipient,
                                                                  text: workspace.composeText) { submitted(key) }
                            }
                        }
                    } message: { Text(workspace.composeText) }
                }
                if let error = workspace.alert { Text(error).foregroundStyle(.red) }
            }
            .scrollDismissesKeyboard(.interactively)
            .navigationTitle("新建短信")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }
                }
            }
            .onDisappear { workspace.alert = nil }
        }
    }
}
