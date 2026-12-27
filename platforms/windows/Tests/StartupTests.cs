using System.IO;
using Microsoft.VisualStudio.TestTools.UnitTesting;

namespace BiliMusic.Tests;

[TestClass]
public sealed class StartupTests : ScenarioTest
{
    [TestMethod] public void EmptyLibraryIsUsable() => CheckStartup("");
    [TestMethod] public void MigrationWarningAllowsNavigation() => CheckStartup("{invalid");
    [TestMethod] public void UnavailableStorageKeepsRecoveryVisible() => CheckStartup("", blockStore: true);
}

public abstract partial class ScenarioTest
{
    protected void CheckStartup(string legacy, bool blockStore = false)
    {
        try
        {
            Directory.CreateDirectory(DataDirectory);
            File.WriteAllText(Path.Combine(DataDirectory, "legacy.json"), legacy);
            File.WriteAllText(Path.Combine(DataDirectory, "offline.test"), "offline-v1");
            if (blockStore)
            {
                // Fail the real worker's open using only this test's sandbox.
                Directory.CreateDirectory(Path.Combine(DataDirectory, "bilimusic.sqlite3"));
                Launch();
                var reason = Content(Element("startup.error"));
                Assert.IsFalse(string.IsNullOrWhiteSpace(reason));
                Assert.IsNull(Find("nav.library"));
                Assert.IsNull(Find("playback.restore"));
                // The normal InfoBar disappears after five seconds.
                Thread.Sleep(5500);
                Assert.AreEqual(reason, Content(Element("startup.error")));
                Tap("startup.quit");
                Assert.IsTrue(app.WaitForExit(10000), "Error window did not exit");
                return;
            }
            Start();
            Assert.IsNull(Find("startup.error"));
            Assert.IsNull(Find("startup.loading"));
            if (legacy.Length != 0)
                StringAssert.Contains(Content(Element("app.notice")), "旧版数据未完全导入");
            Tap("nav.library");
            Element("library.playlists");
            Assert.IsNull(Find("playlist.open"));
            Tap("nav.settings");
            Element("settings.theme");
        }
        finally
        {
            Stop();
            if (Directory.Exists(DataDirectory)) Directory.Delete(DataDirectory, true);
        }
    }
}
