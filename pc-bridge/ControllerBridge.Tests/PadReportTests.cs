using ControllerBridge;

namespace ControllerBridge.Tests;

public class PadReportTests
{
    // [0x03, LX, LY, RX, RY, L2, R2, hat, b7, b8]
    private static byte[] Centre() => new byte[] { 0x03, 128, 128, 128, 128, 0, 0, 0x0F, 0, 0 };

    private static XboxState Map(byte[] report)
    {
        Assert.True(PadReport.TryParse(report, out var r));
        return XboxMapper.Map(r);
    }

    [Fact]
    public void Centre_report_is_neutral()
    {
        var s = Map(Centre());
        Assert.Equal(0, s.LeftThumbX);
        Assert.Equal(0, s.LeftThumbY);
        Assert.Equal(0, s.RightThumbX);
        Assert.Equal(0, s.RightThumbY);
        Assert.Equal(0, s.LeftTrigger);
        Assert.Equal(0, s.RightTrigger);
        Assert.Equal(XboxButtons.None, s.Buttons);
    }

    [Fact]
    public void X_extremes()
    {
        var r = Centre(); r[1] = 0; r[3] = 0;
        var s = Map(r);
        Assert.Equal(short.MinValue, s.LeftThumbX);
        Assert.Equal(short.MinValue, s.RightThumbX);

        r[1] = 255; r[3] = 255;
        s = Map(r);
        Assert.Equal(short.MaxValue, s.LeftThumbX);
        Assert.Equal(short.MaxValue, s.RightThumbX);
    }

    [Fact]
    public void Y_is_inverted()
    {
        var r = Centre(); r[2] = 0; r[4] = 0; // up
        var s = Map(r);
        Assert.Equal(short.MaxValue, s.LeftThumbY);
        Assert.Equal(short.MaxValue, s.RightThumbY);

        r[2] = 255; r[4] = 255; // down
        s = Map(r);
        Assert.Equal(short.MinValue, s.LeftThumbY);
        Assert.Equal(short.MinValue, s.RightThumbY);
    }

    [Theory]
    [InlineData(0, XboxButtons.DpadUp)]
    [InlineData(1, XboxButtons.DpadUp | XboxButtons.DpadRight)]
    [InlineData(2, XboxButtons.DpadRight)]
    [InlineData(3, XboxButtons.DpadDown | XboxButtons.DpadRight)]
    [InlineData(4, XboxButtons.DpadDown)]
    [InlineData(5, XboxButtons.DpadDown | XboxButtons.DpadLeft)]
    [InlineData(6, XboxButtons.DpadLeft)]
    [InlineData(7, XboxButtons.DpadUp | XboxButtons.DpadLeft)]
    [InlineData(0xF, XboxButtons.None)]
    [InlineData(8, XboxButtons.None)]
    [InlineData(0xE, XboxButtons.None)]
    public void Hat_maps_to_dpad(int hat, XboxButtons expected)
    {
        var r = Centre(); r[7] = (byte)hat;
        Assert.Equal(expected, Map(r).Buttons);
    }

    [Fact]
    public void Hat_ignores_high_nibble()
    {
        var r = Centre(); r[7] = 0xF2;
        Assert.Equal(XboxButtons.DpadRight, Map(r).Buttons);
    }

    [Theory]
    [InlineData(0, XboxButtons.A)]
    [InlineData(1, XboxButtons.B)]
    [InlineData(2, XboxButtons.None)]
    [InlineData(3, XboxButtons.X)]
    [InlineData(4, XboxButtons.Y)]
    [InlineData(5, XboxButtons.None)]
    [InlineData(6, XboxButtons.LeftShoulder)]
    [InlineData(7, XboxButtons.RightShoulder)]
    public void Byte7_bits(int bit, XboxButtons expected)
    {
        var r = Centre(); r[8] = (byte)(1 << bit);
        var s = Map(r);
        Assert.Equal(expected, s.Buttons);
        Assert.Equal(0, s.LeftTrigger);
        Assert.Equal(0, s.RightTrigger);
    }

    [Theory]
    [InlineData(2, XboxButtons.Back)]
    [InlineData(3, XboxButtons.Start)]
    [InlineData(4, XboxButtons.Guide)]
    [InlineData(5, XboxButtons.LeftThumb)]
    [InlineData(6, XboxButtons.RightThumb)]
    [InlineData(7, XboxButtons.None)]
    public void Byte8_bits(int bit, XboxButtons expected)
    {
        var r = Centre(); r[9] = (byte)(1 << bit);
        var s = Map(r);
        Assert.Equal(expected, s.Buttons);
        Assert.Equal(0, s.LeftTrigger);
        Assert.Equal(0, s.RightTrigger);
    }

    [Fact]
    public void Analog_triggers_pass_through()
    {
        var r = Centre(); r[5] = 77; r[6] = 200;
        var s = Map(r);
        Assert.Equal(77, s.LeftTrigger);
        Assert.Equal(200, s.RightTrigger);
        Assert.Equal(XboxButtons.None, s.Buttons);
    }

    [Fact]
    public void Digital_trigger_bits_force_full_when_analog_is_zero()
    {
        var r = Centre(); r[9] = 0b01;
        var s = Map(r);
        Assert.Equal(255, s.LeftTrigger);
        Assert.Equal(0, s.RightTrigger);

        r[9] = 0b10;
        s = Map(r);
        Assert.Equal(0, s.LeftTrigger);
        Assert.Equal(255, s.RightTrigger);
    }

    [Fact]
    public void Digital_trigger_bit_keeps_at_least_255()
    {
        var r = Centre(); r[5] = 100; r[9] = 0b01;
        Assert.Equal(255, Map(r).LeftTrigger);
    }

    [Fact]
    public void Wrong_id_is_rejected()
    {
        var r = Centre(); r[0] = 0x01;
        Assert.False(PadReport.TryParse(r, out _));
    }

    [Theory]
    [InlineData(0)]
    [InlineData(9)]
    [InlineData(11)]
    public void Wrong_length_is_rejected(int length)
    {
        var r = new byte[length];
        if (length > 0) r[0] = 0x03;
        Assert.False(PadReport.TryParse(r, out _));
    }
}
