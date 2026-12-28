using System.Runtime.InteropServices;
using BiliMusic.Core;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

namespace BiliMusic;

/// Windows owns the thumbnail and forwards THBN_CLICKED on WM_COMMAND.
/// Keep all transport choices, including queue order, in the Rust reducer.
internal sealed class TaskbarPlayer : IDisposable
{
    private const uint Previous = 1501, Toggle = 1502, Next = 1503;
    private readonly nint hwnd;
    private readonly Action<Command> send;
    private readonly nint[] symbols = [Glyph(0), Glyph(1), Glyph(2), Glyph(3)];
    private ITaskbarList3? shell;
    private PlaybackState? state;
    private bool added, disposed;
    private string cover = "";
    private int generation;
    private nint applicationSmall, applicationLarge, currentIcon;
    private const uint SetIcon = 0x0080; // WM_SETICON

    public TaskbarPlayer(nint window, Action<Command> dispatch)
    {
        hwnd = window;
        send = dispatch;
        Attach();
    }

    public void Attach()
    {
        if (disposed) return;
        try
        {
            shell ??= (ITaskbarList3)new TaskbarList();
            shell.HrInit();
            added = false;
            RestoreApplicationIcon();
            cover = "";
            Update(state);
        }
        catch (COMException) { /* Explorer may not have created its button yet. */ }
    }

    public void Update(PlaybackState? value)
    {
        state = value;
        if (disposed || shell == null) return;
        var track = value?.Current?.Track;
        bool playing = value?.WantsPlay == true;
        Thumb Button(uint id, int shape, string name) => new()
        {
            Mask = 0xE, Id = id, Icon = symbols[shape], Tip = name + " · BiliMusic",
            Flags = track == null ? 8u : 0u
        };
        Thumb[] buttons = [Button(Previous, 0, "上一首"),
            Button(Toggle, playing ? 2 : 1, playing ? "暂停" : "播放"), Button(Next, 3, "下一首")];
        try
        {
            if (!added)
            {
                // The initial registration can race TaskbarButtonCreated.
                // Explorer allows a single toolbar per taskbar button.
                try { shell.ThumbBarAddButtons(hwnd, (uint)buttons.Length, buttons); }
                catch (COMException)
                {
                    shell.ThumbBarUpdateButtons(hwnd, (uint)buttons.Length, buttons);
                }
                added = true;
            }
            else shell.ThumbBarUpdateButtons(hwnd, (uint)buttons.Length, buttons);
        }
        catch (COMException) { added = false; return; }

        // Failure to set an overlay does not invalidate a working toolbar.
        try
        {
            shell.SetThumbnailTooltip(hwnd, track == null ? "BiliMusic" : $"{track.Title} · {track.Artist}");
            string url = track?.CoverUrl ?? "";
            if (url != cover)
            {
                cover = url;
                ++generation;
                RestoreApplicationIcon();
                shell.SetOverlayIcon(hwnd, 0, "");
                if (track != null) _ = Overlay(url, track.AlbumTitle ?? track.Title, generation);
            }
        }
        catch (COMException) { /* Explorer may be rebuilding the preview. */ }
    }

    private async Task Overlay(string url, string title, int request)
    {
        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri) || uri.Scheme != Uri.UriSchemeHttps) return;
        nint image = 0;
        try
        {
            using var input = await RandomAccessStreamReference.CreateFromUri(uri).OpenReadAsync();
            if (input.Size > 24 * 1024 * 1024 || disposed || generation != request) return;
            var reader = await BitmapDecoder.CreateAsync(input);
            uint edge = Math.Min(reader.PixelWidth, reader.PixelHeight);
            if (edge == 0 || Math.Max(reader.PixelWidth, reader.PixelHeight) > 16_384) return;
            uint width = reader.PixelWidth * 32 / edge, height = reader.PixelHeight * 32 / edge;
            var transform = new BitmapTransform
            {
                ScaledWidth = width, ScaledHeight = height,
                Bounds = new BitmapBounds { X = (width - 32) / 2, Y = (height - 32) / 2, Width = 32, Height = 32 }
            };
            var provider = await reader.GetPixelDataAsync(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied,
                transform, ExifOrientationMode.IgnoreExifOrientation, ColorManagementMode.DoNotColorManage);
            if (disposed || generation != request) return;
            var pixels = provider.DetachPixelData();
            if (pixels.Length != 4096) return;
            // CreateIcon accepts a bottom-up bitmap. The decoder returns top-down BGRA.
            var rows = new byte[pixels.Length];
            for (int row = 0; row < 32; ++row)
                System.Buffer.BlockCopy(pixels, row * 128, rows, (31 - row) * 128, 128);
            image = CreateIcon(0, 32, 32, 1, 32, new byte[128], rows);
            if (image == 0 || disposed || generation != request) return;
            shell?.SetOverlayIcon(hwnd, image, title);
            // Explorer copies the overlay, but the window borrows both icon
            // handles. Preserve the original pair for a track with no art.
            applicationSmall = SendMessageW(hwnd, SetIcon, 0, image);
            applicationLarge = SendMessageW(hwnd, SetIcon, 1, image);
            currentIcon = image;
            image = 0;
        }
        catch (Exception) { /* A missing cover must not disable the controls. */ }
        finally { if (image != 0) DestroyIcon(image); }
    }

    private void RestoreApplicationIcon()
    {
        if (currentIcon == 0) return;
        SendMessageW(hwnd, SetIcon, 0, applicationSmall);
        SendMessageW(hwnd, SetIcon, 1, applicationLarge);
        DestroyIcon(currentIcon);
        currentIcon = 0;
    }

    public bool Invoke(uint id)
    {
        if (disposed || state?.Current == null) return false;
        switch (id)
        {
            case Previous: send(new Command.Previous()); break;
            case Toggle: send(state.WantsPlay ? new Command.Pause() : new Command.Resume()); break;
            case Next: send(new Command.Next()); break;
            default: return false;
        }
        return true;
    }

    private static nint Glyph(int shape)
    {
        var and = Enumerable.Repeat((byte)255, 32).ToArray();
        byte[] xor = new byte[32];
        for (int y = 2; y < 14; y++)
        for (int x = 2; x < 14; x++)
        {
            int dx = shape == 0 ? 15 - x : x;
            bool on = shape switch
            {
                2 => x is >= 3 and <= 6 or >= 9 and <= 12,
                1 => dx >= 3 && dx <= 13 - Math.Abs(2*y - 15),
                _ => dx >= 12 || dx <= 11 - Math.Abs(2*y - 15)*4/5
            };
            if (!on) continue;
            var bit = (byte)(128 >> (x % 8));
            and[2*y+x/8] &= (byte)~bit;
            xor[2*y+x/8] |= bit;
        }
        return CreateIcon(0, 16, 16, 1, 1, and, xor);
    }

    public void Dispose()
    {
        if (disposed) return;
        disposed = true;
        RestoreApplicationIcon();
        foreach (var icon in symbols) if (icon != 0) DestroyIcon(icon);
        if (shell != null) Marshal.FinalReleaseComObject(shell);
        shell = null;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode, Pack = 8)]
    private struct Thumb
    {
        public uint Mask, Id, Bitmap;
        public nint Icon;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 260)] public string Tip;
        public uint Flags;
    }

    [ComImport, Guid("56FDF344-FD6D-11D0-958A-006097C9A090")]
    private class TaskbarList { }

    [ComImport, Guid("EA1AFB91-9E28-4B86-90E9-9E9F8A5EEFAF"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface ITaskbarList3
    {
        void HrInit();
        void AddTab(nint window);
        void DeleteTab(nint window);
        void ActivateTab(nint window);
        void SetActiveAlt(nint window);
        void MarkFullscreenWindow(nint window, int full);
        void SetProgressValue(nint window, ulong done, ulong total);
        void SetProgressState(nint window, uint state);
        void RegisterTab(nint tab, nint owner);
        void UnregisterTab(nint tab);
        void SetTabOrder(nint tab, nint before);
        void SetTabActive(nint tab, nint owner, uint reserved);
        void ThumbBarAddButtons(nint window, uint count, [In,MarshalAs(UnmanagedType.LPArray, SizeParamIndex=1)] Thumb[] buttons);
        void ThumbBarUpdateButtons(nint window, uint count, [In,MarshalAs(UnmanagedType.LPArray, SizeParamIndex=1)] Thumb[] buttons);
        void ThumbBarSetImageList(nint window, nint list);
        void SetOverlayIcon(nint window, nint icon, [MarshalAs(UnmanagedType.LPWStr)] string title);
        void SetThumbnailTooltip(nint window, [MarshalAs(UnmanagedType.LPWStr)] string title);
        void SetThumbnailClip(nint window, nint rect);
    }
    [DllImport("user32.dll", ExactSpelling=true)] private static extern nint SendMessageW(nint hwnd, uint message, nuint value, nint data);
    [DllImport("user32.dll")] private static extern bool DestroyIcon(nint icon);
    [DllImport("user32.dll")] private static extern nint CreateIcon(nint module, int width, int height,
        byte planes, byte bpp, byte[] and, byte[] xor);
}
