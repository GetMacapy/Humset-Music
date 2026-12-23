import CoreBridge
import Foundation
import Observation

/// Who is signed in, for the sidebar and Settings. Kept so the name is there at once next time.
@Observable
final class AccountInfo {
    private(set) var name: String?
    private(set) var handle: String?
    private(set) var photo: String?
    /// YouTube no longer accepts the saved sign-in.
    var expired = false
    @ObservationIgnored private let client: CoreClient
    @ObservationIgnored private let disk = UserDefaults.standard

    init(client: CoreClient) {
        self.client = client
        if client.signedIn {
            name = disk.string(forKey: "account.name")
            handle = disk.string(forKey: "account.handle")
            photo = disk.string(forKey: "account.photo")
        }
    }

    func refresh() {
        guard client.signedIn else { return }
        Task {
            do {
                let a = try await client.account()
                guard client.signedIn else { return }
                (name, handle, photo, expired) = (a.name, a.handle, a.photo, false)
                disk.set(name, forKey: "account.name")
                disk.set(handle, forKey: "account.handle")
                disk.set(photo, forKey: "account.photo")
            } catch CoreError.SignedOut {
                expired = true
            } catch {
                // Offline, or YouTube is slow: the name can wait.
            }
        }
    }

    func forget() {
        (name, handle, photo, expired) = (nil, nil, nil, false)
        for k in ["name", "handle", "photo"] { disk.removeObject(forKey: "account.\(k)") }
    }
}
