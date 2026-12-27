using System;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Text.Json.Serialization;
using System.Threading;

namespace BiliMusic.Core;

// User interface code only uses generated Command and CoreEvent records.
public sealed class Client : IDisposable
{
    private static readonly JsonSerializerOptions Format = new() {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
    };
    private ulong handle;

    public Client(string directory, string vault = "", string legacy = "")
    {
        if (Native.bm_version() != 1) throw new InvalidOperationException("Incompatible BiliMusic core");
        handle = Native.bm_open(directory, vault, legacy);
        if (handle == 0) throw new InvalidOperationException("Core startup failed");
    }

    public long Send(Command command)
    {
        var id = Volatile.Read(ref handle);
        if (id == 0) throw new ObjectDisposedException(nameof(Client));
        var request = Native.bm_send(id, JsonSerializer.Serialize(command, Format));
        if (request == 0) throw new InvalidOperationException("Command rejected");
        return request;
    }

    // Blocking. Call on a dedicated worker. Dispose on the owner thread releases a pending read.
    public CoreEvent? Read()
    {
        var ptr = Native.bm_next(Volatile.Read(ref handle));
        if (ptr == IntPtr.Zero) return null;
        try
        {
            return JsonSerializer.Deserialize<CoreEvent>(Marshal.PtrToStringUTF8(ptr)!, Format)
                ?? throw new JsonException("Invalid core event");
        }
        finally { Native.bm_free(ptr); }
    }

    public void Dispose()
    {
        var id = Interlocked.Exchange(ref handle, 0);
        if (id != 0) Native.bm_close(id);
        GC.SuppressFinalize(this);
    }
    ~Client() { Dispose(); }
}
