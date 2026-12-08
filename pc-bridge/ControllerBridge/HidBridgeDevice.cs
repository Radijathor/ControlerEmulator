using System.Runtime.InteropServices;
using System.Threading;
using Microsoft.Win32.SafeHandles;
using static ControllerBridge.NativeHid;

namespace ControllerBridge;

/// <summary>
/// The phone's vendor HID collection (usage page 0xFF43, usage 0x01), opened for
/// overlapped reads and writes.
/// </summary>
internal sealed unsafe class HidBridgeDevice : IDisposable
{
    private const ushort BridgeUsagePage = 0xFF43;
    private const ushort BridgeUsage = 0x01;
    private const int ExpectedInputLength = 10;
    private const int ExpectedOutputLength = 2;

    private static readonly HashSet<string> LoggedSkips = new(StringComparer.OrdinalIgnoreCase);

    private readonly SafeFileHandle _handle;
    private readonly ushort _inputLength;
    private readonly ushort _outputLength;

    public string Path { get; }
    public bool WriteAccess { get; }

    private HidBridgeDevice(string path, SafeFileHandle handle, ushort inputLength, ushort outputLength, bool writeAccess)
    {
        Path = path;
        _handle = handle;
        _inputLength = inputLength;
        _outputLength = outputLength;
        WriteAccess = writeAccess;
    }

    /// <summary>Enumerates HID interfaces and opens the first one matching the bridge usage; null if none.</summary>
    public static HidBridgeDevice? Find()
    {
        HidD_GetHidGuid(out Guid hidGuid);
        IntPtr set = SetupDiGetClassDevsW(ref hidGuid, IntPtr.Zero, IntPtr.Zero, DIGCF_PRESENT | DIGCF_DEVICEINTERFACE);
        if (set == InvalidHandleValue || set == IntPtr.Zero) return null;

        try
        {
            for (uint index = 0; ; index++)
            {
                var data = new SP_DEVICE_INTERFACE_DATA { cbSize = (uint)sizeof(SP_DEVICE_INTERFACE_DATA) };
                if (!SetupDiEnumDeviceInterfaces(set, IntPtr.Zero, ref hidGuid, index, ref data))
                    break; // ERROR_NO_MORE_ITEMS or a real failure; either way we are done

                string? path = GetInterfacePath(set, ref data);
                if (path == null) continue;

                var device = TryOpenIfBridge(path);
                if (device != null) return device;
            }
        }
        finally
        {
            SetupDiDestroyDeviceInfoList(set);
        }
        return null;
    }

    private static string? GetInterfacePath(IntPtr set, ref SP_DEVICE_INTERFACE_DATA data)
    {
        SetupDiGetDeviceInterfaceDetailW(set, ref data, IntPtr.Zero, 0, out uint required, IntPtr.Zero);
        if (required == 0) return null;

        IntPtr buffer = Marshal.AllocHGlobal((int)required);
        try
        {
            // SP_DEVICE_INTERFACE_DETAIL_DATA_W: DWORD cbSize, then WCHAR DevicePath[].
            // cbSize is the size of the fixed part: 8 on x64, 6 on x86.
            Marshal.WriteInt32(buffer, IntPtr.Size == 8 ? 8 : 6);
            if (!SetupDiGetDeviceInterfaceDetailW(set, ref data, buffer, required, out _, IntPtr.Zero))
                return null;
            return Marshal.PtrToStringUni(buffer + 4);
        }
        finally
        {
            Marshal.FreeHGlobal(buffer);
        }
    }

    private static HidBridgeDevice? TryOpenIfBridge(string path)
    {
        // Probe: read/write first, then query-only access (0), which is enough for caps.
        using var probe = OpenProbe(path);
        if (probe == null) return null;

        if (!HidD_GetPreparsedData(probe, out IntPtr preparsed)) return null;
        HIDP_CAPS caps;
        try
        {
            if (HidP_GetCaps(preparsed, out caps) != HIDP_STATUS_SUCCESS) return null;
        }
        finally
        {
            HidD_FreePreparsedData(preparsed);
        }

        if (caps.UsagePage != BridgeUsagePage || caps.Usage != BridgeUsage) return null;

        if (caps.InputReportByteLength != ExpectedInputLength || caps.OutputReportByteLength != ExpectedOutputLength)
        {
            if (LoggedSkips.Add(path))
                Logger.Log($"Skipping bridge collection with unexpected report sizes " +
                           $"(in={caps.InputReportByteLength}, out={caps.OutputReportByteLength}): {path}");
            return null;
        }

        // Real open: overlapped, read/write; fall back to read-only (heartbeats will then fail).
        bool writable = true;
        var handle = CreateFileW(path, GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE,
            IntPtr.Zero, OPEN_EXISTING, FILE_FLAG_OVERLAPPED, IntPtr.Zero);
        if (handle.IsInvalid)
        {
            int err = Marshal.GetLastWin32Error();
            handle.Dispose();
            handle = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                IntPtr.Zero, OPEN_EXISTING, FILE_FLAG_OVERLAPPED, IntPtr.Zero);
            writable = false;
            if (handle.IsInvalid)
            {
                if (LoggedSkips.Add(path + "#open"))
                    Logger.Log($"Found bridge collection but could not open it (error {err}): {path}");
                handle.Dispose();
                return null;
            }
            Logger.Log($"Opened bridge collection read-only (read/write open failed with {err}): {path}");
        }

        return new HidBridgeDevice(path, handle, caps.InputReportByteLength, caps.OutputReportByteLength, writable);
    }

    private static SafeFileHandle? OpenProbe(string path)
    {
        foreach (uint access in new[] { GENERIC_READ | GENERIC_WRITE, 0u })
        {
            var h = CreateFileW(path, access, FILE_SHARE_READ | FILE_SHARE_WRITE, IntPtr.Zero, OPEN_EXISTING, 0, IntPtr.Zero);
            if (!h.IsInvalid) return h;
            h.Dispose();
        }
        return null;
    }

    /// <summary>
    /// Blocks reading input reports and calls <paramref name="onReport"/> with each.
    /// Returns when <paramref name="stop"/> is signalled; throws IOException when the read fails
    /// (device gone).
    /// </summary>
    public void ReadLoop(ReadOnlySpanAction onReport, WaitHandle stop)
    {
        uint length = _inputLength;
        byte* buffer = (byte*)NativeMemory.Alloc(length);
        NativeOverlapped* ov = (NativeOverlapped*)NativeMemory.AllocZeroed((nuint)sizeof(NativeOverlapped));
        using var evt = new ManualResetEvent(false);
        var waits = new WaitHandle[] { evt, stop };
        try
        {
            while (true)
            {
                if (stop.WaitOne(0)) return;

                evt.Reset();
                *ov = default;
                ov->EventHandle = evt.SafeWaitHandle.DangerousGetHandle();

                if (!ReadFile(_handle, buffer, length, null, ov))
                {
                    int err = Marshal.GetLastWin32Error();
                    if (err != ERROR_IO_PENDING)
                        throw new IOException($"ReadFile failed (error {err})");
                }

                if (WaitHandle.WaitAny(waits) == 1)
                {
                    CancelIoEx(_handle, ov);
                    GetOverlappedResult(_handle, ov, out _, true); // must finish before the buffers are freed
                    return;
                }

                if (!GetOverlappedResult(_handle, ov, out uint transferred, false))
                    throw new IOException($"Read failed (error {Marshal.GetLastWin32Error()})");

                onReport(new ReadOnlySpan<byte>(buffer, (int)transferred));
            }
        }
        finally
        {
            NativeMemory.Free(ov);
            NativeMemory.Free(buffer);
        }
    }

    /// <summary>Sends [0x03, 0x01]. WriteFile first, HidD_SetOutputReport as fallback. Single caller thread only.</summary>
    public bool SendHeartbeat()
    {
        uint length = _outputLength;
        byte* buffer = stackalloc byte[ExpectedOutputLength];
        buffer[0] = 0x03;
        buffer[1] = 0x01;

        if (WriteOverlapped(buffer, length)) return true;
        return HidD_SetOutputReport(_handle, buffer, length);
    }

    private bool WriteOverlapped(byte* buffer, uint length)
    {
        NativeOverlapped* ov = (NativeOverlapped*)NativeMemory.AllocZeroed((nuint)sizeof(NativeOverlapped));
        using var evt = new ManualResetEvent(false);
        try
        {
            ov->EventHandle = evt.SafeWaitHandle.DangerousGetHandle();
            if (!WriteFile(_handle, buffer, length, null, ov))
            {
                if (Marshal.GetLastWin32Error() != ERROR_IO_PENDING) return false;
                if (!evt.WaitOne(300))
                {
                    CancelIoEx(_handle, ov);
                    GetOverlappedResult(_handle, ov, out _, true);
                    return false;
                }
            }
            return GetOverlappedResult(_handle, ov, out _, false);
        }
        finally
        {
            NativeMemory.Free(ov);
        }
    }

    public void Dispose() => _handle.Dispose();
}

internal delegate void ReadOnlySpanAction(ReadOnlySpan<byte> data);
