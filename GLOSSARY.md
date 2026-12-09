# Glossary

**Adapter** — A Bluetooth radio of the host as BlueZ names it (hci0, hci1). The Bluetooth adapter service names one; never assumed to be the only one.

**Advert** — One advertisement BlueZ reports for a device: address, name, RSSI, manufacturer data (by 16-bit company id), service data (by service UUID). With DuplicateData on, a device gives many a second.
_Avoid_: advertisement packet, beacon frame, scan result

**Away / Present** — A tracked device's presence. Present once its smoothed RSSI reaches the arrive threshold; away once it hasn't been seen (at or above the leave threshold) for the away time. Never away for a weak signal alone. Only changes are reported.

**Decoder** — Turns one kind of advert into a reading; claims adverts by company id or service UUID. The decoder registry asks them in order.

**Discovery** — BlueZ's LE scan on one adapter, started by one D-Bus client: shared by every node on that adapter, kept going (reconnects, bluetoothd restarts, watchdog).
_Avoid_: scan, scanner

**Identity address** — A device's fixed address. BlueZ reports a paired phone under it after the kernel resolves the phone's private addresses.

**Identity resolving key (IRK)** — The 16-byte key that tells whether a resolvable private address belongs to a device.

**Reading** — What a decoder makes of an advert: named values with units.

**Refusal** — Why Bluetooth can't be used now, in words that name the fix; raised as the node's alarm.

**Resolvable private address (RPA)** — A random address whose top two bits are 01, changed every 15 minutes or so, and resolvable with the device's IRK.

**Tracked device** — A phone or beacon BLE Presence watches: by identity address, IRK or iBeacon UUID.

**Undecoded** — An advert no decoder reads (another device, no key, a repeat). Not an error; it goes to BLE Decode's second output.
