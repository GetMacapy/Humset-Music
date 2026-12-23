import Foundation
import Network
import Observation

/// Whether there is a connection, and whether it is one to be careful with (a phone's hotspot).
@Observable
final class Net {
    private(set) var online = true
    private(set) var costly = false
    /// Goes up whenever the way out changes: another network, or a VPN coming or going.
    private(set) var generation = 0
    @ObservationIgnored var onChange: (() -> Void)?
    @ObservationIgnored private let monitor = NWPathMonitor()
    @ObservationIgnored private var settle: Task<Void, Never>?

    init() {
        var last = ""
        monitor.pathUpdateHandler = Self.handler { [weak self] on, costly, shape in
            guard let self, shape != last else { return }
            let first = last.isEmpty
            last = shape
            let stateChanged = self.online != on || self.costly != costly
            self.online = on
            self.costly = costly
            self.settle?.cancel()
            // Stop and resume network work promptly. Debounce changes that keep the route online.
            if stateChanged {
                self.routeChanged()
                return
            }
            if first { return }
            self.settle = Task { @MainActor [weak self] in
                try? await Task.sleep(for: .seconds(2))
                guard let self, !Task.isCancelled else { return }
                self.routeChanged()
            }
        }
        monitor.start(queue: DispatchQueue(label: "local.humset.net"))
    }

    private func routeChanged() {
        generation += 1
        onChange?()
    }

    nonisolated static func isConnectionError(_ error: (any Error)?) -> Bool {
        var cause = error as NSError?
        for _ in 0..<6 {
            guard let current = cause else { return false }
            if current.domain == NSURLErrorDomain {
                switch URLError.Code(rawValue: current.code) {
                case .timedOut, .cannotFindHost, .cannotConnectToHost, .networkConnectionLost,
                     .dnsLookupFailed, .notConnectedToInternet, .internationalRoamingOff,
                     .callIsActive, .dataNotAllowed, .resourceUnavailable:
                    return true
                default:
                    break
                }
            }
            cause = current.userInfo[NSUnderlyingErrorKey] as? NSError
        }
        return false
    }

    nonisolated private static func handler(_ f: @escaping @MainActor @Sendable (Bool, Bool, String) -> Void) -> @Sendable (NWPath) -> Void {
        { p in
            let on = p.status == .satisfied, costly = p.isExpensive || p.isConstrained
            let interfaces = p.availableInterfaces.map(\.name).sorted().joined(separator: ",")
            let gateways = p.gateways.map(\.debugDescription).sorted().joined(separator: ",")
            let shape = "\(on) \(costly) \(p.supportsIPv4) \(p.supportsIPv6) \(interfaces) \(gateways)"
            DispatchQueue.main.async { MainActor.assumeIsolated { f(on, costly, shape) } }
        }
    }
}
