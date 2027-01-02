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
                NavigationLink(value: call.sequence) { CallRow(call: call) }
                    .contextMenu {
                        if let number = call.number { CopyAction(value: number, label: "复制号码") }
                    }
            }
            if history.isEmpty { emptyState.listRowSeparator(.hidden) }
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
        .scrollDismissesKeyboard(.interactively)
        .navigationTitle(missedOnly ? "未接来电" : "来电")
        .refreshable { await workspace.refresh() }
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button(missedOnly ? "显示全部" : "仅看未接",
                       systemImage: missedOnly ? "line.3.horizontal.decrease.circle.fill" : "line.3.horizontal.decrease") {
                    missedOnly.toggle()
                }
                .accessibilityValue(missedOnly ? "仅显示未接" : "全部")
            }
        }
    }

    @ViewBuilder private var emptyState: some View {
        if workspace.isSyncing && workspace.snapshot.lastSync == nil {
            ProgressView("正在读取来电…").frame(maxWidth: .infinity)
        } else if !workspace.callsAvailable {
            ContentUnavailableView("服务器不支持来电记录", systemImage: "phone.down")
        } else if !search.isEmpty || selection != nil || missedOnly {
            ContentUnavailableView {
                Label(missedOnly && search.isEmpty ? "没有未接来电" : "没有匹配的来电", systemImage: "magnifyingglass")
            } description: {
                EmptyView()
            } actions: {
                Button("清除筛选") { search = ""; selection = nil; missedOnly = false }
                    .buttonStyle(.glass)
            }
        } else {
            ContentUnavailableView("暂无来电", systemImage: "phone",
                                   description: Text("可在留守手机开启来电同步"))
        }
    }
}

private struct CallRow: View {
    @Environment(\.dynamicTypeSize) private var typeSize
    let call: CallRecord

    var body: some View {
        let unseen = call.isMissed && call.viewedAt == nil
        let accent = call.isMissed ? Color.red : Color.brandInk
        HStack(spacing: 12) {
            if !typeSize.isAccessibilitySize {
                Image(systemName: call.isMissed ? "phone.down.fill" : "phone.arrow.down.left.fill")
                    .font(.body.weight(.medium)).foregroundStyle(accent)
                    .frame(width: 44, height: 44)
                    .background(accent.opacity(0.10), in: Circle())
                    .accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 6) {
                RecordHeading(title: call.number ?? "号码未提供", time: call.startedAt,
                              emphasized: unseen, color: call.isMissed ? .red : .primary)
                let layout = typeSize.isAccessibilitySize
                    ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4))
                    : AnyLayout(HStackLayout(spacing: 8))
                layout {
                    Text(call.title).font(.caption).foregroundStyle(.secondary).fixedSize()
                    SIMLabel(device: call.deviceId, key: call.simKey)
                    if unseen {
                        Text("未查看").font(.caption.weight(.medium)).foregroundStyle(Color.brandInk)
                            .fixedSize().padding(.horizontal, 7).padding(.vertical, 2)
                            .background(Color.brandInk.opacity(0.1), in: Capsule())
                    }
                }
            }
        }.padding(.vertical, 6)
    }
}

struct CallDetail: View {
    @Environment(Workspace.self) private var workspace
    let id: Int
    var body: some View {
        if let call = workspace.snapshot.calls[id] {
            List {
                Section {
                    VStack(spacing: 12) {
                        Image(systemName: "person.crop.circle.fill").font(.system(size: 68))
                            .foregroundStyle(Color.brand.gradient).accessibilityHidden(true)
                        Text(call.number ?? "号码未提供")
                            .font(.title2.bold()).textSelection(.enabled).multilineTextAlignment(.center)
                        SIMLabel(device: call.deviceId, key: call.simKey)
                    }
                    .frame(maxWidth: .infinity).listRowBackground(Color.clear)
                }
                if let number = call.number {
                    Section {
                        if let url = Phone.dial(number) {
                            Link(destination: url) { Label("用此 iPhone 回拨", systemImage: "phone.fill") }
                        }
                        CopyAction(value: number, label: "复制号码")
                    }
                }
                Section {
                    LabeledContent("结果", value: call.title)
                    LabeledContent("时间", value: call.startedAt.timestamp.formatted(date: .abbreviated, time: .standard))
                    if call.outcome == "incoming" {
                        LabeledContent("时长", value: "\(call.durationSeconds / 60) 分 \(call.durationSeconds % 60) 秒")
                    }
                }
            }
            .navigationTitle("来电详情").navigationBarTitleDisplayMode(.inline)
            .task { await workspace.viewCall(id) }
        } else { ContentUnavailableView("记录不存在", systemImage: "phone") }
    }
}
