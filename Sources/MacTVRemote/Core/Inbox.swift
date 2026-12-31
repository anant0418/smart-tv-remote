import Foundation

/// Collects a WebSocket's messages as they arrive, so the app can wait for one with a time limit
/// without closing the connection (some TVs answer late, or not at all, during pairing).
/// One reader task owns the socket; everything else reads from here.
final class Inbox: @unchecked Sendable {
    private let lock = NSLock()
    private var queue: [Data] = []
    private var failure: Error?
    private var waiter: (id: Int, continuation: CheckedContinuation<Data?, Error>)?
    private var nextWaiter = 0
    private var reader: Task<Void, Never>?

    init(_ socket: WebSocket) {
        reader = Task { [weak self] in
            do {
                while true {
                    let data = try await socket.receive()
                    self?.put(data)
                }
            } catch {
                self?.fail(error)
            }
        }
    }

    deinit { reader?.cancel() }

    /// The next message. nil when `timeout` seconds pass first (nil timeout waits until the
    /// connection closes, then throws).
    func next(timeout: Double?) async throws -> Data? {
        lock.lock()
        nextWaiter += 1
        let id = nextWaiter
        lock.unlock()
        var timer: Task<Void, Never>?
        if let timeout {
            timer = Task { [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(max(0, timeout) * 1_000_000_000))
                self?.expire(id)
            }
        }
        defer { timer?.cancel() }
        return try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Data?, Error>) in
            lock.lock()
            if !queue.isEmpty {
                let data = queue.removeFirst()
                lock.unlock()
                continuation.resume(returning: data)
            } else if let failure {
                lock.unlock()
                continuation.resume(throwing: failure)
            } else {
                waiter = (id, continuation)
                lock.unlock()
            }
        }
    }

    private func put(_ data: Data) {
        lock.lock()
        if let waiter {
            self.waiter = nil
            lock.unlock()
            waiter.continuation.resume(returning: data)
        } else {
            queue.append(data)
            lock.unlock()
        }
    }

    private func fail(_ error: Error) {
        lock.lock()
        failure = error
        let current = waiter
        waiter = nil
        lock.unlock()
        current?.continuation.resume(throwing: error)
    }

    private func expire(_ id: Int) {
        lock.lock()
        guard let current = waiter, current.id == id else { lock.unlock(); return }
        waiter = nil
        lock.unlock()
        current.continuation.resume(returning: nil)
    }
}
