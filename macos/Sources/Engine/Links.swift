import Foundation

/// What can be typed, pasted or opened
public enum Link: Equatable {
    case magnet(String)
    case web(String)

    private static func isHash(_ text: String) -> Bool {
        text.range(of: "^[0-9a-fA-F]{5,40}$", options: .regularExpression) != nil
    }

    /// Nil if it can't be a link. A bare hash becomes a magnet link
    public init?(_ text: String) {
        let link = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if link.isEmpty { return nil }
        if Self.isHash(link) {
            self = .magnet("magnet:?xt=urn:btih:" + link)
        } else if link.lowercased().hasPrefix("magnet:") {
            self = .magnet(link)
        } else if let url = Self.webAddress(link) {
            self = .web(url)
        } else {
            return nil
        }
    }

    /// If the clipboard contains something like this, the dialog is filled in already
    public static func isLikely(_ text: String) -> Bool {
        let link = text.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return link.hasPrefix("magnet:") || link.hasPrefix("http://") || link.hasPrefix("https://") || isHash(link)
    }

    /// "example.org/file.torrent" is meant to be a web link too
    static func webAddress(_ text: String) -> String? {
        let url = text.hasPrefix("//") ? "http:" + text : text.contains("://") ? text : "http://" + text
        guard let parts = URLComponents(string: url), let host = parts.host, !host.isEmpty,
              ["http", "https"].contains(parts.scheme?.lowercased()) else { return nil }
        return url
    }

    /// For a new torrent. Nil if it isn't valid
    public static func trackerAddress(_ text: String) -> String? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let url = trimmed.contains("://") ? trimmed : "http://" + trimmed
        guard let host = URLComponents(string: url)?.host, !host.isEmpty,
              url.range(of: "^(https?|udp)://[-a-zA-Z0-9+&@#/%?=~_|!:,.;\\[\\]]*[-a-zA-Z0-9+&@#/%=~_|]$",
                        options: .regularExpression) != nil else { return nil }
        return url
    }
}

/// Downloads a .torrent file. Links come from anywhere, so they must not lead to devices in the own network
final class LinkFetcher: NSObject, URLSessionDataDelegate {
    enum Failure: Error { case failed(String) }
    private static let maxRedirects = 5

    private let answer: (Result<Data, Failure>) -> Void
    private var data = Data()
    private var redirects = 0
    private var failure: String?

    static func fetch(_ link: String, _ answer: @escaping (Result<Data, Failure>) -> Void) {
        DispatchQueue.global(qos: .userInitiated).async {
            guard let url = URL(string: link), isAllowed(url) else {
                Log.error("The link is not allowed")
                return answer(.failure(.failed("not allowed")))
            }
            let configuration = URLSessionConfiguration.ephemeral
            configuration.timeoutIntervalForRequest = 30
            configuration.timeoutIntervalForResource = 120
            let session = URLSession(configuration: configuration, delegate: LinkFetcher(answer), delegateQueue: nil)
            session.dataTask(with: url).resume()
            session.finishTasksAndInvalidate()
        }
    }

    private init(_ answer: @escaping (Result<Data, Failure>) -> Void) { self.answer = answer }

    /// Every redirect is checked like the link itself
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        redirects += 1
        guard redirects <= Self.maxRedirects, let url = request.url, Self.isAllowed(url) else {
            failure = "redirect not allowed"
            return completionHandler(nil)
        }
        completionHandler(request)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        let code = (response as? HTTPURLResponse)?.statusCode ?? 0
        if failure == nil && code != 200 { failure = "answer \(code)" }
        completionHandler(failure == nil ? .allow : .cancel)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive part: Data) {
        data.append(part)
        if data.count > App.maxTorrentFileSize {
            /* It's something else then, and that is what the message says */
            dataTask.cancel()
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if data.count > App.maxTorrentFileSize { return answer(.success(data)) }
        if let failure = failure ?? error?.localizedDescription {
            Log.error("Link: \(failure)")
            answer(.failure(.failed(failure)))
        } else {
            answer(.success(data))
        }
    }

    static func isAllowed(_ url: URL) -> Bool {
        guard ["http", "https"].contains(url.scheme?.lowercased()), var host = url.host, !host.isEmpty else { return false }
        host = host.trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        var hints = addrinfo()
        hints.ai_socktype = SOCK_STREAM
        var list: UnsafeMutablePointer<addrinfo>?
        guard getaddrinfo(host, nil, &hints, &list) == 0, let first = list else { return false }
        defer { freeaddrinfo(first) }
        for entry in sequence(first: first, next: { $0.pointee.ai_next }) {
            guard let address = entry.pointee.ai_addr else { return false }
            if entry.pointee.ai_family == AF_INET {
                let value = address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr }
                if !isPublic(v4: withUnsafeBytes(of: value) { Array($0) }) { return false }
            } else if entry.pointee.ai_family == AF_INET6 {
                let value = address.withMemoryRebound(to: sockaddr_in6.self, capacity: 1) { $0.pointee.sin6_addr }
                if !isPublic(v6: withUnsafeBytes(of: value) { Array($0) }) { return false }
            }
        }
        return true
    }

    static func isPublic(v4 b: [UInt8]) -> Bool {
        switch (b[0], b[1], b[2]) {
        case (0, _, _), (10, _, _), (127, _, _), (169, 254, _), (192, 168, _), (192, 0, 0): return false
        case (172, 16...31, _), (100, 64...127, _), (198, 18...19, _), (224..., _, _): return false
        default: return true
        }
    }

    static func isPublic(v6 b: [UInt8]) -> Bool {
        /* An IPv4 address in the form of an IPv6 address */
        if b[0..<10].allSatisfy({ $0 == 0 }) && b[10] == 0xff && b[11] == 0xff { return isPublic(v4: Array(b[12...])) }
        if b[0..<15].allSatisfy({ $0 == 0 }) { return false } /* :: and ::1 */
        if b[0] == 0xff || (b[0] == 0xfe && b[1] & 0x80 != 0) { return false }
        return b[0] & 0xfe != 0xfc
    }
}
