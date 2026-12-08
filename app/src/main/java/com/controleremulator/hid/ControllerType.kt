package com.controleremulator.hid

/**
 * Which kind of controller the phone presents. Only one runs at a time: a host
 * that sees the phone both ways would get two controllers, and Windows will not
 * even list the LE side while a classic pairing with the same phone exists.
 */
enum class ControllerType {
    /**
     * Classic Bluetooth HID: generic gamepad + keyboard + PC bridge channel
     * ([HidDescriptor]). The phone can initiate connections to paired hosts.
     */
    CLASSIC,

    /**
     * Bluetooth LE HID-over-GATT presenting as an Xbox Wireless Controller
     * ([XboxBle]). Windows binds its built-in xinputhid driver, so XInput games
     * see it with nothing installed. Hosts connect to the phone (it advertises);
     * no sticks-as-keys keyboard mode and no bridge, but typing text works
     * (a keyboard collection after the Xbox descriptor, verified with xinputhid).
     */
    XBOX_BLE,
}
