import Foundation

/// A version of the app published on GitHub.
struct Release: Equatable, Sendable {
    var version: String
    var download: URL
    /// The SHA-256 GitHub lists for the file.
    var sha256: String

    static let repository = "anant0418/smart-tv-remote"
    static let fileName = "Mac-TV-Remote.zip"
    static let latest = URL(string: "https://api.github.com/repos/\(repository)/releases/latest")!

    /// Reads GitHub's answer. Only a file from this app's own repository is accepted.
    static func parse(_ data: Data) -> Release? {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tag = json["tag_name"] as? String, tag.hasPrefix("v"), numbers(String(tag.dropFirst())) != nil,
              let asset = (json["assets"] as? [[String: Any]])?.first(where: { $0["name"] as? String == fileName }),
              let link = asset["browser_download_url"] as? String, let url = URL(string: link),
              link.hasPrefix("https://github.com/\(repository)/releases/download/"),
              let digest = asset["digest"] as? String, digest.hasPrefix("sha256:") else { return nil }
        return Release(version: String(tag.dropFirst()), download: url, sha256: String(digest.dropFirst(7)).lowercased())
    }

    private static func numbers(_ version: String) -> [Int]? {
        let parts = version.split(separator: ".", omittingEmptySubsequences: false).map { Int($0) }
        return parts.contains(nil) ? nil : parts.compactMap { $0 }
    }

    static func isNewer(_ version: String, than current: String) -> Bool {
        guard let new = numbers(version), let old = numbers(current) else { return false }
        for index in 0..<max(new.count, old.count) {
            let left = index < new.count ? new[index] : 0, right = index < old.count ? old[index] : 0
            if left != right { return left > right }
        }
        return false
    }
}
