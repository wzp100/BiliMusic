import SwiftUI

struct AccountView: View {
    private enum Field { case username, password, country, code }
    @Environment(MusicClient.self) var client
    @FocusState private var focused: Field?
    @State private var username = ""
    @State private var password = ""
    @State private var country = "86"
    @State private var code = ""
    var body: some View {
        if let state = client.auth {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    if !state.face.isEmpty { Cover(url: state.face, edge: 46) }
                    Text(label(state)).font(.headline).accessibilityIdentifier("auth.status")
                }
                Chips {
                    if state.phase == .signedIn {
                        Pill("auth.logout", "退出登录") { client.send(.logout) }
                    } else {
                        Pill("auth.qr", "扫码登录") { client.send(.loginQr) }
                    }
                    Pill("auth.refresh", "刷新状态") { client.send(.refreshSession) }
                }
                if !state.qr.isEmpty { QRCode(rows: state.qr) }
                if state.phase != .signedIn {
                    FormField(id: "auth.username", title: "账号或手机号", text: $username)
                        .focused($focused, equals: .username)
                    FormField(id: "auth.secret", title: "密码", text: $password, secret: true)
                        .focused($focused, equals: .password)
                    if !state.challenge.isEmpty {
                        HumanVerification(html: state.challenge, completed: client.send)
                            .frame(height: 350)
                            .id(state.challenge).accessibilityIdentifier("auth.challenge")
                    }
                    if let url = URL(string: state.verificationUrl), url.scheme == "https" {
                        Link("继续安全验证", destination: url)
                    }
                    Chips {
                        Pill("auth.captcha", "人机验证") {
                            focused = nil
                            client.send(.beginVerification)
                        }
                        Pill("auth.password", "密码登录") {
                            focused = nil
                            client.send(.loginPassword(username: username, password: password))
                            password = ""
                        }
                    }
                    HStack {
                        FormField(id: "auth.country", title: "区号", text: $country)
                            .focused($focused, equals: .country).frame(width: 74)
                        FormField(id: "auth.sms.code", title: "短信验证码", text: $code)
                            .focused($focused, equals: .code)
                            #if os(iOS)
                            .textContentType(.oneTimeCode)
                            #endif
                    }
                    #if os(iOS)
                    .keyboardType(.numbersAndPunctuation)
                    #endif
                    Chips {
                        Pill("auth.sms", "发送验证码") {
                            focused = nil
                            client.send(.sendSms(country: country, phone: username))
                        }
                        Pill("auth.sms.login", "短信登录") {
                            focused = nil
                            client.send(.loginSms(code: code))
                            code = ""
                        }
                    }
                }
            }
            .submitLabel(.done)
            .onSubmit { focused = nil }
            .onChange(of: state.phase) { _, phase in
                if phase == .signedIn { password = ""; code = "" }
            }
        }
    }
    private func label(_ state: AuthState) -> String {
        switch state.phase {
        case .guest: "未登录"
        case .waiting: "请用哔哩哔哩扫码"
        case .scanned: "请在手机确认"
        case .expired: "二维码已过期"
        case .captcha: state.challenge.isEmpty ? "请继续登录" : "请完成验证"
        case .codeSent: "已发送验证码"
        case .signedIn: state.name
        }
    }
}

private struct QRCode: View {
    let rows: [String]
    var body: some View {
        Canvas { context, size in
            let edge = size.width / CGFloat(rows.count + 8)
            for (y, row) in rows.enumerated() {
                for (x, symbol) in row.enumerated() where symbol == "1" {
                    let cell = CGRect(x: CGFloat(x + 4) * edge, y: CGFloat(y + 4) * edge, width: edge + 0.1, height: edge + 0.1)
                    context.fill(Path(cell), with: .color(.black))
                }
            }
        }
        .frame(width: 224, height: 224).background(.white)
        .accessibilityLabel("登录二维码").accessibilityIdentifier("auth.code")
    }
}
