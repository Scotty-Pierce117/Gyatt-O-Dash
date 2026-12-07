# MS3Pro on the wire: what the phone sends and what comes back

**Status:** research note for ticket #11 (wayfinder map #1). Date: 2026-12-07.

**Scope:** MS3Pro Gen 1, EVO and Ultimate running firmware 1.5.x, over the
built-in USB port (Android USB host / OTG) and, identically, over the RS-232
port behind a Bluetooth SPP adapter. The destination app is a **read-only**
dashboard: signature, realtime frames, channel values. Page reads, writes,
burns and SD logs are out of scope.

**Method:** the Megasquirt/MS3 serial protocol documents authored by the
firmware author (primary), the MS3Pro manuals, the shipped MS3 1.5.2 INI
files, a captured TunerStudio session against an MS3Pro PnP (firmware 1.6.2)
on the development machine, LibreTune's hardware notes and Rust decode path,
and the FTDI/Android USB documentation. Every inference is labelled; forum
evidence and third-party code are labelled separately.

**Bottom line:** the MS3Pro USB port is an **FTDI FT232RL/FT232R bridge, not
CDC-ACM** (VID/PID `0403:6001` by the FTDI factory default; use
`FtdiSerialDriver`, not `CdcAcmSerialDriver`). On the wire the ECU speaks
**msEnvelope_1.0**: big-endian `size(2) || payload || CRC32(4)`, where `size`
is the **payload length, not the total frame length**, and the CRC is the
standard IEEE CRC-32 over the payload (response payload starts with a status
byte). A bare `Q` (`0x51`) returns the 20-byte signature
(`MS3 Format 0569.00P\0` on a 1.5.2 Gen 1). A 512-byte realtime block is then
fetched with `r 00 07 0000 0200`, or with the legacy bare `A` (`0x41`). One
full block takes about 45 ms at 115200, so **~20 Hz is the practical ceiling**;
TunerStudio polls a 64-byte scatter subset at 65-80 ms intervals.

---

## 1. USB enumeration: FTDI, not CDC-ACM

| Question | Answer | Evidence |
|---|---|---|
| Does the MS3Pro USB port enumerate as CDC-ACM? | **No.** It is a vendor-specific USB device (interface class `0xFF`) behind an FTDI bridge. Windows/Linux/macOS create a virtual COM port with the FTDI VCP driver; that is not CDC-ACM. | Manuals say the port "uses an FTDI chipset with a Virtual COM Port (VCP) driver"; FTDI class-code note AN_174 says class `0xFF` is vendor-specific and needs a vendor driver ([Gen 1 manual 8.5.1, p. 310](https://www.ampefi.com/wp-content/uploads/ms3pro_1stGen_manual.pdf); [Ultimate 8.5.1, p. 325](https://www.ampefi.com/wp-content/uploads/ms3pro_manual152_ultimate.pdf); [FTDI AN_174](https://ftdichip.com/wp-content/uploads/2020/08/AN_174_Determining-USB-Peripheral-Device-Class.pdf)) |
| Which chip? | **FT232RL / FT232R.** All three manuals name the "built-in FT232RL USB-serial adapter"; a live TunerStudio session against an MS3Pro PnP enumerates `FT232R USB UART`, `DEVICE_232R`. | [Gen 1 p. 311](https://www.ampefi.com/wp-content/uploads/ms3pro_1stGen_manual.pdf), [EVO p. 323](https://www.ampefi.com/wp-content/uploads/ms3pro_evo_manual.pdf), [Ultimate p. 326](https://www.ampefi.com/wp-content/uploads/ms3pro_manual152_ultimate.pdf); TunerStudio debug capture, 2026-12-05, 12:57:36 |
| VID / PID | **`0x0403` / `0x6001`** is the working answer. That is the FT232R factory default ([FT232R datasheet, device characteristics](https://ftdichip.com/wp-content/uploads/2020/08/DS_FT232R.pdf)). The live device reports the factory-default product string `FT232R USB UART`, which is strong evidence the EEPROM was not customised. No primary MS3Pro document publishes a VID/PID; confirm on the phone and log it. | FTDI datasheet; TunerStudio capture (device description and serial `A50285BI`, a factory-format FTDI serial) |
| Which Android driver? | **`FtdiSerialDriver`** from `usb-serial-for-android` (vendor `0x0403`, PID `0x6001` is in its supported list). `CdcAcmSerialDriver` will not bind. | [`UsbId.java`](https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/UsbId.java), [`FtdiSerialDriver.java`](https://github.com/mik3y/usb-serial-for-android/blob/master/usbSerialForAndroid/src/main/java/com/hoho/android/usbserial/driver/FtdiSerialDriver.java) |
| Port settings | 115200, 8 data bits, no parity, 1 stop bit, no flow control. Set the FTDI **latency timer to 1 ms**; the factory 16 ms batches short replies and adds visible lag. | [Ultimate p. 326](https://www.ampefi.com/wp-content/uploads/ms3pro_manual152_ultimate.pdf): "reduce the Latency Timer. 1 is normally OK. The default value gives very slow serial." |
| Power / OTG | The phone is the USB host and must support USB host mode (OTG). The ECU is powered by the vehicle harness, not by USB. Request `UsbManager` permission and filter on vendor `0x0403`. | Android USB host API |

**Practical enumeration checklist for the app**

1. Find USB devices with `vendorId == 0x0403`; prefer `productId == 0x6001`,
   but do not hard-fail on another FTDI PID that the driver supports.
2. Log VID/PID/product/serial on first attach. If the PID is not `0x6001`,
   record it; it is the one fact this note cannot prove remotely.
3. Open the single FTDI interface, set 115200 8N1, no flow control, latency
   timer 1 ms. DTR/RTS are modem-control lines on the FTDI chip; the protocol
   has no hardware handshake, so they carry no flow control. Asserting them
   high is harmless in practice (LibreTune does it for other ECUs); if a unit
   behaves oddly, try leaving them deasserted.
4. Drain stale bytes, then send the first command (section 3). The ECU never
   sends unsolicited data ([protocol doc §2](http://msextra.com/doc/pdf/Megasquirt_Serial_Protocol-2014-10-28.pdf)),
   so silence after open is normal.

> **Inference, not a published spec.** The manuals identify the chip family,
> not the programmed VID/PID. `0403:6001` follows from the FT232R factory
> default plus the observed factory-default product string. A unit whose
> EEPROM was rewritten would differ; the app should read the descriptors
> rather than assume, and accept any FTDI device the driver recognises.

---

## 2. Framing: msEnvelope_1.0 as the MS3 actually implements it

The MS3 advertises `messageEnvelopeFormat = msEnvelope_1.0` in its INI and
supports two command forms:

| Form | Request | Response | CRC? |
|---|---|---|---|
| **Framed / "newserial"** | `size(2 BE) \|\| command+args \|\| CRC32(4 BE)` | `size(2 BE) \|\| status(1) \|\| data \|\| CRC32(4 BE)` | yes |
| **Bare / compatibility** | one command byte (+ args) | raw data, no status, no length, no CRC | no |

The ECU decides per packet: a first byte of `0x00` starts a framed request;
a printable command byte is a bare command. TunerStudio uses both in the same
session (bare `F`, then framed `f`, `r`, `g`), so the phone may mix them too,
but it must **know which form it used for each response**.

### 2.1 The size field is the payload length (settled by capture)

The 2014 protocol PDF says "Size ... including the two size bytes and four
CRC32 bytes". **That sentence is wrong for the MS3 as built.** The 2011
design note says of the response: "payload size includes the type+data"; real
traffic agrees, for requests as well:

```
TunerStudio, 2026-12-05 12:57:41, framed f 00 request:
00 02 66 00 72 7E DE DE
│     │  │  └─ CRC32("66 00") = 0x727EDEDE
│     │  └──── payload: 'f', CAN id 0
│     └─────── size = 2  (payload length, NOT total 8)
└───────────── size field

Response:
00 06 00 02 08 00 08 00 C6 6F 50 24
│     │  │  │     │     └─ CRC32 over 00 02 08 00 08 00
│     │  │  │     └─────── write blocking factor = 2048
│     │  │  └───────────── table blocking factor = 2048
│     │  └──────────────── serial version = 2
│     └─────────────────── status 0x00 = OK
└───────────────────────── size = 6 (status + 5 data bytes; total 12)
```

The same rule explains a captured 512-byte realtime read: the response header
is `02 01 00`, i.e. size 513 = status + 512 data, total 519 bytes.

> **Decoder rule:** total frame length is always `size + 6`. Read the 2-byte
> size, then `size` payload bytes, then 4 CRC bytes. Do **not** treat `size`
> as the total and do not subtract 6.

### 2.2 CRC-32

- Standard IEEE CRC-32 (the zlib/PKZIP/`crc32.c` variant): reflected
  polynomial `0xEDB88320`, init `0xFFFFFFFF`, final XOR `0xFFFFFFFF`.
- Big-endian on the wire.
- **Scope: every byte after the size field and before the CRC.** For a
  response that is `status || data`, so the status byte is included; for a
  request it is the command plus its arguments.
- The captured frames were recomputed independently and match, e.g.
  `CRC32(66 00) = 0x727EDEDE`, `CRC32(72 00 07 00 00 02 00) = 0x668DA0EE`.
- The protocol document points at the public-domain `crc32.c`
  (<http://www.csbruce.com/software/crc32.c>), which is this same algorithm.

### 2.3 Status / flag byte

The first payload byte of a framed response:

| Code | Meaning | What the phone does |
|---|---|---|
| `0x00` | OK / generic success | success, take the remaining `size-1` bytes |
| `0x01` | realtime data (documented for `A`) | success |
| `0x02` | page data (documented for `r`) | success |
| `0x03` | config error, followed by text | surface the text, do not decode as channels |
| `0x04` | burn OK | success (not used by a viewer) |
| `0x05` | page 10 OK | success (not used) |
| `0x06` | CAN data | success (not used) |
| `0x80` | underrun: request not fully received (25 ms per character) | retry |
| `0x81` | overrun: bytes arrived while transmitting | resync, retry |
| `0x82` | CRC failure in the request | retry once, then re-handshake |
| `0x83` | unrecognised command | programming error, do not retry blindly |
| `0x84` | out of range | do not retry |
| `0x85` | busy | pause and retry |
| `0x86` | flash locked | write path only |
| `0x87`..`0x90` | sequence/CAN/parity/framing/noise/txmode/unknown | treat as error, log |

**Observed nuance:** on the live MS3Pro (1.6.2) a successful `r` read of
table 7 (realtime) returned status **`0x00`**, not `0x02`, and `g` also
returned `0x00`; the documented `0x01`/`0x02` are not what this firmware
actually sends. **Do not branch on the exact success code.** Classify
`0x03` and `0x80..0x90` as errors, everything else as success, and take the
data after the first byte. (LibreTune does the same in
`strip_status_byte`, `connection.rs:129-178`.)

### 2.4 What a rejected or corrupted request looks like

A framed error response is still a normal 7-byte frame with a valid CRC:

```
CRC failure:       00 01 82 D1 B4 0D 81
Unknown command:   00 01 83 A6 B3 3D 17
Out of range:      00 01 84 38 D7 A8 B4
Busy:              00 01 85 4F D0 98 22
```

The phone must validate the CRC of the error frame too before trusting the
code. If the **response** CRC is bad, the ECU cannot know; discard the frame,
drain until quiet, and retry. If the **request** CRC was bad, the ECU replies
`0x82` and the phone resends. A bare command that the ECU does not recognise
is simply not answered (there is no error frame in legacy mode), so a phone
that wants diagnosable failures should use framed requests.

### 2.5 Test vectors

All requests below are framed; `size` is the payload length.

| Command | Bytes on the wire |
|---|---|
| `Q` | `00 01 51 CE 6E 8E EF` |
| `A` | `00 01 41 D3 D9 9E 8B` |
| `S` | `00 01 53 20 60 EF C3` |
| `F` | `00 01 46 4D BD 0B 28` |
| `f 00` | `00 02 66 00 72 7E DE DE` |
| `g` | `00 01 67 01 D4 1B 76` |
| `r 00 07 0000 0200` | `00 07 72 00 07 00 00 02 00 66 8D A0 EE` |
| `r 00 07 0000 0080` | `00 07 72 00 07 00 00 00 80 B9 03 41 4C` |
| `r 00 0F 0000 0014` (signature table) | `00 07 72 00 0F 00 00 00 14 7E 11 5D D0` |
| `r 00 0E 0000 003C` (version table) | `00 07 72 00 0E 00 00 00 3C 76 C4 DC 9A` |
| `k 00 0C 0000 0004` | `00 07 6B 00 0C 00 00 00 04 D6 40 EE 79` |
| `b 00 0C` | `00 03 62 00 0C BD A4 8A 77` |

The `f`, `g` and 512-byte `r` vectors are the exact bytes observed in the
TunerStudio capture; the other `r`/`k`/`b` vectors follow directly from the
same rule. The `Q`/`A`/`S`/`F` framed vectors are derived from the documented
command bytes and the CRC rule (the bare `F` probe was captured in the
2026-12-01 session recorded in LibreTune's note, not in the 2026-12-05 raw
section). A regression test should pin at least the captured `f`, `g` and
512-byte `r` frames.

---

## 3. Handshake: what must be sent before the first frame

**Nothing must be sent first.** The ECU is stateless with respect to a
session: it is silent until commanded, and any valid command works at any
time. There is no login, no "start stream", no enable step
([protocol doc §2](http://msextra.com/doc/pdf/Megasquirt_Serial_Protocol-2014-10-28.pdf)).
The phone can literally send `A` as its first byte after opening the port.

That is not the same as "the app needs no handshake". The app needs to know
which definition it is talking to, because the channel offsets and
`ochBlockSize` come from the firmware's INI. The **signature** query is how it
learns that.

| Command | Purpose | Response | Optional? |
|---|---|---|---|
| `Q` (`0x51`) | serial format string / **signature** used to match the INI | 20 bytes, NUL/space padded, e.g. `MS3 Format 0569.00P\0` | Not required by the ECU; required by a well-behaved app |
| `S` (`0x53`) | firmware version + copyright string (title-bar text) | ~60 bytes, e.g. `MS3 1.6.2 release ...` | optional (display only) |
| `F` (`0x46`) | serial protocol version as ASCII | 3 bytes, `"002"` | optional |
| `f <canid>` (`0x66 00`) | numeric protocol version + table/write blocking factors | `00 02 08 00 08 00` (v2, 2048/2048) | optional for a viewer |
| `r 00 0F 0000 0014` | table 15 (`RevNum`), 20-byte signature | 20 bytes | alternative to `Q`; what TunerStudio uses with CAN commands |
| `r 00 0E 0000 003C` | table 14, 60-byte version | 60 bytes | alternative to `S` |

### 3.1 The simplest correct opening exchange

```
phone -> ECU:  51                                   'Q', bare, 1 byte
ECU -> phone:  4D 53 33 20 46 6F 72 6D 61 74 20 30 35 36 39 2E 30 30 50 00
               "MS3 Format 0569.00P\0"  (20 bytes, MS3Pro Gen 1, 1.5.2)
```

Then, depending on the realtime path chosen in section 4:

```
phone -> ECU:  00 07 72 00 07 00 00 02 00 66 8D A0 EE   framed r 00 07 0000 0200
ECU -> phone:  02 01 00 <512 bytes> <CRC32 over 00 + 512 bytes>
               size 513, status 0x00, 512-byte outpc block, total 519
```

or the legacy form:

```
phone -> ECU:  41                                   'A', bare, 1 byte
ECU -> phone:  <exactly 512 bytes, no status byte, no length, no CRC>
```

**Signature values seen in the 1.5.2 INIs** (all 19 characters, padded to 20
with NUL):

| Product | `signature` | `ochBlockSize` |
|---|---|---|
| MS3Pro Gen 1 | `MS3 Format 0569.00P` | 512 |
| MS3Pro EVO | `MS3 Format 0569.00E` | 512 |
| MS3Pro Ultimate | `MS3 Format 0569.00U` | 512 |
| MS3 (non-Pro) | `MS3 Format 0569.00 ` (trailing space) | 512 |
| MS3Pro, 1.6.2 (captured) | `MS3 Format 0601.16P` | 512 |

Older firmware changes the number and sometimes the block size: the 2014
protocol document's 1.4-era example is `ochBlockSize = 507`, and factory
1.4 code is outside this ticket. **Treat the block size as data from the
manifest, not as the constant 512.**

### 3.2 Can the handshake be skipped?

Yes, in the narrow sense that the ECU will answer `A` without it. No, in the
sense that a decoder must not guess the channel map. Recommended policy:

- Always send `Q` once after opening the port. It is one 1-byte write and a
  20-byte read, costs under 3 ms at 115200, and proves the link.
- Compare the cleaned signature with the bundle's **Signature**. On a
  mismatch, **warn and continue** (map policy: never refuse); the manifest's
  offsets remain the authority, but a mismatch explains wrong-looking gauges.
- `S` is optional and useful for a diagnostics/about line only.
- `F`/`f` are optional for a viewer. They matter for page reads and writes,
  which the viewer does not do.

> **Bare vs framed handshake.** A bare `Q` is the least ambiguous first
> exchange: no CRC, no status, exactly 20 bytes. If the app then uses framed
> reads, that is fine - the MS3 accepts both forms, and TunerStudio mixes a
> bare `F` with framed `f`/`r` in the same connect. If a particular unit ever
> rejects the bare form, fall back to framed `Q` (`00 01 51 CE 6E 8E EF`).

---

## 4. Realtime paths: `A`, `r`, and `g`

There are three ways to get the same `outpc` values. They differ in framing,
size and how much of the block is sent.

### 4.1 Bare `A` (legacy burst) - simplest, no integrity check

```
-> 41
<- 512 raw bytes (ochBlockSize)
```

- One command byte; the response is **exactly** `ochBlockSize` bytes.
- No status byte, no length, no CRC. A dropped or shifted byte silently
  shifts every channel; recovery is to drain and resend.
- The INI's serial branch declares `ochGetCommand = "A"` and
  `[BurstMode] getCommand = "A"` for exactly this path.
- This is what LibreTune calls "Burst" and what it uses on a legacy link.

### 4.2 Framed `A` - same block, CRC-protected

```
-> 00 01 41 D3 D9 9E 8B
<- 02 01 01 <512 bytes> <crc32(01 + 512 bytes)>   (documented status 0x01)
```

- Size 513, total 519 bytes, CRC over status+data.
- The documented status is `0x01` ("realtime data"), but the live firmware's
  other realtime reads return `0x00`; accept either.
- 7 bytes more than bare `A` (size, status, CRC), and the only cost is the
  CRC check.

### 4.3 Framed `r` (read `outpc`) - the uniform path

```
-> 00 07 72 00 07 00 00 02 00 66 8D A0 EE
   r  canid=00  table=07  offset=0000  count=0200
<- 02 01 00 <512 bytes> <crc32(00 + 512 bytes)>
```

- `r` is the generic read command: `r <canid> <table> <offset:u16> <count:u16>`.
  Table `0x07` is `outpc`/`datax`, i.e. the realtime block.
- The captured response had status `0x00` and a valid CRC; total 519 bytes.
- This is the INI's `ochGetCommand` when the `CAN_COMMANDS` branch is active
  (`ochGetCommand = "r$tsCanId\x07%2o%2c"`). TunerStudio uses it for the
  initial full `outpc` read and then switches to `g` for continuous polling;
  LibreTune uses it for every tick once the framed handshake succeeds.
- **Because `r` takes an offset and count, it can fetch a slice.** A dash that
  needs only the first 128 bytes can ask for `r 00 07 0000 0080` and get a
  135-byte frame instead of 519. That is the main lever for a higher frame
  rate or a lower USB/battery budget.

### 4.4 `g` (scattered read) - what TunerStudio uses by default

The captured session polls `g` (`00 01 67 01 D4 1B 76`) every 65-80 ms and
gets a 69-71-byte frame: size 63-65, status `0x00`, 62-64 data bytes. `g`
returns a **host-defined subset** of `outpc`; TunerStudio first writes a
descriptor table (`qfrtfielddata`, a 256-byte U16 array in the INI) that says
which offsets/types to pack. That is why ~64 bytes can cover the gauges on
screen.

- It is the fastest TS path: 8-16 ms per response in the capture, ~13-15 Hz
  with a 65-80 ms cycle.
- It is **not** a good first target for an independent decoder: the response
  layout depends on a descriptor the host wrote, not just on the INI's
  `[OutputChannels]` offsets. Skip it for v1.

### 4.5 Recommendation

For the phone viewer, in order:

1. **Framed `r 00 07 0000 0200`** (full 512-byte block). One uniform layout,
   CRC checked, 519 bytes, ~20 Hz. Matches LibreTune's framed path and the
   captured MS3 behaviour.
2. **Bare `A`** as the fallback if framed reads stop answering: 512 bytes,
   no CRC, 44 ms. Simpler to debug on a bench.
3. **Computed `r` slice** (e.g. `r 00 07 0000 0080`) as the optimisation once
   the manifest is trusted: fewer bytes, faster, same decoder with an offset
   base. Do this after v1 works, not before.
4. **`g`**: not for v1.

---

## 5. Decoding the payload

- **Big-endian.** MS3 `outpc` fields are big-endian, and so are the envelope's
  size and CRC. This is not the Speeduino little-endian envelope.
- **Field layout comes from the INI / manifest**, not from this note. Each
  channel has `offset`, type (`U08/S08/U16/S16/U32/S32`), `scale`,
  `translate`, and for `bits` a bit span and backing word. The display value
  is `raw * scale + translate`.
- **Bits** are numbered from the LSB of the backing word; `[5:7]` means bits
  5..7 inclusive (three bits). LibreTune's parser records the backing width
  because bit 11 of a `U32` is in a different byte under each endianness
  (`ini/output_channels.rs:28-44`).
- **Do not strip a status byte by value.** The first data byte of `outpc` is
  the high byte of `seconds`, which is often `0x00`; a decoder that strips a
  leading `0x00` from a bare `A` response shifts every channel by one. Strip
  exactly one byte only when you sent a framed request and read a framed
  response.
- **The first bytes of the 1.5.2 block** (a useful sanity check):

| Offset | Type | Channel | Scale / translate |
|---|---|---|---|
| 0 | U16 | `seconds` | 1.0 / 0 |
| 2 | U16 | `pulseWidth1` | 0.001 / 0 |
| 4 | U16 | `pulseWidth2` | 0.001 / 0 |
| 6 | U16 | `rpm` | 1.0 / 0 |
| 8 | S16 | `advance` | 0.1 / 0 |
| 10 | U08 | `squirt` (bits) | - |
| 11 | U08 | `engine` (bits) | - |
| 12 | U08 | `afrtgt1` | 0.1 / 0 (AFR build) |
| 16 | S16 | `barometer` | 0.1 / 0 |
| 18 | S16 | `map` | 0.1 / 0 |
| 20 | S16 | `mat` | 0.1 / 0 (F build) |
| 22 | S16 | `coolant` | 0.1 / 0 (F build) |
| 24 | S16 | `tps` | 0.1 / 0 |
| 26 | S16 | `batteryVoltage` | 0.1 / 0 |

  The `CELSIUS`, `LAMBDA` and `NARROW_BAND_EGO` INI branches change both the
  channel set and the scaling. The bundle must pin the branch the desktop
  exported against; the phone must not re-derive it.

---

## 6. Timing, cadence and two clients

### 6.1 Byte budget at 115200 8N1

115200 / 10 bits per byte = **11,520 bytes/s**, or 86.8 us per byte.

| Transfer | Bytes | Time |
|---|---|---|
| `Q` request | 1 | 0.09 ms |
| `Q` response | 20 | 1.74 ms |
| Realtime request (`r` framed) | 13 | 1.13 ms |
| Realtime response, 512-byte block | 519 | 45.1 ms |
| Realtime response, bare `A` | 512 | 44.4 ms |
| 128-byte slice response | 135 | 11.7 ms |
| 64-byte `g` response | 71 | 6.2 ms |

The theoretical full-block ceiling is `1 / 0.0451 = 22.2 Hz` before ECU
processing. In the capture, a 512-byte `r` read is logged as **49 ms**
("Blocked time to read outpc: 49 ms"), i.e. **~20 Hz**; LibreTune's realtime
stream runs a 512-byte block at **~6.9 kB/s**, about **13.5 Hz**, because its
poll loop adds a gap. TunerStudio's `g` polls run at 65-80 ms (**13-15 Hz**)
with 8-16 ms response time. Plan for **15-20 Hz** for a full block, and set
the UI's refresh expectation accordingly.

### 6.2 Gaps and timeouts

- **Between requests there is no session timeout.** The ECU does not care if
  the phone pauses for a second or a minute; the next request starts fresh.
  This is a consequence of the stateless request/response design (§2 of the
  protocol document) and was observed across TunerStudio connects.
- **Inside a request the tolerance is 25 ms per character.** If the request
  stops mid-frame for longer than that, the ECU reports `0x80` underrun and
  discards it ([protocol doc §3, error table](http://msextra.com/doc/pdf/Megasquirt_Serial_Protocol-2014-10-28.pdf)).
  Send a request as one write; do not dribble bytes.
- **Half duplex.** Do not send while the ECU is transmitting. Wait for the
  complete response (size + 6 bytes) before the next request. A 1 ms gap after
  the response is enough; TunerStudio logs `Real OchDelay: 1`.
- **Response timeout.** The ECU answers a realtime request within ~50 ms for
  a full block. A 200-300 ms read timeout is safe; TunerStudio uses 300 ms.
  On timeout, retry once, then surface a disconnected state rather than
  retrying forever (this is a known LibreTune weakness too).
- **The FTDI latency timer is part of the budget.** At the factory 16 ms,
  short replies can sit in the chip; set 1 ms as the manual recommends.

### 6.3 Two clients at once

**Do not expect the two built-in ports to work simultaneously.** TunerStudio's
own connection troubleshooting says:

> "Only one of the communication ports can be used at a time on any of the
> ECUs that have a USB port as well as a Serial port. Trying to connect to
> both or having something connected to both while only using one connection
> can cause a lack of communication to the ECU or errors in communication."
> - [TunerStudio, "Trouble shooting connection issues"](https://www.tunerstudio.com/index.php/support/manuals/127-trouble-shooting-connection-issues)

That is the vendor's position, and it matches the protocol: the ECU services
one command at a time, and a second client's bytes arriving during a response
produce overrun/`0x85 busy`/corruption. The practical consequences:

- A laptop left connected to the USB port while the phone polls the RS-232
  port (or vice versa) is **not supported**. The phone should treat repeated
  timeouts, `0x81`, or `0x85` as "another client may be connected" and show a
  clear warning rather than a dead gauge cluster.
- **A second client is possible over CAN, not over the second serial port.**
  Forum evidence (label: forum, not documentation) reports two TunerStudio
  instances working with one on the serial port and one on a USB-CAN adapter
  ([MSEXTRA thread 57767](https://msextra.com/~msextra/forums/viewtopic.php?t=57767)).
  The protocol document itself recommends CAN for receive-only dashes:
  "Dashes or dataloggers that are intended to receive data only are encouraged
  to use CAN - the latest Megasquirt firmwares support 11bit CAN broadcasting"
  ([protocol doc §1](http://msextra.com/doc/pdf/Megasquirt_Serial_Protocol-2014-10-28.pdf)).
- The MS3 also supports 11-bit CAN broadcasting of `outpc` groups (base id
  configurable; default `0x100` in the 2014 broadcast document). That is a
  future transport, not the v1 USB path: it needs a USB-CAN adapter and is
  outside the current map.

---

## 7. Decisions this note puts to the map (#1)

1. **Realtime request for v1.** Full 512-byte framed `r` (simple, uniform,
   ~20 Hz) or a computed slice (faster, needs the manifest's offset range)?
   *Recommendation:* full block for v1; slice later if the frame-rate/battery
   budget demands it. The decoder should be written with a `(baseOffset,
   blockSize)` pair so a slice is a configuration change, not a rewrite.
2. **Frame mode.** Framed `r` with bare `A` fallback, or bare `A` only?
   *Recommendation:* framed `r` (CRC catches the one failure mode that
   silently shifts every gauge), bare `A` as a diagnostic fallback.
3. **Two-client policy.** Does the viewer promise to coexist with a laptop?
   *Recommendation:* no. Treat the USB port as exclusive; on repeated
   `0x85`/timeouts, tell the user to disconnect the other tuning session.
   CAN is the documented coexistence path, but it is out of scope for v1.
4. **Signature policy.** Warn on mismatch, never refuse (already a standing
   preference). Accept any `MS3 Format 05xx/06xx`; use the manifest's channel
   map, and show the mismatch in diagnostics.
5. **USB driver choice.** FTDI (`FtdiSerialDriver`, `0403:6001`), not
   CDC-ACM. This should be recorded as an implementation constraint, not
   rediscovered during bring-up.
6. **Block size source.** The manifest, not the constant 512. 1.5.x/1.6.x are
   512; 1.4-era is 507. A hardcoded 512 makes a 1.4 ECU look like a broken
   decoder.

---

## 8. Open questions / not verified here

1. **Q/`A` status codes on 1.5.x hardware.** The captured `f`/`r`/`g` frames
   return `0x00`; the documents say `A` returns `0x01` and `r` returns `0x02`.
   The decoder should accept any non-error code. A one-frame capture of a
   framed `A` and a framed `Q` on a 1.5.2 unit would close this.
2. **The `0403:6001` PID on every MS3Pro variant.** The chip and factory
   product string are confirmed; no MS3Pro document prints the PID. Log it
   from the phone on first attach and keep the value with the model.
3. **Whether a framed command disables legacy commands for the rest of the
   session.** MS3's compatibility section says both are supported; Speeduino
   (a different firmware) locks legacy out after a framed command. The capture
   does not settle it because the ECU was disconnected during the legacy
   retry. If in doubt, send the bare `Q` **before** the first framed request,
   or use framed for everything.
4. **Gen 1 vs EVO/Ultimate USB connector and EEPROM.** All three manuals name
   the FT232RL; only the PnP (1.6.2) was observed enumerating. A 30-second
   `lsusb` / Device Manager check on each variant would confirm the family.
5. **Sustained rate on a mid-range phone.** The USB link can do ~20 Hz for
   512 bytes, but Android USB read scheduling, the WebView bridge and the
   gauge renderer may not. Measure before promising a frame rate.

---

## 9. Sources

**Primary protocol documents**

- Megasquirt serial protocol, James Murray, 2014-10-28 - wrapper, flags,
  error codes, `A`/`Q`/`S`/`F`/`f`/`r`/`g`, "no unsolicited data",
  "25 ms per character", CAN recommendation:
  <http://msextra.com/doc/pdf/Megasquirt_Serial_Protocol-2014-10-28.pdf>
- MS3 "newserial" protocol V0.05, Oct 2011 (design note; the receive line
  says "payload size includes the type+data"):
  <http://web.archive.org/web/2014id_/http://www.msextra.com/doc/ms3/files/ms3_serial_protocol_0.05.pdf>
- Megasquirt CAN broadcast protocol:
  <http://www.msextra.com/doc/pdf/Megasquirt_CAN_Broadcast.pdf>

**MS3Pro hardware manuals**

- MS3Pro Gen 1 manual v1.102 (firmware 1.4.1) - FTDI VCP, FT232RL, 115200,
  latency timer:
  <https://www.ampefi.com/wp-content/uploads/ms3pro_1stGen_manual.pdf>
- MS3Pro EVO manual v1.210 (firmware 1.5.2) - same, p. 322-323:
  <https://www.ampefi.com/wp-content/uploads/ms3pro_evo_manual.pdf>
- MS3Pro Ultimate manual v1.210 (firmware 1.5.2) - same, p. 325-326:
  <https://www.ampefi.com/wp-content/uploads/ms3pro_manual152_ultimate.pdf>

**MS3 1.5.2 INI files** (shipped TunerStudio definitions; mirror)

- MS3Pro: <https://www.megasquirt.online/downloads/ini/1.5.2/ms3pro.ini>
- MS3Pro EVO: <https://www.megasquirt.online/downloads/ini/1.5.2/ms3pro-evo.ini>
- MS3Pro Ultimate: <https://www.megasquirt.online/downloads/ini/1.5.2/ms3pro-ult.ini>
- MS3: <https://www.megasquirt.online/downloads/ini/1.5.2/ms3.ini>

Key lines: `[MegaTune] signature`, `queryCommand = "Q"`,
`versionInfo = "S"`, `[OutputChannels] ochBlockSize = 512`,
`ochGetCommand = "r$tsCanId\x07%2o%2c"` (CAN branch) / `"A"` (serial branch),
`scatteredOchGetCommand = "g"`, `[BurstMode] getCommand = "A"`.

**TunerStudio capture (real MS3Pro traffic)**

- `C:\Users\SPTuner\Documents\TunerStudioProjects\TunerStudioAppDebug.txt`,
  2026-12-05, 12:57-15:52, MS3Pro PnP, `MS3 Format 0601.16P`, FT232R,
  115200. The same capture is analysed in LibreTune
  `docs/research/ms3-protocol-unknowns.md` (frames at lines 31933-31957,
  38979-39005, 41153-41165). Used here for: FT232R enumeration and factory
  product string, `f 00` request/response, bare `F` -> `"002"`, framed `r`
  512-byte read (`02 01 00 ...`, 519 bytes), framed `g` polls at 65-80 ms,
  and the CRC scope.

**LibreTune (read-only reference; the phone does not link it)**

- `crates/libretune-core/src/protocol/connection.rs` - `handshake`
  (`connection.rs:883-1023`), `strip_status_byte` (`129-178`),
  `get_realtime_data` (`1602-1731`), `choose_runtime_command`
  (`~1560`), `clean_signature` (`207-211`), `signature_from_payload`.
- `crates/libretune-core/src/protocol/packet.rs` - envelope encode/decode;
  `EnvelopeOrder` (big-endian for MS3).
- `crates/libretune-core/src/protocol/command_builder.rs` - `%2o`/`%2c`
  substitution and `build_och_command`.
- `crates/libretune-core/src/ini/output_channels.rs` - channel offset, type,
  scale, translate, bit storage.
- `crates/libretune-app/src-tauri/src/commands/realtime_stream.rs` - polling
  loop and its timeout/retry behaviour.
- `docs/research/ms3-protocol-unknowns.md` and
  `docs/ms3-bringup-report.md` - hardware-verified signature, page reads,
  burns, "512-byte block ~6.9 kB/s".

**FTDI / Android**

- FT232R datasheet (default VID `0403h`, PID `6001h`, vendor-specific):
  <https://ftdichip.com/wp-content/uploads/2020/08/DS_FT232R.pdf>
- FTDI AN_174, "Determining USB Peripheral Device Class" (class `0xFF` uses
  a vendor driver):
  <https://ftdichip.com/wp-content/uploads/2020/08/AN_174_Determining-USB-Peripheral-Device-Class.pdf>
- usb-serial-for-android, `UsbId.java` / `FtdiSerialDriver.java`:
  <https://github.com/mik3y/usb-serial-for-android>
- Android USB host guide:
  <https://developer.android.com/guide/topics/connectivity/usb/host>

**Vendor statement on one client**

- TunerStudio, "Trouble shooting connection issues" ("Only one of the
  communication ports can be used at a time..."):
  <https://www.tunerstudio.com/index.php/support/manuals/127-trouble-shooting-connection-issues>
  (archived copy read on 2026-12-07:
  <http://web.archive.org/web/2024id_/https://www.tunerstudio.com/index.php/support/manuals/127-trouble-shooting-connection-issues>)

**Third-party implementation (corroboration, not primary)**

- MSLogger for Android, `CRC32ProtocolHandler.java` - wraps with a
  2-byte payload length and validates the CRC over the bytes after the length;
  targets "MS3 ECU that support CRC32 validated protocol":
  <https://github.com/scudderfish/MSLoggerBase/blob/master/MSLogger/src/uk/org/smithfamily/mslogger/comms/CRC32ProtocolHandler.java>

**Forum evidence (label: forum, not documentation)**

- MSEXTRA "Tips for permanent shadow dash installation?" - two TunerStudio
  instances over serial + USB-CAN:
  <https://msextra.com/~msextra/forums/viewtopic.php?t=57767>

---

## 10. What the Kotlin decoder must implement

**USB / transport**

- [ ] Match an FTDI device by vendor `0x0403`; accept PID `0x6001` and other
      FTDI PIDs the driver supports. Use `FtdiSerialDriver`, never
      `CdcAcmSerialDriver`. Log VID/PID/product/serial on attach.
- [ ] Open at 115200 8N1, no flow control, latency timer 1 ms; assert DTR/RTS
      high, or leave them deasserted if a unit misbehaves.
- [ ] Drain stale bytes before the first command; the ECU never speaks first.
- [ ] Handle detach/reattach and USB permission denial as a visible
      disconnected state, not an infinite retry loop.

**Handshake**

- [ ] Send bare `Q` (`0x51`) and read exactly 20 bytes with a ~300 ms timeout.
- [ ] Trim trailing `0x00` and spaces; compare with the bundle's
      **Signature**. Warn on mismatch and continue; never refuse to render.
- [ ] Treat any `MS3 Format ...` as MS3; do not require one exact string.
- [ ] Optionally send `S` for the about/diagnostics line. Do not block the
      first frame on it.
- [ ] Take `ochBlockSize` from the manifest (512 for 1.5.x/1.6.x; 507 for
      older 1.4). Never hardcode it in the frame reader.

**Frame reader (framed mode)**

- [ ] Read 2 bytes big-endian `size`. Reject `size == 0` or
      `size + 6 > MAX` (use 2048 as a safe cap for this app).
- [ ] Read `size` payload bytes, then 4 CRC bytes.
- [ ] Compute standard IEEE CRC-32 over the `size` payload bytes; compare
      big-endian. On mismatch: discard the frame, drain, retry once, then
      surface an error.
- [ ] First payload byte is the status. `0x03` and `0x80..0x90` are errors;
      everything else is success. On success, data = payload[1..].
- [ ] Do not require status `0x01` for `A` or `0x02` for `r`; the live
      firmware returns `0x00` for successful reads.
- [ ] Build requests as `size(2 BE) || command+args || CRC32(4 BE)`; the
      request has **no** status byte. Precomputed constants are fine for
      `Q`, `A` and the fixed `r` request; assert them in a unit test.

**Realtime loop**

- [ ] v1 request: framed `r 00 07 0000 0200` (or the manifest's
      `(offset, count)` pair), one request in flight at a time.
- [ ] Wait for the full `size + 6` frame before sending again; half duplex.
- [ ] Target 15-20 Hz for the full block; do not spin faster than ~45 ms per
      cycle. Add a small post-response gap (1 ms is enough).
- [ ] Fallback: if framed reads time out twice, try bare `A` (`0x41`) and
      read exactly `ochBlockSize` bytes; make it a diagnostic mode, not the
      default.
- [ ] Never send while a response is in flight. On repeated `0x81`/`0x85` or
      timeouts, stop and show "another tuning session may be connected".

**Channel decode**

- [ ] Decode big-endian `U08/S08/U16/S16/U32/S32` at the manifest's offsets.
- [ ] Strip exactly one status byte only in framed mode. In bare mode the
      first byte is `seconds` high byte and may be `0x00`; do not strip it.
- [ ] Apply `raw * scale + translate`; keep units from the manifest.
- [ ] Bit channels: read the declared backing word, extract `[start:end]`
      inclusive, LSB-first; honour the backing width (`U08` vs `U32`).
- [ ] Evaluate computed/expression channels in dependency order, per ADR
      0002; do not decode an expression channel as raw bytes.
- [ ] Validate every offset+size against the received data length before
      reading; a short frame must yield "no value", not a shifted value.

**Tests / bring-up**

- [ ] Golden vectors: `CRC32("66 00") = 0x727EDEDE`,
      `CRC32("72 00 07 00 00 02 00") = 0x668DA0EE`,
      `CRC32("51") = 0xCE6E8EEF`, `CRC32("41") = 0xD3D99E8B`.
- [ ] A captured `f 00` response `00 06 00 02 08 00 08 00 C6 6F 50 24`
      must parse as status `0x00`, version 2, 2048/2048.
- [ ] A captured 512-byte `r` response (`02 01 00 ...`, 519 bytes) must pass
      CRC and decode `rpm`/`map`/`tps` at the 1.5.2 offsets.
- [ ] A deliberately corrupted CRC must be rejected and must not update any
      channel.
- [ ] A bare `A` 512-byte buffer whose first byte is `0x00` must not lose a
      byte (regression test for the status-strip trap).
- [ ] Signature `MS3 Format 0569.00P\0` and `MS3 Format 0601.16P\0` both
      clean to the expected string.
- [ ] End-to-end on the bench: Q, then 100 consecutive framed `r` frames,
      zero CRC errors, cadence logged.
