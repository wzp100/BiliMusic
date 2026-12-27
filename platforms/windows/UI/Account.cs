using System.Runtime.InteropServices.WindowsRuntime;
using BiliMusic.Core;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.System;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    private void Account(StackPanel view)
    {
        if (client.Auth is not { } state) return;
        string status = state.Phase switch
        {
            LoginPhase.Guest => "未登录", LoginPhase.Waiting => "请用哔哩哔哩扫码",
            LoginPhase.Scanned => "请在手机确认", LoginPhase.Expired => "二维码已过期",
            LoginPhase.Captcha => state.Challenge.Length == 0 ? "请继续登录" : "请完成验证",
            LoginPhase.CodeSent => "已发送验证码", _ => state.Name
        };
        view.Children.Add(Mark(Text(status, 16, true), "auth.status"));
        view.Children.Add(Chips(
            state.Phase == LoginPhase.SignedIn ? Pill("auth.logout", "退出登录", () => Send(new Command.Logout()))
                : Pill("auth.qr", "扫码登录", () => Send(new Command.LoginQr())),
            Pill("auth.refresh", "刷新状态", () => Send(new Command.RefreshSession()))));
        if (state.Qr.Length > 0) view.Children.Add(QrImage(state.Qr));
        if (state.Phase == LoginPhase.SignedIn) return;
        view.Children.Add(Field("auth.username", "账号或手机号", username, value => username = value));
        var password = Secret("auth.secret", "密码");
        view.Children.Add(password);
        if (state.Challenge.Length > 0) view.Children.Add(Verification(state.Challenge));
        if (Uri.TryCreate(state.VerificationUrl, UriKind.Absolute, out var url) && url.Scheme == "https")
            view.Children.Add(Pill("auth.continue", "继续安全验证", () => _ = Launcher.LaunchUriAsync(url)));
        view.Children.Add(Chips(
            Pill("auth.captcha", "人机验证", () => Send(new Command.BeginVerification())),
            Pill("auth.password", "密码登录", () =>
            {
                Send(new Command.LoginPassword(username, password.Password));
                password.Password = "";
            })));
        var region = Field("auth.country", "区号", country, value => country = value);
        region.Width = 76;
        var pin = Field("auth.sms.code", "短信验证码", code, value => code = value);
        view.Children.Add(Strip(1, region, pin));
        view.Children.Add(Chips(
            Pill("auth.sms", "发送验证码", () => Send(new Command.SendSms(country, username))),
            Pill("auth.sms.login", "短信登录", () => { Send(new Command.LoginSms(code)); pin.Text = code = ""; })));
    }

    private static Image QrImage(string[] rows)
    {
        const int scale = 5;
        int side = (rows.Length + 8) * scale;
        var bitmap = new WriteableBitmap(side, side);
        var pixels = new byte[side * side * 4];
        Array.Fill(pixels, (byte)255);
        for (int y = 0; y < rows.Length; ++y)
        for (int x = 0; x < rows[y].Length; ++x)
        {
            if (rows[y][x] != '1') continue;
            for (int j = 0; j < scale; ++j)
            for (int i = 0; i < scale; ++i)
            {
                int p = (((y + 4) * scale + j) * side + (x + 4) * scale + i) * 4;
                pixels[p] = pixels[p + 1] = pixels[p + 2] = 0;
            }
        }
        using (var stream = bitmap.PixelBuffer.AsStream()) stream.Write(pixels, 0, pixels.Length);
        bitmap.Invalidate();
        return Mark(new Image { Source = bitmap, Width = 224, Height = 224, HorizontalAlignment = HorizontalAlignment.Left },
            "auth.code", "登录二维码");
    }
}
