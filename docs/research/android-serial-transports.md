# Android serial transports: USB-OTG and Bluetooth SPP

**Status:** research note for wayfinder ticket [#2](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/2). Date: 2026-12-07.
**Scope:** a Kotlin app on stock, unrooted Android (target SDK 34/35) that must hold a 115200 8N1, no-flow-control link to an MS3Pro and poll it at 10–20 Hz — once over USB-OTG, once over a Classic Bluetooth SPP RS-232 puck. Covers library choice, permission flow, read loop, SPP connection, lifecycle and device constraints.
**Method:** Android developer documentation and API reference, the `usb-serial-for-android` README/source/wiki at the pinned release, the Bluetooth SIG SPP definition, the MS3Pro adapter note already in LibreTune, and Android's non-SDK interface restrictions. Forum evidence is labelled.

> **Dependency on ticket #11.** This note does *not* settle whether the MS3Pro's USB port enumerates as CDC-ACM or as an FTDI bridge; [#11](https://github.com/Scotty-Pierce117/Gyatt-O-Dash/issues/11) owns that. Every USB statement below is written to hold for **both** cases, and section 1.3 says exactly what changes if #11 comes back with something else.

---

## Bottom line

1. **One library: `usb-serial-for-android` (`com.github.mik3y:usb-serial-for-android`, v3.12.0, MIT).** It covers FTDI, CDC-ACM, CH34x, CP21xx and PL2303, detects CDC-ACM by interface class (so an unknown MS3Pro VID/PID still works if it is CDC-ACM), and its `SerialInputOutputManager` is a blocking reader, not a poll loop.
2. **USB permission is one dialog per attach unless the user ticks "Use by default for this USB device".** `requestPermission()` grants access only until the device is disconnected. Re-plug during a drive therefore has to be *designed*: persist the "use by default" choice at first connect, and reconnect without a tap on every re-attach.
3. **Read with a blocking reader, write on a timer.** The library's own source warns that `bulkTransfer` with a short timeout loses data at high baud rates (observed up to 200 ms timeouts). Use `read(timeout = 0)` (async `UsbRequest` + `requestWait`) via `SerialInputOutputManager`, buffer at the endpoint packet size, and poll from a separate scheduler.
4. **SPP is `createRfcommSocketToServiceRecord(00001101-0000-1000-8000-00805F9B34FB)`.** `connect()` is blocking with a ~12 s failure timeout, and the framework runs the pairing dialog for you if the puck is unbonded. After a key cycle the bond survives; the socket does not — reconnect to the same MAC.
5. **A connection does not survive backgrounding on its own.** A backgrounded activity is a cached process and "may receive limited or no execution time" from Android 13 on. A `connectedDevice` foreground service is required for anything beyond "the dashboard is on screen".
6. **`FLAG_KEEP_SCREEN_ON` is only about the display.** It applies to an activity window, never a service; it stops applying when the app is backgrounded, and it says nothing about process lifetime.
7. **115200 gives roughly 11.5 kB/s.** If the MS3Pro realtime frame is the 512-byte OCH block, one frame is ~44 ms on the wire, so 10 Hz uses ~45 % of the link and 20 Hz is a hard ceiling rather than a target.

---

## 1. USB library

### 1.1 Current version and licence

| Fact | Value | Source |
|---|---|---|
| Artifact | `com.github.mik3y:usb-serial-for-android` | [README](https://github.com/mik3y/usb-serial-for-android#quick-start) |
| Latest release | **3.12.0**, published 2026-11-10 | [Releases](https://github.com/mik3y/usb-serial-for-android/releases) |
| Licence | MIT | [LICENSE.txt](https://github.com/mik3y/usb-serial-for-android/blob/master/LICENSE.txt) |
| Distribution | JitPack (add `maven("https://jitpack.io")`) | [README](https://github.com/mik3y/usb-serial-for-android#quick-start) |
| Minimum platform | Android USB host, i.e. API 12+; the README calls it "working reliably since Android 4.2" | [README](https://github.com/mik3y/usb-serial-for-android#usb-serial-for-android) |
| Approach | Pure Java drivers over `android.hardware.usb`; "No root access, ADK, or special kernel drivers are required" | [README](https://github.com/mik3y/usb-serial-for-android#usb-serial-for-android) |

3.10.0 added `setReadQueue` specifically "to reduce likelihood of data loss for applications doing permanent `read()` with timeout=0 at high baud rate" — the exact pattern this app needs. 3.9.0 split read and write into separate threads, so `writeAsync` is no longer blocked behind a read. Pin at least **3.10.0**, preferably 3.12.0. ([Releases](https://github.com/mik3y/usb-serial-for-android/releases))

### 1.2 Chip coverage

| Driver class | Chips | MS3Pro relevance |
|---|---|---|
| `FtdiSerialDriver` | FT232R, FT232H, FT2232H, FT4232H, FT230X/FT231X/FT234XD (shared PID), VID `0x0403` | **Case B if #11 finds an FTDI bridge** — supported out of the box. Also exposes `setLatencyTimer()`/`getLatencyTimer()` |
| `CdcAcmSerialDriver` | Any device with a CDC control interface (class `0x02`, subclass `0x02`) plus a CDC data interface | **Case A if #11 finds CDC-ACM** — matched by interface type, not VID/PID |
| `Ch34xSerialDriver` | CH340, CH341A (CH343/CH9102 are CDC-ACM) | Only if the ECU or a USB-serial cable uses one |
| `Cp21xxSerialDriver` | CP2102, CP210x family | Same |
| `ProlificSerialDriver` | PL2303 | Same |
| `GsmModemSerialDriver`, `ChromeCcdSerialDriver` | Unisoc/Fibocom modems, Chrome OS CCD | Not relevant |

Sources: [README "Compatible Devices"](https://github.com/mik3y/usb-serial-for-android#compatible-devices); [`FtdiSerialDriver.getSupportedDevices()`](https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/FtdiSerialDriver.java); [`UsbSerialProber.getDefaultProbeTable()`](https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/UsbSerialProber.java).

The FTDI list literally includes the FT232R and the shared FT231X PID, which is what the ticket asks about; CDC-ACM is generic. `setParameters(115200, 8, STOPBITS_1, PARITY_NONE)` is the call for the MS3Pro frame.

### 1.3 Unknown or unsupported VID/PID

This matters because #11 may come back with an OEM VID/PID that the library has never seen.

- `UsbSerialProber.findAllDrivers()` walks `UsbManager.getDeviceList()` and calls `probeDevice()` on each. `probeDevice()` asks the `ProbeTable`; if no VID/PID entry matches and no driver's static `probe(UsbDevice)` returns true, it returns **`null`** and the device is simply omitted from the list. There is no exception and no log — the symptom is "no serial device found". ([`UsbSerialProber.java`](https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/UsbSerialProber.java), [`ProbeTable.findDriver()`](https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/ProbeTable.java))
- `CdcAcmSerialDriver` registers a **method probe**, not a VID/PID list: `probe()` returns true when the device has at least one interface with class `USB_CLASS_COMM` and subclass `2`, plus a `USB_CLASS_CDC_DATA` interface. Since v3.5.0 the README states CDC/ACM devices are detected by interface types "instead of fixed VID+PID", so custom probers are "typically not required any more for CDC/ACM devices". ([`CdcAcmSerialDriver.probe()`](https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/CdcAcmSerialDriver.java); [README](https://github.com/mik3y/usb-serial-for-android#probing-for-unrecognized-devices))
- For a non-CDC device with an unknown VID/PID, the fix is a custom `ProbeTable` entry, or instantiating the driver class directly: `customTable.addProduct(0x1234, 0x0001, FtdiSerialDriver.class)`. ([README](https://github.com/mik3y/usb-serial-for-android#probing-for-unrecognized-devices))

**Consequence for #11:** if #11 says CDC-ACM, no VID/PID knowledge is needed at all. If it says FTDI, the standard FTDI VID/PIDs are already in the table. Only a third answer (a proprietary bridge, or a CDC device with an unusual descriptor set) forces a custom prober — and that is a one-line fix, not an architecture change.

### 1.4 Read/write semantics that matter

- `open()` does **not** set the line coding; `setParameters()` must be called immediately afterwards. `open()` also does not raise DTR/RTS. For CDC-ACM devices whose firmware waits for DTR, the FAQ says to call `setDTR(true)`; for the MS3Pro this is a "try it if there is no data" step, not a known requirement. ([README](https://github.com/mik3y/usb-serial-for-android#quick-start); [FAQ](https://github.com/mik3y/usb-serial-for-android/wiki/FAQ))
- FTDI reads strip a 2-byte modem-status header per USB packet; the driver handles this, but it means the buffer must be larger than 2 bytes. ([`FtdiSerialDriver.read()`](https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/FtdiSerialDriver.java))
- `write()` is not "data is on the wire"; it returns when the data has been handed to the device, unless the device's send buffer is full. The FAQ says to confirm completion with the application protocol (request/response), which this app already does. ([FAQ](https://github.com/mik3y/usb-serial-for-android/wiki/FAQ))

### 1.5 Alternatives, and why they lose

| Option | Why it loses here |
|---|---|
| [`felHR85/UsbSerial`](https://github.com/felHR85/UsbSerial) | Comparable API and MIT, but the last release is **6.1.0 (2019-07-11)**; its README still asks for maintainers. It predates the read-queue/packet-loss work, and there is no evidence it is exercised against current Android. |
| [`licheedev/Android-SerialPort-API`](https://github.com/licheedev/Android-SerialPort-API) | Apache-2.0, but it opens `/dev/tty*` through the `su` binary. "In order to read/write to a serial port in Android you'll need `su` binary installed on device (this can be done by rooting the device)." That is disqualifying for a normal phone. |
| Raw `android.hardware.usb` (`UsbDeviceConnection` + `UsbRequest`) | Viable, but you then own CDC line-coding control transfers, the four vendor protocols, FTDI packet headers and error disambiguation. That is the library, re-written. |
| Silicon Labs / FTDI vendor Android SDKs | Single-vendor. The app cannot know which bridge the ECU exposes until #11 lands, and a BT-only build still needs none of this. |
| libusb via NDK | Native build, FD hand-off from `UsbManager`, and no Java-side port abstraction. More work for no capability gain. |
| `Android USB Host` + `UsbDeviceConnection.bulkTransfer` only | Same as raw, minus the async plumbing: `bulkTransfer` on a read endpoint is the API most associated with data loss at 115200 (section 3). |

---

## 2. Permission flow

### 2.1 `requestPermission` and the `PendingIntent`

`UsbManager.requestPermission(device, pendingIntent)` "Requests temporary permission for the given package to access the device. This may result in a system dialog being displayed … **If successful, this grants the caller permission to access the device only until the device is disconnected.**" The result arrives on the `PendingIntent` with `EXTRA_DEVICE` and `EXTRA_PERMISSION_GRANTED`. ([`UsbManager` reference](https://developer.android.com/reference/android/hardware/usb/UsbManager#requestPermission(android.hardware.usb.UsbDevice,%20android.app.PendingIntent)))

Shape (from the official guide):

```kotlin
val pi = PendingIntent.getBroadcast(
    context, 0, Intent(ACTION_USB_PERMISSION), PendingIntent.FLAG_IMMUTABLE
)
context.registerReceiver(receiver, IntentFilter(ACTION_USB_PERMISSION), Context.RECEIVER_NOT_EXPORTED)
usbManager.requestPermission(device, pi)
```

The guide uses `FLAG_IMMUTABLE`; on Android 12+ a `PendingIntent` must declare mutability anyway. ([USB host guide](https://developer.android.com/develop/connectivity/usb/host))

**Android 14 detail:** a context-registered receiver for a *non-system* broadcast must pass `RECEIVER_EXPORTED` or `RECEIVER_NOT_EXPORTED`; the USB permission action is an app-defined action, so it needs `RECEIVER_NOT_EXPORTED`. Receivers registered only for system broadcasts are the exception and must *not* pass a flag. ([Android 14 behaviour changes](https://developer.android.com/about/versions/14/behavior-changes-14#runtime-receivers-exported))

### 2.2 Attach and detach are different mechanisms

This is the part that trips people up:

| Intent | Documented type | Can a manifest receiver get it? |
|---|---|---|
| `android.hardware.usb.action.USB_DEVICE_ATTACHED` | "**Activity intent** sent when user attaches a USB device" | No — it is an activity intent. It is delivered through an `<intent-filter>` on an activity plus a `device_filter.xml` `meta-data` pair |
| `android.hardware.usb.action.USB_DEVICE_DETACHED` | "**Broadcast Action**: A broadcast for USB device detached event" | It is a broadcast, but the guide recommends registering it in code so it is only handled while the app is running |

Source: [`UsbManager` constants](https://developer.android.com/reference/android/hardware/usb/UsbManager#constants); [USB host guide](https://developer.android.com/develop/connectivity/usb/host#discover-a-device).

So the reconnect mechanism cannot be "a manifest receiver starts my service on attach". The realistic options are:

1. `<intent-filter>` on the activity + `device_filter.xml`: on attach the system shows the connection dialog and, if the user accepts (or has ticked "Always open …"), starts the activity with `EXTRA_DEVICE`; the app then already has permission for that attachment. ([USB host guide](https://developer.android.com/develop/connectivity/usb/host#use-an-intent-filter))
2. Enumerate with `UsbManager.getDeviceList()` when the app is in the foreground (on resume, on a 1 s timer while waiting, and after a detach) and ask for permission if needed. ([USB host guide](https://developer.android.com/develop/connectivity/usb/host#enumerate-devices))

Option 1 is convenient but it is a user-visible launch, not a silent service start — the activity it opens can then start the foreground service, but only because it is visible. Option 2 is deterministic and testable. Do both: the filter gives a nice plug-in experience, while the enumerator makes the state machine recover from anything the filter missed.

### 2.3 Re-plug during a drive, without taps

The "temporary" grant ends at disconnect, so a naive `requestPermission()` on every attach produces a dialog after every key cycle. The escape hatch is the system's persist toggle:

- With a `device_filter.xml` entry containing `vendor-id`/`product-id`, the attach dialog has **"Always open {app} when {device} is attached"**, and the permission dialog has **"Use by default for this USB device"**. When ticked, "the permission is retained over USB device re-attach, also after Android reboot". ([FAQ: How to persist USB permission?](https://github.com/mik3y/usb-serial-for-android/wiki/FAQ#how-to-persist-usb-permission))
- The same FAQ documents the remaining hole: if the device stays attached *across* a reboot, the persisted grant is only loaded when a device is attached (Google issue 77658221, "Won't Fix"). Adding `android:directBootAware="true"` improves it on some devices, and some devices do not enumerate a device that was connected during boot at all. For this app the plug is usually re-made every drive, which is the good case.

**Design rule:** treat "permission granted with `use by default`" as part of first-run setup, not as a runtime detail. Ask once while the user is watching, explain that it removes the prompt on every start, and never present the same dialog twice per drive. If the user declines the default, the app still works but shows a "grant USB access" button on the next attach.

Note the Android 14+ background-activity-launch rules: a USB attach does not appear in the documented BAL exemptions, and a `PendingIntent` sender must opt in to grant launch privileges. Do not design around an activity being launched while the phone is backgrounded. ([Background activity launches](https://developer.android.com/guide/components/activities/background-starts))

### 2.4 `device_filter.xml`

```xml
<resources>
    <usb-device vendor-id="1027" product-id="24577" /> <!-- 0x0403/0x6001, example only -->
</resources>
```

Vendor/product IDs are decimal in the resource file. If #11 settles one VID/PID, list it; if the ECU can appear as CDC-ACM with several IDs, add a second `<usb-device>` for each known pair. A filter with no attributes matches every USB device and is explicitly discouraged by the guide. ([USB host guide](https://developer.android.com/develop/connectivity/usb/host#manifest-example))

---

## 3. Read loop

### 3.1 `bulkTransfer` semantics

`UsbDeviceConnection.bulkTransfer(endpoint, buffer, offset, length, timeout)`:

- Direction comes from the endpoint.
- `timeout` is **milliseconds; `0` is infinite**.
- Return is "length of data transferred (or zero) for success, or **negative value for failure**".
- Before Android 9 (API 28), `length > 16384` is truncated to 16384; from API 28 any length is valid.

([`UsbDeviceConnection` reference](https://developer.android.com/reference/android/hardware/usb/UsbDeviceConnection#bulkTransfer(android.hardware.usb.UsbEndpoint,%20byte%5B%5D,%20int,%20int,%20int)))

Two Android-specific weaknesses follow from that contract:

1. **A negative result is ambiguous.** Timeout, disconnect and "buffer too small" all look the same. The library's own comment: "`nread == -1` can be: timeout, connection lost, buffer too small, ???". The library probes liveness with a `GET_STATUS` control transfer before deciding the link is dead. ([`CommonUsbSerialPort.read()`](https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/CommonUsbSerialPort.java))
2. **A short timeout loses data at 115200.** The same source carries: "bulkTransfer will cause data loss with short timeout + high baud rates + continuous transfer … data loss / crashes were observed with timeout up to 200 msec". That is why `read(timeout != 0)` is documented as unsuitable for a permanently streaming reader, and why the library's async path (`read(timeout = 0)`) exists.

### 3.2 The two library read paths

| Path | Implementation | Use |
|---|---|---|
| `read(buf, len, timeout != 0)` | Synchronous `bulkTransfer` on the caller's thread, plus a `GET_STATUS` liveness probe; may lose data on continuous high-rate traffic | Request/response exchanges where you can afford to block the calling thread |
| `read(buf, len, timeout = 0)` | Queues a `UsbRequest` on the endpoint and blocks in `requestWait()` until a packet arrives; optional `setReadQueue(n)` pre-posts *n* more requests so the kernel can fill the next buffer while the app parses the current one | A permanent reader thread — the recommended shape here |

`SerialInputOutputManager` wraps the second path: one read thread, one write thread, read buffer allocated to `getReadEndpoint().getMaxPacketSize()` by default, thread priority `THREAD_PRIORITY_URGENT_AUDIO`. `onNewData(byte[])` is called on the read thread, so the listener must hand bytes to the parser and return — no UI work, no decoding on that thread. ([`SerialInputOutputManager.java`](https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/util/SerialInputOutputManager.java))

### 3.3 Buffer sizing

The FAQ is explicit: use `port.getReadEndpoint().getMaxPacketSize()` — "USB data transfers have a fixed packet size which is 64 for most devices … A smaller buffer is ok, as long as the received messages fits into the buffer. If it doesn't fit into the buffer, `read` returns an empty result … this cannot be distinguished from timeout or real communication errors. A larger buffer size can make your app lagging. In particular FTDI devices tend to queue data until the buffer is completely filled on continuous transfer at higher baud rates." ([FAQ: How to size the read buffer?](https://github.com/mik3y/usb-serial-for-android/wiki/FAQ#how-to-size-the-read-buffer))

So: one packet (64 bytes full-speed, 512 high-speed) as the transfer buffer, with `setReadQueue(3 … 8)` to absorb scheduler jitter, and an application-side ring buffer of a few kilobytes for the frame parser. Do **not** size the transfer buffer to the 512-byte MS3 frame; that is exactly the "larger buffer makes the app lag / waits for a full buffer" case.

### 3.4 Polling at 10–20 Hz without busy-spinning

The read side never polls. `requestWait()` parks the thread on a kernel wait until bytes arrive, so an idle link costs nothing; that is what "blocking" buys over a `while (true) { bulkTransfer(…, 1) }` loop.

The write side is a timer:

```text
scheduler (coroutine, 100 ms period at 10 Hz)
  ├─ if transport.state == Streaming and now - lastRequest > period
  │     transport.write(pollRequest)          // 1–2 bytes for MS3 'A' / OCH read
  └─ watchdog: if now - lastByteAt > 1500 ms → supervisor.onSilence()
```

Two cautions:

- Do not write the next poll before the previous response has arrived, or responses and requests interleave. The MS3 exchange is request/response, so gate the timer on "response complete" as well as on the period.
- `SerialInputOutputManager.writeAsync()` hands the write to its own thread; `port.write()` blocks until the device accepts the bytes. Either is fine for 2 bytes at 10 Hz; don't call a blocking write on the main thread.

### 3.5 Latency at 115200

| Quantity | Value | Derivation |
|---|---|---|
| Link capacity | 11 520 bytes/s | 115200 baud ÷ 10 bits per 8N1 byte |
| 512-byte frame on the wire | ≈ 44 ms | 512 × 10 / 115200 |
| 10 Hz poll period | 100 ms | ~45 % duty cycle at 512 bytes/frame |
| 20 Hz poll period | 50 ms | ~90 % duty cycle at 512 bytes/frame — the practical ceiling |

The frame size is #11's output; LibreTune's INI audit records `ochBlockSize = 512`, which is why the 512-byte row is the planning case. If #11 shows a smaller realtime frame, 20 Hz gets comfortable. Either way the *bandwidth* is not the problem at 10 Hz.

The Android-specific latency risks are scheduling, not the UART:

- The reader thread can be descheduled or hit a GC pause; the FAQ notes Android "is not a real time OS" and that data loss "typically starts with higher baud rates like 115k2 baud". It recommends the high thread priority (already the `SerialInputOutputManager` default), offloading `onNewData`, batching, and `setReadQueue`. ([FAQ](https://github.com/mik3y/usb-serial-for-android/wiki/FAQ#i-observed-read-data-loss-with-continuous-transfer-at-high-baud-rates))
- FTDI bridges buffer until a latency timeout; the default is 16 ms, which can add up to 16 ms to every response. The library exposes `setLatencyTimer()` for FTDI only. 16 ms is tolerable at 10 Hz (16 % of the period) and noticeable at 20 Hz; set 1–2 ms if #11 lands on FTDI. ([`FtdiSerialDriver`](https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/FtdiSerialDriver.java); FTDI AN232B-04 *Data Latency Flow* is the vendor reference, cited through the [FAQ](https://github.com/mik3y/usb-serial-for-android/wiki/FAQ#how-to-size-the-read-buffer))
- USB full-speed bulk transfers are scheduled per 1 ms frame, so a small response still arrives within a few milliseconds. Not a concern at these rates.

---

## 4. Bluetooth SPP

### 4.1 The socket

RFCOMM "is also known as the Serial Port Profile (SPP)". For a client connection:

```kotlin
val SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
val socket = device.createRfcommSocketToServiceRecord(SPP)
socket.connect()                       // blocking, ~12 s to failure
val input = socket.getInputStream()    // dedicated reader thread
val output = socket.getOutputStream()
```

- `createRfcommSocketToServiceRecord(UUID)` creates a **secure** socket; `connect()` "will also perform an SDP lookup of the given uuid to determine which channel to connect to". The API reference itself gives the hint: "If you are connecting to a Bluetooth serial board then try using the well-known SPP UUID `00001101-0000-1000-8000-00805F9B34FB`." ([`BluetoothDevice` reference](https://developer.android.com/reference/android/bluetooth/BluetoothDevice#createRfcommSocketToServiceRecord(java.util.UUID)))
- `connect()` "will block until a connection is made or the connection fails"; the guide puts the failure timeout at "about 12 seconds". `close()` from another thread aborts it, and `BluetoothSocket` is thread-safe. ([`BluetoothSocket.connect()`](https://developer.android.com/reference/android/bluetooth/BluetoothSocket#connect()); [Connect devices guide](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices))
- `read()` on the socket's `InputStream` blocks until data arrives; use a dedicated thread, exactly like the USB reader. ([Transfer data guide](https://developer.android.com/develop/connectivity/bluetooth/transfer-data))

### 4.2 Pairing

The framework handles it: "If the two devices have not been previously paired, then the Android framework automatically shows a pairing request notification or dialog to the user during the connection procedure … Your RFCOMM connection attempt gets blocked until the user has successfully paired the two devices." The app does not need to gate on `BOND_BONDED` before `connect()`; it only needs to not treat the pause as a failure. ([Connect devices guide](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices))

`createBond()` is the explicit alternative: asynchronous, result via `ACTION_BOND_STATE_CHANGED`. For a dashboard, prefer letting the first `connect()` drive pairing, and use `createBond()` only behind a "pair adapter" settings action. ([`BluetoothDevice.createBond()`](https://developer.android.com/reference/android/bluetooth/BluetoothDevice#createBond()))

### 4.3 `BLUETOOTH_CONNECT` on Android 12+

For target SDK 31+:

```xml
<uses-permission android:name="android.permission.BLUETOOTH" android:maxSdkVersion="30" />
<uses-permission android:name="android.permission.BLUETOOTH_ADMIN" android:maxSdkVersion="30" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
```

`BLUETOOTH_CONNECT` is a **runtime** permission: request it before calling `connect()`, `getBondedDevices()`, `getName()`/`getAlias()` or reading `ACTION_ACL_*`. The system shows it as the "Nearby devices" prompt. `BLUETOOTH_SCAN` is only needed to *find* new devices; a design that picks from already-bonded adapters needs only `BLUETOOTH_CONNECT`, and can skip `ACCESS_FINE_LOCATION` and `neverForLocation` entirely. ([Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions))

Android 14 additionally *enforces* `BLUETOOTH_CONNECT` on `BluetoothAdapter.getProfileConnectionState()`, which had not been enforced before — a reason to declare it unconditionally rather than only where the docs historically mentioned it. ([Android 14 behaviour changes](https://developer.android.com/about/versions/14/behavior-changes-14#bluetooth-connect-enforcement))

### 4.4 `createInsecureRfcommSocketToServiceRecord` pitfalls

- It is **not** "skip SDP". Both create methods are documented as "using SDP lookup of uuid", and the lookup happens inside `connect()`, not in the factory method. The only difference is authentication: the insecure variant produces "a communication channel [that] will not have an authenticated link key i.e. it will be subject to person-in-the-middle attacks". ([`BluetoothDevice` reference](https://developer.android.com/reference/android/bluetooth/BluetoothDevice#createInsecureRfcommSocketToServiceRecord(java.util.UUID)))
- Therefore the classic "SDP fails, so use the hidden channel-1 socket" workaround is **not** a supported API. The secure and insecure public constructors both need a working SDP record; the well-known SPP record is what the puck advertises, so a compliant RS-232 SPP adapter should be found. If SDP genuinely fails, the adapter is not advertising SPP — fix the adapter, don't reach for a hidden API.
- The historical workaround calls `BluetoothDevice.createRfcommSocket(int)` or `createInsecureRfcommSocket(int)`. Both are **non-SDK interfaces on the `unsupported` list**: the Android 15 `hiddenapi-flags.csv` marks them `unsupported`, while the UUID-based methods are `public-api,sdk`. "Unsupported" means they still resolve today (reflection succeeds), but they "are subject to change without notice" and "expect these interfaces to be conditionally blocked in future Android versions". The channel-1 hack is therefore a latent breakage, not a supported fallback. ([Non-SDK interface restrictions](https://developer.android.com/guide/app-compatibility/restrictions-non-sdk-interfaces); [`hiddenapi-flags.csv`, Android 15](https://dl.google.com/developers/android/vic/non-sdk/hiddenapi-flags.csv))
- Use `createRfcommSocketToServiceRecord` (secure). It matches the SPP record the adapter publishes, and the MS3Pro protocol has no secrecy requirement that justifies an unauthenticated link.

### 4.5 Reconnect after a key cycle

What happens: the phone stays up, the ECU and the puck lose power. The ACL drops, the `InputStream` throws or returns -1, and `socket.isConnected()` becomes false. The **bond survives** (it is stored on the phone), the **socket does not**, and the app must build a new one.

```text
on IOException / read -1 / ACTION_ACL_DISCONNECTED for our device
  → close socket, close streams
  → state = Retrying(attempt, backoff)
  → single reconnect coroutine:
        adapter.cancelDiscovery()            // heavyweight, slows connect()
        socket = device.createRfcommSocketToServiceRecord(SPP)
        socket.connect()                     // blocks; can take ~12 s to fail
        on success → Streaming
        on failure → close socket, attempt++, backoff (250 ms → 3 s cap, jitter)
```

Points that matter:

- **One in-flight attempt.** `connect()` can occupy its thread for 12 s; a second attempt in parallel makes things worse and can leave orphaned sockets. Serialise reconnects.
- **Close before reopening.** A socket that is not closed keeps the RFCOMM channel and the reader thread alive; `BluetoothSocket.close()` is the documented way to abort a blocked `connect()` or `read()`. ([`BluetoothSocket` reference](https://developer.android.com/reference/android/bluetooth/BluetoothSocket))
- **Cancel discovery first.** `connect()` is "significantly slow[ed]" by discovery; the guide says to call `cancelDiscovery()` even if the app did not start discovery. ([Connect devices guide](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices))
- **Do not re-pair.** The bond persists across the adapter's power cycle. Re-pairing on every cycle would be slow and would prompt the user.
- **Watch the right signal.** `ACTION_ACL_DISCONNECTED` carries `EXTRA_DEVICE` and requires `BLUETOOTH_CONNECT`; it is a faster and more reliable disconnect hint than waiting for a read to fail, but the read failure is the backstop. ([`BluetoothDevice` constants](https://developer.android.com/reference/android/bluetooth/BluetoothDevice#ACTION_ACL_DISCONNECTED))
- **The adapter may not come back at the same address.** If the stored MAC stops resolving after a cycle — the puck was factory-reset, or replaced — the app needs a "pick adapter again" path rather than an infinite retry. Pairing state is per-address, so this is also a re-pair, not just a reconnect.

---

## 5. Lifecycle

### 5.1 Does the link survive backgrounding with the screen on?

Not by default. Android places a process in an importance class based on its components:

- While the dashboard activity is visible, the process is foreground and the link is safe.
- After Home (or another app on top), the process becomes **cached**. "Since cached processes can be killed by the system at any time, apps should cease all work while in the cached state." And, from Android 13, "an app process may receive limited or no execution time until it enters one of the above active lifecycle states." ([Process lifecycle](https://developer.android.com/guide/components/activities/process-lifecycle))
- A process "that is running as a foreground service, through `Service.startForeground()`" is a **visible process … not killed unless doing so is required to keep all foreground processes running** — still not immortal, but the right class. ([Process lifecycle](https://developer.android.com/guide/components/activities/process-lifecycle))

So: with the screen on and the dashboard visible, the link survives indefinitely in practice. Background the app and the socket/USB connection is only as safe as the process, which is a cached process. The screen being on does not change the process class.

### 5.2 What `FLAG_KEEP_SCREEN_ON` covers

- It is set on an **activity window**: `window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)`. "This flag may only be set in an activity, never in a service or other app component."
- "If an app with the `FLAG_KEEP_SCREEN_ON` flag goes into the background, the system allows the screen to turn off normally. You don't need to explicitly clear the flag in this case."
- Compose equivalent: `Modifier.keepScreenOn()` (Compose UI 1.9.0+), which "sets the same view property" and "keeps the screen on only while your app's window is visible".

Source: [Keep the screen on](https://developer.android.com/develop/background-work/background-tasks/awake/screen-on).

So it is exactly a display-timeout inhibitor for the visible dashboard, and nothing else: not a wake lock, not a process guard, not a service tool. For a car dashboard that is what you want, but it must be paired with a foreground service for the link.

### 5.3 When a foreground service is actually required

Required for any of these:

- The link must survive the dashboard activity being covered or the user switching apps (e.g. navigation on top, incoming call overlay).
- Reconnect logic must keep running while the activity is not visible.
- The screen may turn off (parked, charging) and the app should still hold/reconnect the link.

Not required if the product rule is "the dashboard is the only screen and the app is only connected while it is visible". Even then, a `connectedDevice` FGS is cheap insurance and is the documented pattern for "interactions with external devices that require a Bluetooth, NFC, IR, USB, or network connection". ([FGS service types — connected device](https://developer.android.com/develop/background-work/services/fgs/service-types#connected-device))

Target SDK 34/35 requirements:

| Requirement | Detail | Source |
|---|---|---|
| Declare a type | From Android 14, every foreground service must declare at least one `android:foregroundServiceType`; missing type throws `MissingForegroundServiceTypeException` | [Android 14 changes](https://developer.android.com/about/versions/14/behavior-changes-14#fgs-types-required), [Declare FGS](https://developer.android.com/develop/background-work/services/fgs/declare) |
| Type + permission | `connectedDevice` requires `FOREGROUND_SERVICE_CONNECTED_DEVICE` plus `FOREGROUND_SERVICE` | [Service types](https://developer.android.com/develop/background-work/services/fgs/service-types#connected-device) |
| Runtime prerequisite | At least one of: declare `CHANGE_NETWORK_STATE`/`CHANGE_WIFI_STATE`/`CHANGE_WIFI_MULTICAST_STATE`/`NFC`/`TRANSMIT_IR`; or hold `BLUETOOTH_CONNECT`/`BLUETOOTH_ADVERTISE`/`BLUETOOTH_SCAN`/`UWB_RANGING`; **or call `UsbManager.requestPermission()`** | [Service types](https://developer.android.com/develop/background-work/services/fgs/service-types#connected-device) |
| Start while visible | Android 12+ forbids starting an FGS from the background except for listed exemptions (transition from a visible state, boot completed, battery-optimisation off, …). USB device attachment is not among the documented exemptions | [FGS background-start restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start) |
| Boot | Android 15 forbids `BOOT_COMPLETED` receivers from starting `dataSync`, `camera`, `mediaPlayback`, `phoneCall`, `mediaProjection` and `microphone`. **`connectedDevice` is not on that list** — but a USB device that stays attached across boot may not be enumerated at all (section 2.3), so boot-start is not a reliable reconnect path | [Android 15 changes](https://developer.android.com/about/versions/15/behavior-changes-15#fgs-boot-completed) |
| Timeout | The Android 15 `dataSync`/`mediaProcessing` 6-hour timeout does not apply to `connectedDevice` | [Android 15 changes](https://developer.android.com/about/versions/15/behavior-changes-15#datasync-timeout) |

**Design consequence:** start the `connectedDevice` service from the visible activity, on the same user action that opens the transport (or on `onResume` when a transport is selected). Do not try to start it from a USB attach event while backgrounded — that is exactly the case Android 12+ blocks. Once running, it survives detach/attach cycles and drives reconnection; the activity just observes its state.

`POST_NOTIFICATIONS` (Android 13+) controls whether the FGS notification is visible in the notification shade; ask for it with the same first-run prompt as the USB permission, but do not make the link depend on the answer.

---

## 6. Constraints

### 6.1 USB host / OTG

| Requirement | Detail | Source |
|---|---|---|
| Feature declaration | `<uses-feature android:name="android.hardware.usb.host" />`; the APIs are absent below API 12 | [USB host guide](https://developer.android.com/develop/connectivity/usb/host#manifest-requirements) |
| Runtime check | `PackageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)`; without it `getDeviceList()` is empty and `openDevice()`/`requestPermission()` are unavailable | [`UsbManager.getDeviceList()`](https://developer.android.com/reference/android/hardware/usb/UsbManager#getDeviceList()) |
| Host mode | The phone is the host: it "powers the bus, and enumerates connected USB devices" | [USB host guide](https://developer.android.com/develop/connectivity/usb/host) |
| OTG adapter | With a USB-A or micro-USB phone, "Connecting an USB device with just an USB cable will not work. You have to attach an OTG adapter … to switch it into host mode." A USB-C peripheral that implements USB-C (CC pins to GND through 5.1 kΩ) needs no adapter | [FAQ](https://github.com/mik3y/usb-serial-for-android/wiki/FAQ#do-i-need-an-otg-adapter) |
| Power | The phone supplies VBUS. "Typically communication and power supply cannot be combined" — USB-C PD in the peripheral is the exception, not the rule | [FAQ](https://github.com/mik3y/usb-serial-for-android/wiki/FAQ#can-my-android-device-be-powered-by-the-external-device) |
| `required` flag | `android:required` defaults to `true`; `false` means the app "is designed to function without the specified feature", and Play does not filter on it. Since this APK is sideloaded and the Bluetooth path is a stretch, `required="false"` plus a runtime feature check keeps a BT-only device installable | [`<uses-feature>` reference](https://developer.android.com/guide/topics/manifest/uses-feature-element#android-required) |

### 6.2 Known-broken device families

`usb-serial-for-android`'s device wiki keeps the list deliberately short ("Basically all Android devices support USB OTG today, so only incompatible devices are listed"):

- **LG Nexus 4** — the `android.hardware.usb.host` feature is disabled system-wide because the hardware "cannot supply 5V" (linked to the AOSP device commit).
- **Motorola Moto E**.
- **Samsung Galaxy S3 Neo** on Android 4.4.

([Compatible Android Devices](https://github.com/mik3y/usb-serial-for-android/wiki/Compatible-Android-Devices))

Two further device-specific quirks worth designing around, both from the library FAQ rather than a device list:

- **Permission persistence across reboot** varies by OEM and ROM; the `directBootAware` table in the FAQ shows Samsung and LineageOS behaving differently, and some devices do not enumerate a device connected during boot. ([FAQ](https://github.com/mik3y/usb-serial-for-android/wiki/FAQ#how-to-persist-usb-permission))
- **16 KB page devices** (Android 15+) matter only if the app ships native code; a pure-Kotlin app with this Java library has no page-size exposure. If a native decoder is ever added, it must be 16 KB-aligned.

For Bluetooth there is no equivalent public "known broken" list; the failure modes are adapter-side (no SPP record, wrong baud, flow control on), which the LibreTune adapter note covers in detail.

---

## 7. Recommended minimal design

### 7.1 One `Transport` interface

Keep the glossary's **Transport** term: "the byte link to the ECU — USB-OTG serial or Bluetooth SPP." Nothing above this seam knows which one is in use.

```kotlin
/** A byte link to the ECU. Implementations: UsbSerialTransport, BluetoothSppTransport. */
interface Transport {
    val state: StateFlow<State>
    /** Raw inbound bytes, in arrival order. The decoder above owns framing. */
    val inbound: Flow<ByteArray>

    suspend fun open()          // idempotent; no-op while Streaming
    suspend fun write(bytes: ByteArray)
    suspend fun close()         // releases the device/socket; safe to call in any state
}

sealed interface State {
    data object Idle : State                 // no transport selected
    data object Searching : State            // USB: no matching device attached; BT: adapter not bonded
    data object RequestingPermission : State // USB only: system dialog is up
    data object Connecting : State
    data object Streaming : State            // bytes have arrived recently
    data class Backoff(val attempt: Int, val retryInMs: Long) : State
    data class Failed(val reason: Reason) : State
}

enum class Reason { PermissionDenied, NoSuchDevice, DeviceUnsupported, PairingRequired, AdapterOff }
```

Notes on the shape:

- `inbound` is a `Flow<ByteArray>` of arbitrary chunks, not frames. Section 3.3 shows why: USB gives you packets, not messages. The frame parser lives in the decoder layer (which is a separate ticket), and it must tolerate split frames.
- `write` is suspending but small; a `Mutex` inside each implementation is enough. No queue is needed for a 1–2 byte poll.
- `State` is deliberately transport-agnostic. The UI shows "Searching" for "plug the cable in" and "Searching" for "adapter is off" with a different hint string, not a different state.
- No `isConnected(): Boolean`. Liveness is "bytes in the last N ms", owned by the supervisor, because a socket can be `isConnected()` while the ECU is silent and a USB connection can look open after the device has gone.

### 7.2 State machine

```text
Idle ──select──▶ Searching
Searching ──device found──▶ RequestingPermission ──granted──▶ Connecting ──▶ Streaming
Searching ──BT bonded──▶ Connecting
RequestingPermission ──denied──▶ Failed(PermissionDenied) ──user taps──▶ RequestingPermission
Connecting ──ok──▶ Streaming
Connecting ──error──▶ Backoff ──timer──▶ Connecting
Streaming ──io error / silence > 1.5 s──▶ Backoff
Streaming ──USB detached / ACL down──▶ Searching   (no backoff: the cause is known)
Backoff ──attempt > 8──▶ Failed(NoSuchDevice | AdapterOff) ──user taps Retry──▶ Searching
any ──close()──▶ Idle
```

`Streaming` is entered only after the first valid frame, not on `connect()` returning. That keeps "connected but silent" visible in the UI instead of pretending to work.

### 7.3 Reconnect policy

1. **One supervisor, both transports.** `TransportSupervisor` owns the state machine and the backoff; `UsbSerialTransport` and `BluetoothSppTransport` only know how to open/close/read/write themselves. This is the whole point of the seam: reconnect logic is written and tested once.
2. **Trigger on evidence, not on timers.** A reconnect starts on a read error, `-1`, `IOException`, USB `ACTION_USB_DEVICE_DETACHED`, or 1.5 s without a byte while `Streaming`. Never poll `isConnected()`.
3. **Backoff:** 250 ms, 500 ms, 1 s, 2 s, 3 s, capped at 3 s, with ±20 % jitter. Attempts continue while the supervisor lives; after 8 attempts the state becomes `Failed(reason)` and the UI offers Retry, but the 3 s retry keeps running behind it so a late power-up still recovers on its own.
4. **Known-cause resets.** USB detach and ACL disconnect are *expected* during a key cycle. They go to `Searching` immediately with no backoff and no failure counter, because waiting for the device to come back is the correct behaviour. Backoff is only for "the device is there but the link will not open".
5. **No user taps in the normal path.** The only unavoidable tap is the first-ever USB permission dialog (and only if "Use by default" was not ticked). Everything after that — unplug, re-plug, ECU power cycle, app foregrounded — reconnects automatically.
6. **Foreground service owns the supervisor.** The service is started from the visible activity with `connectedDevice`; the activity binds/observes it. That is what keeps reconnect running when the dashboard is briefly covered.
7. **Cadence lives above the transport.** The 10 Hz poll timer and the frame parser are not part of `Transport`; they are the decoder/protocol layer. `Transport` only guarantees ordered bytes in and out.

### 7.4 What this costs

| Piece | Size | Notes |
|---|---|---|
| `Transport` + `State` + supervisor | ~200 lines | Backoff, watchdog, single in-flight attempt |
| `UsbSerialTransport` | ~150 lines | Prober, permission receiver, `SerialInputOutputManager`, detach receiver, `setParameters(115200, 8, 1, NONE)` |
| `BluetoothSppTransport` | ~120 lines | SPP UUID, connect thread, `cancelDiscovery`, bond check, ACL receiver |
| `connectedDevice` FGS | ~100 lines | Notification, start/stop, binds supervisor |
| Manifest | ~20 lines | `usb.host` feature, `device_filter.xml`, `BLUETOOTH_CONNECT`, FGS type/permissions |

---

## 8. Open questions / unverified

1. **MS3Pro USB enumeration** — owned by #11. If it is not CDC-ACM and not FTDI, the only change here is a custom `ProbeTable` entry (section 1.3) and, if it is not a standard serial bridge at all, the USB path is not viable and Bluetooth becomes the primary transport.
2. **DTR requirement** — unknown for the MS3Pro. If CDC-ACM and no bytes arrive, `setDTR(true)` is the documented next step ([FAQ](https://github.com/mik3y/usb-serial-for-android/wiki/FAQ)). This is a five-minute bench test on the real ECU, not a research question.
3. **Real realtime frame length** — #11. The 512-byte figure is `ochBlockSize` from the INI, not a measured response length; it decides whether 20 Hz is realistic (section 3.5).
4. **FTDI latency timer default on the MS3Pro's bridge** — if the ECU uses FTDI, the bridge's EEPROM latency timer is unknown; 16 ms is the FTDI default, and `setLatencyTimer(1)` is a one-line experiment.
5. **Which exact puck** — the LibreTune note recommends a Classic SPP RS-232 adapter and lists the EFI Class 1, IRXON BT578_V3 and LM048. None was tested against this app; the first BT bring-up should record the adapter model, its SPP record and the observed reconnect behaviour after a key cycle.
6. **Whether the phone can charge while hosting** — device-specific. If the target phone cannot, a long drive is limited by battery; that is a hardware selection issue for the map, not a software one.
7. **Android 16/17 behaviour** — the docs fetched for this note already describe API 36/37 changes. Nothing in the 14/15 sections above is reversed, but the FGS-type and BAL rules are the area most likely to move; re-check `fgs/service-types` before raising `targetSdk` again.

---

## Sources

All URLs accessed 2026-12-07.

**`usb-serial-for-android` (primary: README, source, wiki at v3.12.0)**

- README (version, JitPack coordinates, chip list, probing, CDC-ACM by interface type): <https://github.com/mik3y/usb-serial-for-android>
- Releases (3.12.0 on 2026-11-10; 3.10.0 read queue; 3.9.0 split read/write threads): <https://github.com/mik3y/usb-serial-for-android/releases>
- `UsbSerialProber.java` — `probeDevice()` returns `null` for unknown devices; default probe table: <https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/UsbSerialProber.java>
- `ProbeTable.java` — VID/PID lookup then method probes: <https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/ProbeTable.java>
- `CdcAcmSerialDriver.java` — `probe()` by interface class/subclass; line coding via `SET_LINE_CODING`: <https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/CdcAcmSerialDriver.java>
- `CommonUsbSerialPort.java` — `read()` with/without timeout, data-loss comment at 115200, ambiguous `-1`, `setReadQueue`: <https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/CommonUsbSerialPort.java>
- `SerialInputOutputManager.java` — read/write threads, default buffer = max packet size, thread priority: <https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/util/SerialInputOutputManager.java>
- `FtdiSerialDriver.java` — supported VID/PIDs, FTDI header stripping, `setLatencyTimer()`: <https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/FtdiSerialDriver.java>
- Wiki FAQ — OTG, power, permission persistence, read buffer, timeouts, 115k2 data loss, DTR: <https://github.com/mik3y/usb-serial-for-android/wiki/FAQ>
- Wiki Compatible Android Devices — Nexus 4, Moto E, S3 Neo: <https://github.com/mik3y/usb-serial-for-android/wiki/Compatible-Android-Devices>

**Android platform documentation**

- USB host guide (manifest, intent filter, permission, detach, threads): <https://developer.android.com/develop/connectivity/usb/host>
- `UsbManager` (requestPermission lifetime, extras, attach/detach intent types): <https://developer.android.com/reference/android/hardware/usb/UsbManager>
- `UsbDeviceConnection.bulkTransfer` (timeout 0 = infinite, negative = failure, 16 KB pre-P): <https://developer.android.com/reference/android/hardware/usb/UsbDeviceConnection>
- Bluetooth permissions (BLUETOOTH_CONNECT, target 31+): <https://developer.android.com/develop/connectivity/bluetooth/bt-permissions>
- `BluetoothSocket` (RFCOMM = SPP, connect blocks, close aborts): <https://developer.android.com/reference/android/bluetooth/BluetoothSocket>
- `BluetoothDevice` (createRfcommSocketToServiceRecord, insecure variant, SPP UUID hint, ACL/bond broadcasts): <https://developer.android.com/reference/android/bluetooth/BluetoothDevice>
- Connect Bluetooth devices (auto pairing, ~12 s connect timeout, cancelDiscovery): <https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices>
- Transfer Bluetooth data (blocking read, dedicated thread): <https://developer.android.com/develop/connectivity/bluetooth/transfer-data>
- Keep the screen on (activity-only flag, background behaviour): <https://developer.android.com/develop/background-work/background-tasks/awake/screen-on>
- Process lifecycle (foreground service = visible process, cached process killed, Android 13 execution limits): <https://developer.android.com/guide/components/activities/process-lifecycle>
- Foreground service types — connected device (type, permission, `requestPermission()` prerequisite): <https://developer.android.com/develop/background-work/services/fgs/service-types>
- Declare foreground services (type required, exceptions): <https://developer.android.com/develop/background-work/services/fgs/declare>
- FGS background-start restrictions (Android 12+, exemption list): <https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start>
- Android 14 behaviour changes (FGS types required, `BLUETOOTH_CONNECT` enforcement, `RECEIVER_NOT_EXPORTED`): <https://developer.android.com/about/versions/14/behavior-changes-14>
- Android 15 behaviour changes (`BOOT_COMPLETED` FGS restrictions, dataSync timeout): <https://developer.android.com/about/versions/15/behavior-changes-15>
- Background activity launch restrictions (exemptions, PendingIntent opt-in): <https://developer.android.com/guide/components/activities/background-starts>
- Non-SDK interface restrictions (blocklist, `NoSuchMethodException`): <https://developer.android.com/guide/app-compatibility/restrictions-non-sdk-interfaces>
- Android 15 `hiddenapi-flags.csv` — `BluetoothDevice;->createRfcommSocket(I)` and `createInsecureRfcommSocket(I)` are `unsupported`; the `…ToServiceRecord(UUID)` variants are `public-api,sdk`: <https://dl.google.com/developers/android/vic/non-sdk/hiddenapi-flags.csv>
- `<uses-feature>` element (`android.hardware.usb.host`, `required` and Play filtering): <https://developer.android.com/guide/topics/manifest/uses-feature-element>

**Standards**

- Bluetooth SIG Serial Port Profile 1.2 (RFCOMM/SPP): <https://www.bluetooth.com/specifications/specs/serial-port-profile-1-2/>

**Project context**

- LibreTune, `source_code/docs/research/ms3pro-bluetooth-adapters.md` — 115200 8N1, no flow control, Classic SPP only, adapter recommendations, reconnect caveat. Read-only reference; not copied here.
- `GLOSSARY.md` — **Transport** is the byte link; **Channel** is a decoded quantity.
- `docs/adr/0001-render-with-gauge-core-in-a-webview.md`, `docs/adr/0002-decode-from-an-exported-manifest.md` — the decoder lives above this seam.
- Ticket #11, "MS3Pro on the wire" — owner of the USB enumeration question and the realtime frame length.
