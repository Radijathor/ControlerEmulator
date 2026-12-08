# Controller Bridge (PC)

A Windows tray app that turns the phone's private HID channel (usage page
0xFF43, usage 0x01) into a virtual Xbox 360 controller through the ViGEmBus
driver, so XInput-only games see the phone without Steam. Protocol and mapping:
`docs/superpowers/specs/2026-11-30-pc-bridge-design.md`.

The virtual pad exists only while the phone is connected; it is removed as soon
as reads fail. Log: `%LOCALAPPDATA%\ControllerBridge\bridge.log`.

Requires the ViGEmBus driver and the .NET 10 desktop runtime.

## Build and test

    dotnet build pc-bridge/ControllerBridge.sln -c Release
    dotnet test pc-bridge/ControllerBridge.sln -c Release

## Run

    dotnet run --project pc-bridge/ControllerBridge -c Release

or start `ControllerBridge.exe`. It lives in the tray (grey = waiting, green =
phone connected, red = driver missing). Right-click for **Start with Windows**
(off by default) and **Exit**.

## Publish

    dotnet publish pc-bridge/ControllerBridge/ControllerBridge.csproj -c Release -r win-x64 --self-contained false -p:PublishSingleFile=true -o pc-bridge/publish
