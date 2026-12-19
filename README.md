# Modcron Bluetooth Linux nodes

Bluetooth Low Energy for [Modcron](https://github.com/modcron) on any Linux host with BlueZ: a Raspberry Pi, a mini PC with a USB dongle, an x86 server with a radio. The container talks to the **host's** BlueZ (`bluetoothd`) over the host's system D-Bus, so it needs no privileges, no host network, no devices and no capabilities.

**Status: beta.** BLE In and the shared discovery are tested on a Raspberry Pi 5 (BlueZ 5.82, its onboard radio): adverts, a bluetoothd restart, rfkill block and unblock, and ten minutes under load at a 128 MB heap. BLE Presence and BLE Decode are so far tested only against a stand-in D-Bus daemon and bluetoothd: BTHome decoding against the examples published at bthome.io, Victron decoding against adverts captured from real devices (published with an open-source project's tests), and the address resolver against the Bluetooth specification's sample, not yet against phones or sensors of our own.

Contains dbus-java (MIT) and SLF4J (MIT), shaded and relocated. See [NOTICE](NOTICE).

| Node | What it does |
|---|---|
| **Bluetooth adapter** (service) | The host's adapter (`hci0` by default) and where the host's D-Bus is. Nodes using one adapter share one discovery. |
| **BLE In** (trigger) | One message per advert: address, name, RSSI, manufacturer data, service data. Filters by address, company id, service UUID and signal strength. By default at most one message per device every 10 s unless its data changes, and at most 20 a second in all. |
| **BLE Presence** (trigger) | One message when a tracked phone or beacon arrives and one when it leaves. Smoothed RSSI, two thresholds, "away after N minutes not seen". |
| **BLE Decode** (processing) | Turns sensor adverts into readings: BTHome v2 (plain and encrypted) and Victron Instant Readout. Adverts it cannot read go to a second output. |

## Host setup (once)

The host runs BlueZ; the container does not (two daemons fighting over one adapter break both). On the host:

1. **Start BlueZ:**
   ```bash
   sudo systemctl enable --now bluetooth
   sudo rfkill unblock bluetooth
   ```
   Where `rfkill` is not installed (Raspberry Pi OS Lite), use `bluetoothctl power on` instead.
   A Raspberry Pi with `dtoverlay=disable-bt` (or `disable-bt-pi5`) in `/boot/firmware/config.txt` has its radio switched off: remove that line and reboot.
2. **Let the container's user talk to BlueZ.** The host's D-Bus knows a container's process only by its user number, and looks it up in the **host's** users. Even where BlueZ's D-Bus policy (`bluetooth.conf` in `/usr/share/dbus-1/system.d/` or `/etc/dbus-1/system.d/`) looks open to every user, a fresh Raspberry Pi OS Lite (Debian 13) refuses the container until the host has such a user, and the plugin says `Cannot reach the host's Bluetooth service`. The Modcron image runs as user 10001, so create a host user with that number in the `bluetooth` group, once:
   ```bash
   sudo useradd -r -u 10001 -g bluetooth -M -s /usr/sbin/nologin modcron-bt
   ```
   Then restart Modcron.
   - **Rootless Docker, rootless Podman, or `userns-remap`:** the host sees the container's user under another number (your sub-uid range's start plus 10001). Create the host user with that number instead.
   - Running the container as root also works, but do not.
3. Note your BlueZ version for bug reports: `bluetoothctl --version`.

## Compose

Add to the Modcron service:

```yaml
    volumes:
      - /run/dbus:/run/dbus:ro
    environment:
      DBUS_SYSTEM_BUS_ADDRESS: "unix:path=/run/dbus/system_bus_socket"
```

Mount the **folder**, not the socket file: a mounted file keeps pointing at the old socket after the host's D-Bus restarts, and the plugin could never reconnect. No `user:`, `group_add`, `devices`, `cap_add`, `privileged` or `network_mode` is needed. Recreate the container after changing this (`docker compose up -d --force-recreate`).

## When it does not work

The node raises an alarm saying what is wrong and how to mend it; the discovery keeps retrying (1 s, doubling to a minute) and the alarm clears once it runs.

| The alarm says | What to do |
|---|---|
| The D-Bus socket … is not there | The compose lines above are missing, or the address is wrong. |
| Cannot reach the host's Bluetooth service … closed the connection | Step 2: the host user with uid 10001 in the `bluetooth` group, then restart Modcron. |
| Nothing answers on the D-Bus socket | The host's D-Bus is not running, or only the socket file is mounted and the host's D-Bus restarted: mount the folder, recreate the container. |
| … does not let this container's user (uid …) talk to BlueZ | Step 2 of the host setup: the host user with that number in the `bluetooth` group. |
| BlueZ (bluetoothd) is not running on the host | Step 1. |
| The adapter hci0 is blocked (rfkill) | `sudo rfkill unblock bluetooth`, or `bluetoothctl power on` where rfkill is not installed. |
| The host has no Bluetooth adapter hci0 | The alarm names the adapters there are: pick one in the service. None at all: the radio is off in firmware, or the dongle is unplugged. |

What the plugin does by itself:

- **bluetoothd restarts:** the discovery starts again (it belongs to the client that started it).
- **The host's D-Bus goes away:** reconnects when it is back.
- **The adapter is blocked (rfkill) or switched off:** raises the alarm and, once it is unblocked, switches it on and starts again (within a minute).
- **The discovery stops by itself:** starts it again at once.
- **No advert at all for the watchdog time** (5 minutes by default): the discovery is stopped and started again. Some controllers stall silently.
- **BlueZ forgets unseen devices** after its `TemporaryTimeout` (30 s by default, in `/etc/bluetooth/main.conf`). That's normal, not an error.

Handy on the host: `bluetoothctl`, `busctl tree org.bluez`, `dbus-monitor --system "sender='org.bluez'"`, `btmon`.

## BLE In

The payload:

```json
{
  "address": "A4:C1:38:12:34:56", "addressType": "public", "name": "ATC_123456", "rssi": -67,
  "manufacturerData": { "0x004c": "0215..." },
  "serviceData": { "0000fcd2-0000-1000-8000-00805f9b34fb": "4002c40903bf13" },
  "serviceUuids": [], "adapter": "hci0", "seenAt": "2026-12-09T10:00:00Z"
}
```

Discovery runs with `DuplicateData` on, so a device reports every advert. On a busy street that is a steady flood of valid input. The per-device interval and the cap per second keep it to what you can use; adverts over the cap are dropped and counted in the node log, never queued.

## BLE Presence

- **A phone paired with the host.** Pair it once on the host: `bluetoothctl`, then `scan on`, `pair <address>`, `trust <address>`. Phones change their address every 15 minutes or so, but for a paired phone the kernel resolves it and BlueZ reports the phone under its fixed **identity address**. Track that address (`bluetoothctl devices` lists it).
- **A beacon:** by its address, or an iBeacon by its UUID (and major and minor).
- **A phone paired elsewhere:** give its identity resolving key in a secret (32 hex digits). The key is in `/var/lib/bluetooth/<adapter>/<device>/info` under `[IdentityResolvingKey]` on a host it is paired with. **Do not** mount `/var/lib/bluetooth` into the container: it holds every link key. BlueZ writes the key least significant byte first. *Key byte order: auto* tries both orders, and the node log says which one matched.

The message is `{device, state: "present"|"away", previous, at, lastSeen, rssi, address}`. The last state is kept in node context, so a restart reports only real changes.

## BLE Decode

Wire BLE In into it (a *Service UUID* `fcd2` or *Company id* `0x02e1` filter on BLE In saves work). A reading:

```json
{ "address": "A4:C1:38:12:34:56", "name": "Greenhouse", "decoder": "bthome",
  "values": { "battery": 97, "temperature": 21.37, "humidity": 48.2 },
  "units": { "battery": "%", "temperature": "°C", "humidity": "%" },
  "encrypted": false, "counter": 12, "rssi": -67, "seenAt": "..." }
```

- **BTHome v2** (bthome.io): Shelly BLU devices, Xiaomi thermometers on pvvx or ATC firmware, and more. For an encrypted device, give its bind key in a secret. An encrypted advert whose counter is lower than the last one is refused as a replay.
- **Victron Instant Readout:** solar chargers, battery monitors, inverters, DC/DC converters, AC chargers, Smart BatteryProtect, DC energy meters, Orion XS. The key is in VictronConnect: *Product info*, *Instant readout details*.

A device with a key whose advert does not decrypt goes to the error output, in words that never contain the key. Other devices' adverts, encrypted ones without a key, and repeats go to `undecoded`, with the reason.

## Building

Needs Java 26 or newer and Maven: `mvn verify`. The tests run against a stand-in D-Bus daemon and bluetoothd on a Unix socket in a temporary folder, so no radio is needed.

## Licence

Apache License 2.0, see [LICENSE](LICENSE) and [NOTICE](NOTICE). Copyright 2026 Luumo Factory Limited.
