import CoreBridge
import SwiftUI
import WebKit

/// Sign-in happens on Google's own page. WebKit keeps nothing on disk; the cookies
/// are read once, stored in the Keychain, and handed to Rust in memory.
struct SignInView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismissWindow) private var dismissWindow

    var body: some View {
        VStack(spacing: 0) {
            SignInWebView { session in
                model.signedIn(with: session)
                dismissWindow(id: "signin")
            }
            Divider()
            HStack {
                Image(systemName: "lock.shield").foregroundStyle(.secondary)
                Text("Used only for your library and likes. Playback never uses your account.")
                    .font(.caption).foregroundStyle(.secondary)
                Spacer()
                Button("Cancel") {
                    model.showSignIn = false
                    dismissWindow(id: "signin")
                }
            }
            .padding(10)
        }
        .onDisappear { model.showSignIn = false }
    }
}

struct SignInWebView: NSViewRepresentable {
    let done: (Session) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(done: done) }

    func makeNSView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        let web = WKWebView(frame: .zero, configuration: config)
        web.navigationDelegate = context.coordinator
        web.customUserAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
        let url = URL(string: "https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F")!
        web.load(URLRequest(url: url))
        return web
    }

    func updateNSView(_ nsView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        let done: (Session) -> Void
        private var finished = false

        init(done: @escaping (Session) -> Void) { self.done = done }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            guard !finished, webView.url?.host == "music.youtube.com" else { return }
            webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
                guard let self, !self.finished else { return }
                let yt = cookies.filter { $0.domain.hasSuffix("youtube.com") }
                guard yt.contains(where: { $0.name == "SAPISID" || $0.name == "__Secure-3PAPISID" }) else { return }
                self.finished = true
                let header = yt.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
                self.done(Session(cookie: header, authUser: 0))
            }
        }
    }
}

/// Pairing the phone, and what's paired.
struct PhoneSection: View {
    @Environment(AppModel.self) private var model
    @State private var code: PairingCode?
    @State private var devices: [PairedDevice] = []
    @State private var share = false

    var body: some View {
        Section {
            if let code, code.expiresAt > Int64(Date().timeIntervalSince1970) {
                VStack(alignment: .leading, spacing: 6) {
                    Text(code.code.prefix(3) + " " + code.code.suffix(3))
                        .font(.system(size: 34, weight: .bold, design: .rounded).monospacedDigit())
                        .textSelection(.enabled)
                    Text("In Humset Music on your phone, open Settings, tap this Mac and enter this code. It works once, for ten minutes.")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            HStack {
                Button(devices.isEmpty ? "Pair a Phone…" : "Pair Another Phone…") { code = model.client.pairingCode() }
                if !devices.isEmpty {
                    Button("Unpair All") {
                        model.client.unpairAll()
                        devices = []
                    }
                }
            }
            ForEach(devices, id: \.name) { d in
                LabeledContent(d.name, value: model.bridge.phones.contains { $0.name == d.name } ? "Connected" : d.lastSeen.map { "synced " + Self.ago($0) } ?? "paired")
            }
            if !devices.isEmpty {
                Toggle(isOn: $share) {
                    Text("Share my YouTube sign-in with paired phones")
                    Text("Your liked songs and playlists show up on the phone. It's encrypted for each phone, and turning this off signs the phones out.")
                }
                .disabled(!model.signedIn && !share)
                .onChange(of: share) { _, on in model.client.setShareAccount(on) }
            }
            if let s = model.sync {
                if s.serverPort == nil {
                    Text("Not listening for the phone.").font(.caption).foregroundStyle(.warn)
                }
            }
        } header: {
            Text("Phone")
        } footer: {
            Text("See and control what your phone plays from the menu bar, and move music between the two. They also sync history, recent searches, lyrics choices and where you left off, all directly over your Wi-Fi. Nothing goes through a server.")
                .font(.caption).foregroundStyle(.secondary)
        }
        .task(id: model.sync?.lastSyncAt) {
            devices = model.client.pairedDevices()
            share = model.client.syncStatus().sharingAccount
        }
    }

    static func ago(_ t: Int64) -> String {
        let f = RelativeDateTimeFormatter()
        f.unitsStyle = .full
        return f.localizedString(for: Date(timeIntervalSince1970: TimeInterval(t)), relativeTo: Date())
    }
}
