# Basic and Advanced gauge editor modes

Every **gauge editor** opening starts in **Basic mode**, a core-only editing
surface shared by every gauge type, and a top-bar action labelled with the
destination mode switches to **Advanced mode** for the rest of that visit. Basic
mode exposes only the controls that tune what the gauge reads and warns on —
Binding (channel, display range, units), Gauge response presets, Thresholds
(including a group member's shared thresholds, jitter and fade), Group
membership and the Palette save/reset actions — and hides every look-and-feel
section (state colours, renderer-specific geometry/face/scale/text/zones/needle
controls, typography, pictogram art) plus the advanced value-transform and
motion-primitive controls; this keeps the everyday tuning path short and
car-safe without exposing drawing controls, while Advanced mode stays the full
authoring surface. The rule applies to every gauge type, including future
per-type overhauls: a type with no applicable core section opens Basic on one
empty-state note plus any available Palette actions rather than leaking
appearance controls.

## Considered Options

- Locking or disabling appearance sections in Basic instead of hiding them:
  rejected so the basic surface stays uncluttered; Advanced is one tap away.
- Remembering the last mode app-wide or per gauge type: rejected so Basic is
  always the safe starting surface and Advanced is a deliberate per-visit
  choice.
- Moving Basic's Palette actions to a footer or hiding them until Advanced:
  rejected; Palette stays the last section for types with core sections, and
  appears as inline actions after the empty-state note for types without them.

## Consequences

- Basic and Advanced edit the same document; switching modes only changes
  section visibility and never discards applied edits.
- Edit with AI remains available in both modes and can still return a
  full-document revision; the pending-draft Apply/Discard banner is unchanged.
- Switching modes keeps the current section when the new mode still shows it
  and otherwise returns the list to the top.
- Edit with AI and the mode toggle share the top-bar overflow menu when the
  window is narrow or the font scale is large, so the gauge title stays
  readable.
