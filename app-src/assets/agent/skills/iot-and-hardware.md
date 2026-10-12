# IoT, embedded and hardware

Use for firmware, embedded Linux, RF, sensors, vehicles, locks, or any target that is a device rather than an app.

## Identify the target
- Model, firmware version, chipset/SoC, radio stack (Wi-Fi/BLE/Zigbee/Sub-GHz/LoRa/NFC), boot chain, and cloud handoff URL. The cloud handoff is usually the cheapest way in and the easiest to prove.
- Physical access options: debug pads (UART/JTAG/SWD), test points, USB/OTG, SD card, and factory-reset combinations.

## Ladder
1. Network/cloud plane: mobile app API, MQTT topics, WebSocket, provisioning endpoints, and device certificates. Replay and impersonation usually live here.
2. Filesystem: firmware download from the vendor, `binwalk` to unpack, squashfs/UBIFS mounting, credential and key search, shadow files, private keys.
3. On-device shell: UART console at a plausible baud set (115200 first), bootloader prompt (uboot/CFE), recovery modes, telnet/SSH with vendor defaults.
4. Flash/read: eMMC/SPI/NAND read-out with a programmer or an in-circuit path; on ESP-class devices, esptool read of the flash image.
5. Radio: BLE advertisement/gatt enumeration, Sub-GHz capture where hardware allows, Zigbee commissioning abuse. Requires the matching radio hardware - a missing radio is a hardware ceiling, not a dead end, so pivot to cloud/network.
6. Physical defeat: lock bypass, keypad/relay/voltage routes, sensor spoof. Prefer the reversible proof (open once, document) over destructive entry.

## Reporting and restraint
- Proven effect plus artefact: firmware hash, console transcript, replayed command, or a photo of the state change.
- Do not brick the only copy: dump before writing, keep the original image, and state the un-brick route.

## Report
- Target + version, route used, artefact, observed effect, restore/un-brick path.
