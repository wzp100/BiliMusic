using System.Security.Cryptography;
using System.Text;

namespace BiliMusic;

internal sealed class Installation
{
    public string Root { get; }
    public string Vault { get; } = "";
    public string Legacy { get; } = "";
    public bool Isolated { get; }
    public string? Warning { get; }
    private readonly bool canWrite;
    private string PathToVault => Path.Combine(Root, "session.dpapi");

    public Installation()
    {
#if DEBUG
        if (Guid.TryParse(Environment.GetEnvironmentVariable("BILIMUSIC_UI_TEST"), out var id))
        {
            Root = Path.Combine(Path.GetTempPath(), "BiliMusicTests", id.ToString());
            Isolated = true;
            Legacy = File.ReadAllText(Path.Combine(Root, "legacy.json"));
            return;
        }
#endif
        // The old persistent store, Chromium cookies and the encrypted DAV
        // file are never opened for write. Chromium secrets stay with Chromium.
        Root = Directory.CreateDirectory(Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "BiliMusic")).FullName;
        var snapshot = new FileInfo(Path.Combine(Root, "renderer-persistent-store.json"));
        if (snapshot.Exists)
        {
            try
            {
                if (snapshot.Length > 64L * 1024 * 1024) throw new IOException();
                Legacy = File.ReadAllText(snapshot.FullName, Encoding.UTF8);
            }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException)
            {
                Warning = "无法读取旧资料库，原文件已保留";
            }
        }
        try
        {
            if (File.Exists(PathToVault))
            {
                byte[] bytes = ProtectedData.Unprotect(File.ReadAllBytes(PathToVault), null, DataProtectionScope.CurrentUser);
                try { Vault = new UTF8Encoding(false, true).GetString(bytes); }
                finally { CryptographicOperations.ZeroMemory(bytes); }
            }
            canWrite = true;
        }
        catch (Exception error) when (error is IOException or CryptographicException or DecoderFallbackException or UnauthorizedAccessException)
        {
            Warning = "系统安全存储不可用，未覆盖原凭据";
        }
    }

    public void Persist(string value)
    {
        if (Isolated) return;
        if (!canWrite) throw new CryptographicException();
        var bytes = Encoding.UTF8.GetBytes(value);
        string tmp = PathToVault + "." + Guid.NewGuid().ToString("N");
        try
        {
            var encrypted = ProtectedData.Protect(bytes, null, DataProtectionScope.CurrentUser);
            File.WriteAllBytes(tmp, encrypted);
            File.Move(tmp, PathToVault, true);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(bytes);
            if (File.Exists(tmp)) File.Delete(tmp);
        }
    }
}
