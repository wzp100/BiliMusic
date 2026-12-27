using BiliMusic.Core;

namespace BiliMusic;

/// Media Foundation requests bytes from its own worker. HTTP, referer, host
/// policy and range validation are in Rust. Closing the reader cancels pending IO.
internal sealed class DecoderStream : Stream
{
    private ulong handle;
    private long position;
    private long length;

    public DecoderStream(string source)
    {
        handle = Native.bm_media_open(source);
        if (handle == 0) throw new IOException("Audio source rejected");
    }

    public void Prepare()
    {
        length = checked((long)Native.bm_media_length(Volatile.Read(ref handle)));
        if (length <= 0) throw new IOException("Audio unavailable");
    }

    public override long Length => length;
    public override bool CanRead => Volatile.Read(ref handle) != 0;
    public override bool CanSeek => CanRead;
    public override bool CanWrite => false;
    public override long Position { get => position; set => Seek(value, SeekOrigin.Begin); }

    public override long Seek(long offset, SeekOrigin origin)
    {
        long target = origin switch
        {
            SeekOrigin.Begin => offset,
            SeekOrigin.Current => checked(position + offset),
            SeekOrigin.End => checked(length + offset),
            _ => throw new ArgumentException(nameof(origin))
        };
        if (target < 0) throw new IOException();
        return position = target;
    }

    public override unsafe int Read(byte[] buffer, int offset, int count)
    {
        ValidateBufferArguments(buffer, offset, count);
        if (count == 0 || position >= length) return 0;
        fixed (byte* ptr = &buffer[offset])
        {
            var size = Native.bm_media_read(Volatile.Read(ref handle), (ulong)position,
                (IntPtr)ptr, (uint)Math.Min(count, 1024 * 1024));
            if (size < 0) throw new IOException("Audio read failed");
            position += size;
            return checked((int)size);
        }
    }

    protected override void Dispose(bool disposing)
    {
        var token = Interlocked.Exchange(ref handle, 0);
        if (token != 0) Native.bm_media_close(token);
        base.Dispose(disposing);
    }

    public override void Flush() { }
    public override void SetLength(long value) => throw new NotSupportedException();
    public override void Write(byte[] buffer, int offset, int count) => throw new NotSupportedException();
}
