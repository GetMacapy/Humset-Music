import Foundation
import OSLog
import Sparkle

/// New versions of the app, through Sparkle. The list of versions is mac/appcast.xml in the repository;
/// a download is installed only if it is signed with the project's own key (SUPublicEDKey).
@Observable
final class Updater: NSObject, SPUUpdaterDelegate {
    static let shared = Updater()

    private(set) var canCheck = false
    var daily = true {
        didSet { if daily != oldValue { controller?.updater.automaticallyChecksForUpdates = daily } }
    }

    @ObservationIgnored private var controller: SPUStandardUpdaterController?
    @ObservationIgnored private var watch: NSKeyValueObservation?

    /// A test copy stays as it is, unless it is given a feed of its own.
    func start() {
        guard controller == nil, Places.test == nil || testFeed != nil else { return }
        let c = SPUStandardUpdaterController(startingUpdater: true, updaterDelegate: self, userDriverDelegate: nil)
        controller = c
        daily = c.updater.automaticallyChecksForUpdates
        watch = c.updater.observe(\.canCheckForUpdates, options: [.initial, .new]) { [weak self] _, change in
            let can = change.newValue ?? false
            Task { @MainActor in self?.canCheck = can }
        }
    }

    func check() { controller?.checkForUpdates(nil) }

    private var testFeed: String? {
        #if HUMSET_TEST
        ProcessInfo.processInfo.environment["HUMSET_TEST_FEED"]
        #else
        nil
        #endif
    }

    func feedURLString(for updater: SPUUpdater) -> String? { testFeed }

    /// Sparkle tells the person; this keeps the reason for later.
    func updater(_ updater: SPUUpdater, didAbortWithError error: any Error) {
        let e = error as NSError
        guard e.code != Int(SUError.noUpdateError.rawValue) else { return }
        let why = "\(e.code) \(e.localizedDescription) \((e.userInfo[NSUnderlyingErrorKey] as? NSError)?.localizedDescription ?? "")"
        Logger(subsystem: "local.humset.app", category: "updates").error("update failed: \(why, privacy: .public)")
    }
}
