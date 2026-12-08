using System.Text;

namespace ControllerBridge;

/// <summary>Tiny file log in %LOCALAPPDATA%\ControllerBridge\bridge.log; overwritten once it passes ~1 MB.</summary>
internal static class Logger
{
    private const long MaxBytes = 1_000_000;
    private static readonly object Gate = new();
    private static readonly string Dir = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ControllerBridge");
    private static readonly string FilePath = Path.Combine(Dir, "bridge.log");

    public static void Log(string message)
    {
        try
        {
            lock (Gate)
            {
                Directory.CreateDirectory(Dir);
                var info = new FileInfo(FilePath);
                var mode = info.Exists && info.Length > MaxBytes ? FileMode.Create : FileMode.Append;
                using var fs = new FileStream(FilePath, mode, FileAccess.Write, FileShare.ReadWrite);
                var line = $"{DateTime.Now:yyyy-MM-dd HH:mm:ss.fff}  {message}{Environment.NewLine}";
                fs.Write(Encoding.UTF8.GetBytes(line));
            }
        }
        catch
        {
            // Logging must never take the app down.
        }
    }
}
