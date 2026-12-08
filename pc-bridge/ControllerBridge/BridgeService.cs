using System.Threading;
using Nefarius.ViGEm.Client;
using Nefarius.ViGEm.Client.Exceptions;

namespace ControllerBridge;

internal enum BridgeStatus
{
    Waiting,
    Connected,
    DriverMissing,
}

/// <summary>
/// Background worker: finds the phone, owns the virtual pad for exactly as long as
/// the phone's collection is readable, and sends heartbeats meanwhile.
/// </summary>
internal sealed class BridgeService
{
    private static readonly TimeSpan ScanInterval = TimeSpan.FromSeconds(2);
    private static readonly TimeSpan DriverRetryInterval = TimeSpan.FromSeconds(10);
    private const int HeartbeatMs = 500;

    private readonly ManualResetEvent _stop = new(false);
    private Thread? _thread;
    private ViGEmClient? _client;
    private volatile BridgeStatus _status = BridgeStatus.Waiting;

    public BridgeStatus Status => _status;

    /// <summary>Raised on a worker thread; subscribers must marshal to the UI themselves.</summary>
    public event Action<BridgeStatus>? StatusChanged;

    public void Start()
    {
        _thread = new Thread(Run) { IsBackground = true, Name = "BridgeService" };
        _thread.Start();
    }

    /// <summary>Stops the worker, which disconnects the virtual pad on the way out.</summary>
    public void Stop()
    {
        _stop.Set();
        if (_thread != null && Thread.CurrentThread != _thread)
            _thread.Join(TimeSpan.FromSeconds(3));
        try { _client?.Dispose(); } catch { }
        _client = null;
    }

    private void SetStatus(BridgeStatus status)
    {
        if (_status == status) return;
        _status = status;
        StatusChanged?.Invoke(status);
    }

    private void Run()
    {
        while (!_stop.WaitOne(0))
        {
            if (_client == null && !TryCreateClient())
            {
                SetStatus(BridgeStatus.DriverMissing);
                if (_stop.WaitOne(DriverRetryInterval)) break;
                continue;
            }

            SetStatus(BridgeStatus.Waiting);

            HidBridgeDevice? device = null;
            try
            {
                device = HidBridgeDevice.Find();
            }
            catch (Exception e)
            {
                Logger.Log($"Device scan error: {e.Message}");
            }

            if (device == null)
            {
                if (_stop.WaitOne(ScanInterval)) break;
                continue;
            }

            RunSession(device);

            // Brief pause so a half-gone device is not re-opened instantly.
            if (_stop.WaitOne(ScanInterval)) break;
        }

        SetStatus(BridgeStatus.Waiting);
    }

    private bool TryCreateClient()
    {
        try
        {
            _client = new ViGEmClient();
            Logger.Log("ViGEm bus opened");
            return true;
        }
        catch (VigemBusNotFoundException)
        {
            if (_status != BridgeStatus.DriverMissing) Logger.Log("ViGEmBus driver not found; retrying every 10 s");
        }
        catch (Exception e)
        {
            if (_status != BridgeStatus.DriverMissing) Logger.Log($"ViGEm client error: {e.Message}");
        }
        return false;
    }

    private void RunSession(HidBridgeDevice device)
    {
        Logger.Log($"Phone found: {device.Path}");
        VirtualXboxPad? pad = null;
        ManualResetEvent? heartbeatStop = null;
        Thread? heartbeat = null;

        try
        {
            pad = new VirtualXboxPad(_client!);
            pad.Connect();
            Logger.Log("Virtual Xbox 360 pad connected");
            SetStatus(BridgeStatus.Connected);

            heartbeatStop = new ManualResetEvent(false);
            var hbStop = heartbeatStop;
            heartbeat = new Thread(() => HeartbeatLoop(device, hbStop)) { IsBackground = true, Name = "BridgeHeartbeat" };
            heartbeat.Start();

            var activePad = pad;
            device.ReadLoop(report =>
            {
                if (PadReport.TryParse(report, out var parsed))
                    activePad.Submit(XboxMapper.Map(parsed));
            }, _stop);
        }
        catch (Exception e)
        {
            Logger.Log($"Phone lost: {e.Message}");
        }
        finally
        {
            // Pad first, so it never outlives the connection; then stop the heartbeat; then close the handle.
            try { pad?.Dispose(); } catch (Exception e) { Logger.Log($"Pad dispose error: {e.Message}"); }
            if (pad != null) Logger.Log("Virtual Xbox 360 pad disconnected");
            SetStatus(BridgeStatus.Waiting);

            heartbeatStop?.Set();
            heartbeat?.Join(2000);
            heartbeatStop?.Dispose();
            device.Dispose();
        }
    }

    private static void HeartbeatLoop(HidBridgeDevice device, ManualResetEvent stop)
    {
        bool loggedFailure = false;
        do
        {
            bool ok;
            try { ok = device.SendHeartbeat(); }
            catch { ok = false; }

            if (!ok && !loggedFailure)
            {
                loggedFailure = true;
                Logger.Log("Heartbeat write failed (WriteFile and HidD_SetOutputReport); reads still decide the connection");
            }
        }
        while (!stop.WaitOne(HeartbeatMs));
    }
}
