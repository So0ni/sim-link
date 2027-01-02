import Foundation

enum ClientError: LocalizedError {
    case address, storage, invalidResponse, changedAccount, offline
    case rejected(Int, String, Int?)

    var status: Int? {
        if case let .rejected(value, _, _) = self { return value }
        return nil
    }

    var errorDescription: String? {
        switch self {
        case .address: return "请输入完整的 HTTPS 服务器地址，不含路径。"
        case .storage: return "无法访问本机的安全存储，请解锁后重试。"
        case .invalidResponse: return "服务器响应不符合 SIMLink 协议，请检查服务器地址与版本。"
        case .changedAccount: return "登录身份已改变，请重新登录。"
        case .offline: return "暂时无法连接服务器，请检查网络和 HTTPS 证书。"
        case let .rejected(status, code, delay):
            switch status {
            case 400: return code == "invalid_sms" ? "请检查短信内容和国际号码。" : "内容格式有误，请检查后重试。"
            case 401: return code == "invalid_credentials" ? "管理员密码不正确。" : "登录已失效，请重新登录。"
            case 403: return "请求被拒绝，请检查域名或重新登录。"
            case 404: return "当前服务端不支持此功能，或记录已经移除。"
            case 409: return "状态已改变，请刷新后检查原 SIM 和发送开关。"
            case 429: return delay.map { "请求过于频繁，请在 \($0) 秒后重试。" } ?? "请求过于频繁，请稍后再试。"
            case 503: return "服务尚未就绪，请检查服务端配置。"
            default: return "服务器暂时无法处理请求（\(status)）。"
            }
        }
    }
}

struct Acknowledgement: Decodable { let ok: Bool }

private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest,
                    completionHandler: @escaping @Sendable (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

@MainActor
final class API {
    let origin: String
    private(set) var cookie: String
    private var csrf = ""
    private let transport: URLSession
    var unauthorized: (() -> Void)?

    nonisolated static func normalize(_ address: String) throws -> String {
        let text = address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard var url = URLComponents(string: text), url.scheme?.lowercased() == "https",
              let host = url.host, !host.isEmpty, url.user == nil, url.password == nil,
              url.query == nil, url.fragment == nil, url.path.isEmpty || url.path == "/",
              (1...65535).contains(url.port ?? 443) else { throw ClientError.address }
        url.scheme = "https"
        url.host = host.lowercased()
        url.path = ""
        if url.port == 443 { url.port = nil }
        guard let value = url.url?.absoluteString else { throw ClientError.address }
        return value
    }

    init(_ server: String, cookie: String = "", protocolClasses: [AnyClass]? = nil) throws {
        origin = try Self.normalize(server)
        self.cookie = cookie
        let config = URLSessionConfiguration.ephemeral
        if let protocolClasses { config.protocolClasses = protocolClasses }
        config.httpCookieStorage = nil
        config.httpShouldSetCookies = false
        config.urlCache = nil
        config.urlCredentialStorage = nil
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 20
        transport = URLSession(configuration: config, delegate: NoRedirects(), delegateQueue: nil)
    }

    func stop() {
        unauthorized = nil
        csrf = ""
        cookie = ""
        transport.invalidateAndCancel()
    }

    func login(password: String) async throws {
        struct Login: Decodable { let csrfToken: String }
        let answer: Login = try await request("/auth/login", method: "POST", body: ["password": password])
        csrf = answer.csrfToken
    }

    func verify() async throws -> SessionInfo {
        let result: SessionInfo = try await request("/auth/session")
        csrf = result.csrfToken
        try await write("/auth/resume")
        return result
    }

    func write(_ path: String, method: String = "POST", body: [String: Any]? = nil) async throws {
        let _: Acknowledgement = try await request(path, method: method, body: body)
    }

    func request<Response: Decodable>(_ path: String, method: String = "GET",
                                      body: [String: Any]? = nil) async throws -> Response {
        guard let url = URL(string: origin + "/api/v1" + path) else { throw ClientError.address }
        var request = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        request.httpMethod = method
        request.httpShouldHandleCookies = false
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.9.1"
        request.setValue("SIMLink/\(version) (iPhone)", forHTTPHeaderField: "User-Agent")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if !cookie.isEmpty { request.setValue(cookie, forHTTPHeaderField: "Cookie") }
        if method != "GET" {
            request.setValue(origin, forHTTPHeaderField: "Origin")
            if !csrf.isEmpty { request.setValue(csrf, forHTTPHeaderField: "X-CSRF-Token") }
        }
        if let body {
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }

        let data: Data
        let response: URLResponse
        do {
            (data, response) = try await transport.data(for: request)
        } catch {
            if Task.isCancelled { throw CancellationError() }
            throw ClientError.offline
        }
        guard let http = response as? HTTPURLResponse else { throw ClientError.invalidResponse }
        guard http.statusCode == 200 else {
            let detail = try? JSONDecoder().decode([String: String].self, from: data)
            if http.statusCode == 401 && path != "/auth/login" { unauthorized?() }
            throw ClientError.rejected(http.statusCode, detail?["error"] ?? "",
                                       http.value(forHTTPHeaderField: "Retry-After").flatMap(Int.init))
        }
        if path == "/auth/login" {
            guard let header = http.value(forHTTPHeaderField: "Set-Cookie"),
                  let field = header.split(separator: ";").first,
                  field.range(of: #"^__Host-simlink=[a-zA-Z0-9_-]{43}$"#, options: .regularExpression) != nil
            else { throw ClientError.invalidResponse }
            cookie = String(field)
        }
        guard let decoded = try? JSONDecoder().decode(Response.self, from: data) else {
            throw ClientError.invalidResponse
        }
        return decoded
    }
}
