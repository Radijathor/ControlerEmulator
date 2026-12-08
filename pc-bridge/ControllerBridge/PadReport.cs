namespace ControllerBridge;

/// <summary>Xbox 360 buttons plus d-pad directions, as our own flags (no ViGEm types).</summary>
[Flags]
public enum XboxButtons
{
    None = 0,
    DpadUp = 1 << 0,
    DpadDown = 1 << 1,
    DpadLeft = 1 << 2,
    DpadRight = 1 << 3,
    A = 1 << 4,
    B = 1 << 5,
    X = 1 << 6,
    Y = 1 << 7,
    LeftShoulder = 1 << 8,
    RightShoulder = 1 << 9,
    Back = 1 << 10,
    Start = 1 << 11,
    Guide = 1 << 12,
    LeftThumb = 1 << 13,
    RightThumb = 1 << 14,
}

/// <summary>Plain Xbox 360 pad state.</summary>
public sealed record XboxState(
    short LeftThumbX,
    short LeftThumbY,
    short RightThumbX,
    short RightThumbY,
    byte LeftTrigger,
    byte RightTrigger,
    XboxButtons Buttons);

/// <summary>
/// The phone's report 3 as it arrives on Windows: 10 bytes, [0x03, b0..b8].
/// See docs/superpowers/specs/2026-11-30-pc-bridge-design.md.
/// </summary>
public readonly record struct PadReport(
    byte LeftX, byte LeftY, byte RightX, byte RightY,
    byte L2Analog, byte R2Analog,
    byte Hat, byte Buttons1, byte Buttons2)
{
    public const byte ReportId = 0x03;
    public const int ReportLength = 10;

    public static bool TryParse(ReadOnlySpan<byte> report, out PadReport result)
    {
        result = default;
        if (report.Length != ReportLength || report[0] != ReportId) return false;
        result = new PadReport(
            report[1], report[2], report[3], report[4],
            report[5], report[6],
            (byte)(report[7] & 0x0F), report[8], report[9]);
        return true;
    }
}

public static class XboxMapper
{
    public static XboxState Map(PadReport r)
    {
        var buttons = XboxButtons.None;

        switch (r.Hat)
        {
            case 0: buttons |= XboxButtons.DpadUp; break;
            case 1: buttons |= XboxButtons.DpadUp | XboxButtons.DpadRight; break;
            case 2: buttons |= XboxButtons.DpadRight; break;
            case 3: buttons |= XboxButtons.DpadDown | XboxButtons.DpadRight; break;
            case 4: buttons |= XboxButtons.DpadDown; break;
            case 5: buttons |= XboxButtons.DpadDown | XboxButtons.DpadLeft; break;
            case 6: buttons |= XboxButtons.DpadLeft; break;
            case 7: buttons |= XboxButtons.DpadUp | XboxButtons.DpadLeft; break;
        }

        // b7: bit 0 A, 1 B, (2 unused), 3 X, 4 Y, (5 unused), 6 L1, 7 R1
        if ((r.Buttons1 & 0x01) != 0) buttons |= XboxButtons.A;
        if ((r.Buttons1 & 0x02) != 0) buttons |= XboxButtons.B;
        if ((r.Buttons1 & 0x08) != 0) buttons |= XboxButtons.X;
        if ((r.Buttons1 & 0x10) != 0) buttons |= XboxButtons.Y;
        if ((r.Buttons1 & 0x40) != 0) buttons |= XboxButtons.LeftShoulder;
        if ((r.Buttons1 & 0x80) != 0) buttons |= XboxButtons.RightShoulder;

        // b8: bit 0 L2, 1 R2, 2 Select, 3 Start, 4 Home, 5 L3, 6 R3, (7 padding)
        if ((r.Buttons2 & 0x04) != 0) buttons |= XboxButtons.Back;
        if ((r.Buttons2 & 0x08) != 0) buttons |= XboxButtons.Start;
        if ((r.Buttons2 & 0x10) != 0) buttons |= XboxButtons.Guide;
        if ((r.Buttons2 & 0x20) != 0) buttons |= XboxButtons.LeftThumb;
        if ((r.Buttons2 & 0x40) != 0) buttons |= XboxButtons.RightThumb;

        byte lt = (r.Buttons2 & 0x01) != 0 ? (byte)255 : r.L2Analog;
        byte rt = (r.Buttons2 & 0x02) != 0 ? (byte)255 : r.R2Analog;

        return new XboxState(
            Thumb(r.LeftX), ThumbInverted(r.LeftY),
            Thumb(r.RightX), ThumbInverted(r.RightY),
            lt, rt, buttons);
    }

    /// <summary>(v - 128) * 32767 / 127, clamped to the short range.</summary>
    private static short Thumb(byte v) =>
        (short)Math.Clamp((v - 128) * 32767 / 127, short.MinValue, short.MaxValue);

    /// <summary>
    /// Same scale with the sign flipped (HID down-positive to XInput up-positive).
    /// Computed from (128 - v) so that centre stays exactly 0 and the full-down
    /// end (255) reaches -32768 as the design tests require; the up end clamps to 32767.
    /// </summary>
    private static short ThumbInverted(byte v)
    {
        int d = 128 - v;
        int scaled = d >= 0 ? d * 32767 / 127 : d * 32768 / 127;
        return (short)Math.Clamp(scaled, short.MinValue, short.MaxValue);
    }
}
