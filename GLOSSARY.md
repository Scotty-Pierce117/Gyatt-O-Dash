# Gyatt-O-Dash

An Android viewer for dashboard clusters authored in LibreTune. It renders
**gauges** from an exported **bundle** and decodes live ECU data itself.

## Language

**Dashboard**:
A named arrangement of **pages** that a user sees as one cluster.
_Avoid_: gauge set, layout, screen

**Page**:
One screen of a **dashboard**; its **instances** are placed by normalized rectangles.
_Avoid_: tab, section, view

**Gauge**:
A single instrument bound to one **channel** and drawn by one **renderer**.
_Avoid_: widget, element, control

**Instance**:
One placement of a **gauge** on a **page**, carrying its own position, size and
optional style or channel overrides.
_Avoid_: item, tile, copy

**Override**:
A phone-side patch to one **instance** — position, size, z-order, channel
binding or motion preset — stored in the phone's **library** beside its
**bundle**, never inside it. The bundle stays a frozen snapshot.
_Avoid_: edit, customization, local change

**Renderer**:
The drawing routine a **gauge** names — built in, or authored through the sandbox.
_Avoid_: painter, skin, widget type

**Channel**:
A named quantity the ECU publishes, such as `rpm` or `map`.
_Avoid_: signal, value, parameter

**Bundle**:
The single file the desktop exports and the viewer imports: a **dashboard**, its
**gauges**, their artwork, and the **manifest**.
_Avoid_: export, package, project

**Manifest**:
The part of a **bundle** that says how this ECU's frames become **channels**.
_Avoid_: definition, channel list, INI copy

**Device channel**:
A **channel** the phone supplies itself rather than decoding from the ECU —
the compass bearing and the lateral G-meter. A **gauge** binds to one by name;
with no such sensor it stays unbound.
_Avoid_: sensor channel, virtual channel, pseudo channel

**Signature**:
The string an ECU reports to identify the definition it speaks; a **bundle** records
the one it was exported against.
_Avoid_: version, firmware id

**Transport**:
The byte link to the ECU — USB-OTG serial or Bluetooth SPP.
_Avoid_: driver, connection, port

**Library**:
The set of **bundles** installed on the phone.
_Avoid_: dashboard list, collection

**Test signal**:
A synthetic value sweep that drives every **gauge** with no ECU attached.
_Avoid_: demo mode, preview, simulation
