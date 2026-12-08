using Nefarius.ViGEm.Client;
using Nefarius.ViGEm.Client.Targets;
using Nefarius.ViGEm.Client.Targets.Xbox360;

namespace ControllerBridge;

/// <summary>Thin adapter from <see cref="XboxState"/> to a ViGEm virtual Xbox 360 controller.</summary>
internal sealed class VirtualXboxPad : IDisposable
{
    private readonly IXbox360Controller _pad;
    private bool _connected;

    public VirtualXboxPad(ViGEmClient client)
    {
        _pad = client.CreateXbox360Controller();
        _pad.AutoSubmitReport = false;
    }

    public void Connect()
    {
        _pad.Connect();
        _connected = true;
    }

    public void Submit(XboxState s)
    {
        _pad.SetAxisValue(Xbox360Axis.LeftThumbX, s.LeftThumbX);
        _pad.SetAxisValue(Xbox360Axis.LeftThumbY, s.LeftThumbY);
        _pad.SetAxisValue(Xbox360Axis.RightThumbX, s.RightThumbX);
        _pad.SetAxisValue(Xbox360Axis.RightThumbY, s.RightThumbY);
        _pad.SetSliderValue(Xbox360Slider.LeftTrigger, s.LeftTrigger);
        _pad.SetSliderValue(Xbox360Slider.RightTrigger, s.RightTrigger);

        var b = s.Buttons;
        _pad.SetButtonState(Xbox360Button.Up, b.HasFlag(XboxButtons.DpadUp));
        _pad.SetButtonState(Xbox360Button.Down, b.HasFlag(XboxButtons.DpadDown));
        _pad.SetButtonState(Xbox360Button.Left, b.HasFlag(XboxButtons.DpadLeft));
        _pad.SetButtonState(Xbox360Button.Right, b.HasFlag(XboxButtons.DpadRight));
        _pad.SetButtonState(Xbox360Button.A, b.HasFlag(XboxButtons.A));
        _pad.SetButtonState(Xbox360Button.B, b.HasFlag(XboxButtons.B));
        _pad.SetButtonState(Xbox360Button.X, b.HasFlag(XboxButtons.X));
        _pad.SetButtonState(Xbox360Button.Y, b.HasFlag(XboxButtons.Y));
        _pad.SetButtonState(Xbox360Button.LeftShoulder, b.HasFlag(XboxButtons.LeftShoulder));
        _pad.SetButtonState(Xbox360Button.RightShoulder, b.HasFlag(XboxButtons.RightShoulder));
        _pad.SetButtonState(Xbox360Button.Back, b.HasFlag(XboxButtons.Back));
        _pad.SetButtonState(Xbox360Button.Start, b.HasFlag(XboxButtons.Start));
        _pad.SetButtonState(Xbox360Button.Guide, b.HasFlag(XboxButtons.Guide));
        _pad.SetButtonState(Xbox360Button.LeftThumb, b.HasFlag(XboxButtons.LeftThumb));
        _pad.SetButtonState(Xbox360Button.RightThumb, b.HasFlag(XboxButtons.RightThumb));

        _pad.SubmitReport();
    }

    public void Dispose()
    {
        if (_connected)
        {
            _connected = false;
            try { _pad.Disconnect(); } catch (Exception e) { Logger.Log($"Virtual pad disconnect error: {e.Message}"); }
        }
        (_pad as IDisposable)?.Dispose();
    }
}
