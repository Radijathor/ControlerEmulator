# Spike result: the phone as a Bluetooth LE Xbox Wireless Controller

**Date:** 2026-11-30
**Verdict: works.** Windows loads its own built-in Xbox driver (`xinputhid`)
for the phone. No bridge, no ViGEm, no Steam, nothing installed on the PC.

Spike code (throwaway, debug builds only):
`app/src/debug/java/com/controleremulator/spike/BleXboxSpikeActivity.kt`.

## Why it can work

Over classic Bluetooth, which the app's main transport uses, the vendor and
product IDs come from the phone's Bluetooth stack, which an app cannot change.
Over Bluetooth LE (HID over GATT), the IDs come from the PnP ID characteristic
in the Device Information Service, and that is served by whoever runs the GATT
server: the app. Windows' `xinputhid.inf` binds
`BTHLEDevice\{00001812-...}_Dev_VID&02045e_PID&0b13` (and 0B20–0B27).

## What the spike did

A `BluetoothGattServer` hosting three services:

- **Device Information (0x180A):** PnP ID `02 5E 04 13 0B 01 05` (USB-IF
  source, VID 045E, PID 0B13, version 0x0501), manufacturer "Microsoft".
- **Battery (0x180F).**
- **HID (0x1812):** HID Information, Report Map = the Xbox Series controller's
  283-byte descriptor (from xpadneo `docs/descriptors/xbxs.md`), Protocol Mode,
  Control Point, input Report 1 (16 bytes, notify) and output Report 3
  (8 bytes, rumble). Encrypted permissions force bonding.

The phone advertised the HID service UUID, with the name in the scan response,
and played a test pattern: left stick sweeping ±30000, A toggling each second.

## Observed (Galaxy S23, Android 17 → Windows 11)

1. **Android allowed it.** `onServiceAdded` returned success for 0x180A,
   0x180F and 0x1812 from an ordinary app. Advertising started. No second
   Device Information Service from the system got in the way: Windows read
   ours.
2. **Windows did not list it while the classic pairing existed.** The phone
   advertises from a random address, which Windows ties to the already-paired
   "Galaxy S23". After the user removed that pairing and added the device
   again, Windows paired over LE (the user noticed a different icon).
3. **Windows bound xinputhid:**
   `Bluetooth LE XINPUT compatible input device`, `xinputhid.inf`,
   `BTHLEDEVICE\{00001812-...}_DEV_VID&02045E_PID&0B13_REV&0501_...`. Its HID
   child `HID-compliant game controller` carries `&IG_00`, Windows' XInput mark.
4. Windows read the PnP ID and manufacturer, enabled input notifications
   (1,000+ sent), and periodically writes the 8-byte rumble output report.
5. **XInput read the pattern exactly:** left X −30000 … 30000, left Y centred,
   A held in 79 of 156 samples, no other buttons.

## Costs and open questions for a real build

- **Pairing:** a host that already pairs the phone over classic Bluetooth
  won't list it as a new LE device. The classic pairing has to be removed, or
  the app has to use only one transport per host.
- **Identity:** it presents the phone as a Microsoft product. Fine for
  personal use. Not for distributing the app in a store under that identity.
- **Rumble arrives for free:** output report 3 could drive the phone's
  vibrator.
- **Untested:** Android hosts (which also support Xbox BLE controllers),
  iOS/iPadOS (which support the Xbox Series controller and might accept this),
  latency compared with classic, behaviour across reconnects and sleep, and
  older Windows builds that predate the 0B13 entry.
