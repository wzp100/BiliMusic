import SwiftUI
import WebKit

#if os(macOS)
typealias VerificationRepresentable = NSViewRepresentable
#else
typealias VerificationRepresentable = UIViewRepresentable
#endif

/// WebKit is used only for the interactive human-verification challenge.
/// The isolated web view has no native script handlers or access to the vault.
struct HumanVerification: VerificationRepresentable {
    let html: String
    let completed: (Command) -> Void
    func makeCoordinator() -> Delegate { Delegate(completed) }

    private func webView(_ context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        config.preferences.javaScriptCanOpenWindowsAutomatically = false
        let view = WKWebView(frame: .zero, configuration: config)
        view.navigationDelegate = context.coordinator
        view.loadHTMLString(html, baseURL: URL(string: "https://verify.invalid/"))
        return view
    }
    #if os(macOS)
    func makeNSView(context: Context) -> WKWebView { webView(context) }
    func updateNSView(_ view: WKWebView, context: Context) {}
    #else
    func makeUIView(context: Context) -> WKWebView { webView(context) }
    func updateUIView(_ view: WKWebView, context: Context) {}
    #endif

    final class Delegate: NSObject, WKNavigationDelegate {
        private let completed: (Command) -> Void
        private var initialNavigation = true
        init(_ completed: @escaping (Command) -> Void) { self.completed = completed }
        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = navigationAction.request.url, let frame = navigationAction.targetFrame else {
                decisionHandler(.cancel)
                return
            }
            if !frame.isMainFrame {
                decisionHandler(url.scheme == "https" || url.scheme == "about" ? .allow : .cancel)
                return
            }
            if initialNavigation && (url.host == "verify.invalid" || url.absoluteString == "about:blank") {
                initialNavigation = false
                decisionHandler(.allow)
                return
            }
            decisionHandler(.cancel)
            guard url.scheme == "bilimusic-verify", url.host == "success", navigationAction.sourceFrame.isMainFrame else { return }
            let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            func field(_ name: String) -> String { items.first { $0.name == name }?.value ?? "" }
            completed(.completeVerification(challenge: field("geetest_challenge"), validate: field("geetest_validate"),
                                            seccode: field("geetest_seccode")))
        }
    }
}
