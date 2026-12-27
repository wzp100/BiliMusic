using BiliMusic.Core;
using Microsoft.UI.Xaml.Controls;
using Windows.Foundation;

namespace BiliMusic;

internal sealed partial class MainWindow
{
    // Only the explicit, human-operated challenge gets an embedded web view.
    private WebView2 Verification(string html)
    {
        var web = Mark(new WebView2 { Height = 350 }, "auth.challenge");
        web.Loaded += async (_, _) =>
        {
            try
            {
                await web.EnsureCoreWebView2Async();
                if (!web.IsLoaded) return;
                var browser = web.CoreWebView2;
                browser.Settings.AreHostObjectsAllowed = false;
                browser.Settings.IsWebMessageEnabled = false;
                browser.Settings.AreDefaultContextMenusEnabled = false;
                browser.NewWindowRequested += (_, e) => e.Handled = true;
                browser.DownloadStarting += (_, e) => e.Cancel = true;
                browser.PermissionRequested += (_, e) =>
                    e.State = Microsoft.Web.WebView2.Core.CoreWebView2PermissionState.Deny;
                bool initial = true;
                browser.NavigationStarting += (_, e) =>
                {
                    if (initial && (e.Uri == "about:blank" || e.Uri.StartsWith("data:text/html", StringComparison.Ordinal)))
                    {
                        initial = false;
                        return;
                    }
                    e.Cancel = true;
                    if (!Uri.TryCreate(e.Uri, UriKind.Absolute, out var url) ||
                        url.Scheme != "bilimusic-verify" || url.Host != "success") return;
                    var fields = new WwwFormUrlDecoder(url.Query);
                    string FieldValue(string key) => fields.FirstOrDefault(x => x.Name == key)?.Value ?? "";
                    Send(new Command.CompleteVerification(FieldValue("geetest_challenge"), FieldValue("geetest_validate"),
                        FieldValue("geetest_seccode")));
                };
                browser.NavigateToString(html);
            }
            catch { Notify("无法载入人机验证，请检查系统 WebView2 组件"); }
        };
        web.Unloaded += (_, _) => web.Close();
        return web;
    }
}
