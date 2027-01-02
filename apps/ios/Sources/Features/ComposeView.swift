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
            let destination = (card.map { workspace.name($0) } ?? "原 SIM") + " → " + request.recipient
            VStack(alignment: .leading, spacing: 7) {
                if workspace.sending { ProgressView("正在提交…") }
                else {
                    Label("短信待核对", systemImage: "clock.badge.questionmark").font(.headline)
                    Text(destination).font(.subheadline)
                    Text(request.body).font(.subheadline).lineLimit(2).foregroundStyle(.secondary)
                    Button("核对并继续") { confirming = true }
                        .buttonStyle(.bordered)
                        .confirmationDialog("先核对原请求，查无记录时将按原内容提交。",
                                            isPresented: $confirming, titleVisibility: .visible) {
                            Button("核对并继续") { Task { _ = await workspace.resolvePending() } }
                        } message: { Text("\(destination)\n\(request.body)") }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

struct MessageLength: View {
    let count: Int
    var body: some View {
        if count > 0 {
            Text("\(count) / 1600")
                .font(.caption.monospacedDigit())
                .foregroundStyle(count > 1600 ? Color.red : Color.secondary)
                .accessibilityLabel(count > 1600 ? "超出 \(count - 1600) 个字符" : "已输入 \(count) 个字符，最多 1600 个")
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
                            if selected == nil && !model.composeSIM.isEmpty {
                                Text("原 SIM 不可用").tag(model.composeSIM)
                            }
                            ForEach(workspace.canSend) { card in Text(workspace.name(card)).tag(card.id) }
                        }
                        .disabled(workspace.canSend.isEmpty)
                        LabeledContent("收件人") {
                            TextField("含国家区号的号码", text: $model.composeRecipient)
                                .keyboardType(.phonePad).textContentType(.telephoneNumber)
                                .multilineTextAlignment(.trailing).foregroundStyle(.primary)
                        }
                    } footer: {
                        if workspace.canSend.isEmpty { Text("暂无发送卡，请在留守手机开启远程发送。") }
                        if !workspace.composeRecipient.isEmpty && Phone.international(workspace.composeRecipient) == nil {
                            Text("请输入国际号码，如 +1 202 555 0100").foregroundStyle(.red)
                        }
                    }
                    Section {
                        TextField("短信正文", text: $model.composeText, axis: .vertical)
                            .lineLimit(5...12)
                    } footer: {
                        HStack(alignment: .firstTextBaseline) {
                            if let selected,
                               workspace.snapshot.devices.first(where: { $0.id == selected.deviceId })?.recentlyPolled != true {
                                Text("留守手机近期未响应，短信将排队。")
                            }
                            Spacer(minLength: 4)
                            MessageLength(count: workspace.composeText.unicodeScalars.count)
                        }
                    }
                    sendButton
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

    private var sendButton: some View {
        let title = selected.map { workspace.name($0) } ?? "原 SIM"
        return Button {
            confirm = true
        } label: {
            Label("发送短信", systemImage: "arrow.up").frame(maxWidth: .infinity).fontWeight(.semibold)
        }
        .buttonStyle(.glassProminent).controlSize(.large).disabled(!valid || workspace.sending)
        .listRowBackground(Color.clear)
        .confirmationDialog("使用\(title)发送？",
                            isPresented: $confirm, titleVisibility: .visible) {
            Button("发送至 \(workspace.composeRecipient)") {
                guard let selected else { return }
                Task {
                    if let key = await workspace.send(sim: selected, number: workspace.composeRecipient,
                                                      text: workspace.composeText) { submitted(key) }
                }
            }
        } message: {
            Text("可能产生短信费用，1 小时未领取将自动取消。\n\n\(workspace.composeText)")
        }
    }
}
