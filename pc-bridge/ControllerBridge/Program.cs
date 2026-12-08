namespace ControllerBridge;

internal static class Program
{
    [STAThread]
    private static void Main()
    {
        using var mutex = new Mutex(true, @"Local\ControllerBridge.SingleInstance", out bool createdNew);
        if (!createdNew) return;

        ApplicationConfiguration.Initialize();
        Logger.Log("Controller Bridge started");
        try
        {
            Application.Run(new TrayApp());
        }
        catch (Exception e)
        {
            Logger.Log($"Fatal: {e}");
            throw;
        }
        finally
        {
            Logger.Log("Controller Bridge exited");
        }
    }
}
