import SwiftUI

struct CallsView: View {
    @Environment(Workspace.self) private var workspace
    @State private var selection: String?
    @State private var search = ""
    @State private var missedOnly = false

    private var rows: [CallRecord] {
        workspace.snapshot.calls.values.filter { item in
            workspace.snapshot.matches(device: item.deviceId, key: item.simKey, filter: selection)
                && (!missedOnly || item.isMissed)
                && (search.isEmpty || (item.number ?? "号码未提供").localizedStandardContains(search))
        }.sorted { ($0.startedAt, $0.sequence) > ($1.startedAt, $1.sequence) }
    }

    var body: some View {
        let history = rows
        List {
            SyncNotice()
            CardStrip(selection: $selection).listRowInsets(EdgeInsets()).listRowSeparator(.hidden, edges: .top)
            ForEach(history) { call in
                NavigationLink(value: call.sequence) {
                    HStack(spacing: 14) {
                        Image(systemName: call.isMissed ? "phone.down.fill" : "phone.arrow.down.left.fill")
                            .font(.body.weight(.medium))
                            .foregroundStyle(call.isMissed ? Color.red : Color.brandInk)
                            .frame(width: 42, height: 42)
                            .background((call.isMissed ? Color.red : Color.brandInk).opacity(0.10), in: Circle())
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 5) {
                            HStack {
                                Text(call.number ?? "号码未提供").lineLimit(1)
                                    .font(.headline).foregroundStyle(call.isMissed ? Color.red : Color.primary)
                                Spacer()
                                RowTime(time: call.startedAt)
                            }
                            HStack {
                                Text(call.title).font(.caption).foregroundStyle(.secondary)
                                SIMLabel(device: call.deviceId, key: call.simKey)
                                if call.isMissed && call.viewedAt == nil {
                                    Text("未查看").font(.caption2).foregroundStyle(Color.brandInk)
                                }
                            }
                        }
                    }.padding(.vertical, 6)
                }.contextMenu {
                    if let number = call.number { CopyAction(value: number, label: "复制号码") }
                }
            }
            if history.isEmpty && !workspace.isSyncing {
                ContentUnavailableView("没有来电记录", systemImage: "phone",
                    description: Text(workspace.callsAvailable
                        ? "请检查筛选条件，或在留守手机开启来电同步。" : "当前服务器不支持来电记录。"))
                    .listRowSeparator(.hidden)
            }
            if workspace.before != nil {
                Button {
                    Task { await workspace.loadCallPage() }
                } label: {
                    HStack { Spacer(); Text(workspace.isLoadingCalls ? "读取中…" : "载入更早记录"); Spacer() }
                }.disabled(workspace.isLoadingCalls)
            }
        }
        .listStyle(.plain)
        .searchable(text: $search, prompt: "搜索来电号码")
        .navigationTitle(missedOnly ? "未接来电" : "来电")
        .refreshable { await workspace.refresh() }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button(missedOnly ? "显示全部" : "仅看未接",
                       systemImage: missedOnly ? "line.3.horizontal.decrease.circle.fill" : "line.3.horizontal.decrease") {
                    missedOnly.toggle()
                }
            }
        }
    }
}

struct CallDetail: View {
    @Environment(Workspace.self) private var workspace
    let id: Int
    var body: some View {
        if let call = workspace.snapshot.calls[id] {
            List {
                Section {
                    VStack(spacing: 14) {
                        Image(systemName: "person.crop.circle.fill").font(.system(size: 72))
                            .foregroundStyle(Color.brand.gradient).accessibilityHidden(true)
                        Text(call.number ?? "号码未提供")
                            .font(.title2.bold()).textSelection(.enabled)
                        SIMLabel(device: call.deviceId, key: call.simKey)
                    }
                    .frame(maxWidth: .infinity).listRowBackground(Color.clear)
                }
                Section("通话记录") {
                    LabeledContent("结果", value: call.title)
                    LabeledContent("时间", value: call.startedAt.timestamp.formatted(date: .abbreviated, time: .standard))
                    if call.outcome == "incoming" {
                        LabeledContent("时长", value: "\(call.durationSeconds / 60) 分 \(call.durationSeconds % 60) 秒")
                    }
                }
                if let number = call.number {
                    Section {
                        CopyAction(value: number, label: "复制号码")
                        if let url = Phone.dial(number) {
                            Link(destination: url) { Label("使用本机回拨", systemImage: "phone.fill") }
                        }
                    } footer: { Text("回拨将在此 iPhone 上确认，不会通过留守手机拨号。") }
                }
            }
            .navigationTitle("来电详情").navigationBarTitleDisplayMode(.inline)
            .task { await workspace.viewCall(id) }
        } else { ContentUnavailableView("记录不存在", systemImage: "phone") }
    }
}
