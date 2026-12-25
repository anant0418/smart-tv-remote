import CryptoKit
import Foundation
import Security

enum AppFiles {
    static func folder() throws -> URL {
        let folder = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
            .appendingPathComponent("Mac TV Remote", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        return folder
    }
}

/// The certificate an Android TV remembers this Mac by. It's made once and kept, so pairing lasts.
/// It lives in a file only this user can read, because keychain prompts blocked earlier versions.
struct AndroidIdentity {
    let identity: sec_identity_t
    let publicKey: Data

    private static let lock = NSLock()
    private static var cached: AndroidIdentity?
    /// The file needs a password to be readable by macOS. The file's permissions are what protect it.
    private static let password = "mac-tv-remote"

    static func load() throws -> AndroidIdentity {
        lock.lock(); defer { lock.unlock() }
        if let cached { return cached }
        let file = try AppFiles.folder().appendingPathComponent("android-identity.p12")
        if !FileManager.default.fileExists(atPath: file.path) { try create(file) }
        var options: [String: Any] = [kSecImportExportPassphrase as String: password]
        if #available(macOS 15.0, *) { options[kSecImportToMemoryOnly as String] = true }
        var items: CFArray?
        let status = SecPKCS12Import(try Data(contentsOf: file) as CFData, options as CFDictionary, &items)
        guard status == errSecSuccess, let first = (items as? [[String: Any]])?.first,
              let value = first[kSecImportItemIdentity as String] else {
            throw TVError.message("The app couldn't open its security certificate (error \(status)).")
        }
        let identity = value as! SecIdentity
        var certificate: SecCertificate?
        SecIdentityCopyCertificate(identity, &certificate)
        guard let certificate, let key = SecCertificateCopyKey(certificate),
              let publicKey = SecKeyCopyExternalRepresentation(key, nil) as Data?,
              let wrapped = sec_identity_create(identity) else {
            throw TVError.message("The app couldn't read its security certificate.")
        }
        let result = AndroidIdentity(identity: wrapped, publicKey: publicKey)
        cached = result
        return result
    }

    private static func create(_ file: URL) throws {
        let work = FileManager.default.temporaryDirectory.appendingPathComponent("tvremote-" + UUID().uuidString)
        try FileManager.default.createDirectory(at: work, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        defer { try? FileManager.default.removeItem(at: work) }
        let key = work.appendingPathComponent("key.pem").path, certificate = work.appendingPathComponent("cert.pem").path
        let bundle = work.appendingPathComponent("identity.p12")
        try openssl(["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-sha256", "-days", "7300", "-subj", "/CN=Mac TV Remote",
                     "-keyout", key, "-out", certificate])
        // macOS reads only the older encryption in this kind of file.
        try openssl(["pkcs12", "-export", "-inkey", key, "-in", certificate, "-out", bundle.path, "-passout", "pass:" + password,
                     "-keypbe", "PBE-SHA1-3DES", "-certpbe", "PBE-SHA1-3DES", "-macalg", "sha1"])
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: bundle.path)
        try FileManager.default.moveItem(at: bundle, to: file)
    }

    private static func openssl(_ arguments: [String]) throws {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/openssl")
        process.arguments = arguments
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        try process.run()
        process.waitUntilExit()
        guard process.terminationStatus == 0 else { throw TVError.message("The app couldn't make its security certificate.") }
    }

    static func sha256(_ data: Data) -> Data { Data(SHA256.hash(data: data)) }
}
