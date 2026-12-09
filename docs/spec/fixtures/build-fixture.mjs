/**
 * Builds the format fixture for the `.gdash` v2 spec.
 *
 *   node build-fixture.mjs <path-to-open-INI> [outfile]
 *
 * The dashboard and gauges below are hand-authored; every channel entry is
 * extracted from the INI you pass in, so offsets, types, scales and bit spans
 * are real rather than invented. `channels.entries` is the *closure* of what
 * the gauges reference — plus whatever their expressions read — which is the
 * rule the spec states (a dash uses ~20 channels, not the INI's 1,100).
 * `channels.catalogue` is the v2 dump: every output channel the INI publishes,
 * for the phone's remap picker.
 *
 * LibreTune's own `demo.ini` (rusEFI) is the reference input, because it is
 * open source, unlike the MS3 definition files people actually tune with:
 *
 *   node build-fixture.mjs \
 *     ../../../LibreTune/source_code/crates/libretune-app/src-tauri/resources/demo.ini
 *
 * The output is byte-identical on every run (fixed `exported_at`), so a
 * regeneration diff is a real diff.
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { basename } from 'node:path';
import { fileURLToPath } from 'node:url';

const iniPath = process.argv[2];
if (!iniPath) {
  console.error('usage: node build-fixture.mjs <path-to-ini> [outfile]');
  process.exit(2);
}
const outPath = process.argv[3] ?? fileURLToPath(new URL('./format-fixture.gdash', import.meta.url));

const ini = readFileSync(iniPath, 'utf8');

// --- [OutputChannels] -------------------------------------------------------

const section = ini.match(/^\[OutputChannels\]([\s\S]*?)^\[/m);
if (!section) throw new Error(`${iniPath}: no [OutputChannels] section`);

const TYPE_MAP = { U08: 'u8', S08: 'i8', U16: 'u16', S16: 'i16', U32: 'u32', S32: 'i32', F32: 'f32' };

/** name -> { kind, type, offset, units, scale, translate, bits } */
const channels = new Map();
for (const raw of section[1].split(/\r?\n/)) {
  const line = raw.replace(/;.*$/, '').trim();
  const m = line.match(/^([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(scalar|bits)\s*,\s*(.*)$/);
  if (!m) continue;
  const [, name, kind, rest] = m;
  const parts = rest.split(',').map((p) => p.trim());
  const type = TYPE_MAP[parts[0]];
  const offset = Number(parts[1]);
  if (!type || !Number.isFinite(offset)) continue;

  if (kind === 'bits') {
    const span = parts.slice(2).join(',').match(/\[(\d+):(\d+)\]/);
    if (!span) continue;
    channels.set(name, {
      kind: 'bits',
      type,
      offset,
      // [msb:lsb] — position is the LSB, count is the width.
      bits: { position: Number(span[2]), count: Number(span[1]) - Number(span[2]) + 1 },
    });
    continue;
  }

  const units = (parts[2] ?? '').replace(/^"|"$/g, '');
  const scale = Number(parts[3] ?? '1');
  const translate = Number(parts[4] ?? '0');
  channels.set(name, {
    kind: 'raw',
    type,
    offset,
    units: units || undefined,
    scale: Number.isFinite(scale) ? scale : 1,
    translate: Number.isFinite(translate) ? translate : 0,
  });
}

const num = (v) => ({ k: 'num', v });
const variable = (name) => ({ k: 'var', name });

/**
 * Expression entries. Their ASTs are hand-written to mirror the INI text —
 * the exporter does this translation for real; the fixture only has to be
 * faithful to the shape.
 */
const expressions = [
  {
    // egoCorrectionForVeAnalyze = { 100 + stftCorrection1 }
    name: 'egoCorrectionForVeAnalyze',
    units: '%',
    dependsOn: ['stftCorrection1'],
    expression: { k: 'bin', op: '+', a: num(100), b: variable('stftCorrection1') },
  },
  {
    // wbo0_hasFault = { enableAemXSeries && ((wb1faultCode >= 1) || !wb1isValid) }
    // `enableAemXSeries` is a tune CONSTANT, not an output channel, so the
    // exporter freezes it to its export-time value — here 1 (enabled). This
    // is the "constants freeze at export" rule, demonstrated in the fixture.
    name: 'wbo0_hasFault',
    dependsOn: ['wb1faultCode', 'wb1isValid'],
    expression: {
      k: 'bin',
      op: '&&',
      a: num(1),
      b: {
        k: 'bin',
        op: '||',
        a: { k: 'bin', op: '>=', a: variable('wb1faultCode'), b: num(1) },
        b: { k: 'un', op: '!', a: variable('wb1isValid') },
      },
    },
  },
];
const exprByName = new Map(expressions.map((e) => [e.name, e]));

// --- dashboard + gauges -----------------------------------------------------

const tach = {
  schema_version: 2,
  id: 'fixture-tach',
  name: 'Tach',
  data: { channel: 'RPMValue', units: 'rpm', range: { min: 0, max: 8000 }, warn: 6500, crit: 7200, digits: 0 },
  renderer: { id: 'analog-dial' },
};

const boost = {
  schema_version: 2,
  id: 'fixture-boost',
  name: 'Manifold',
  data: { channel: 'MAPValue', units: 'kPa', range: { min: 0, max: 250 }, warn: 200, digits: 0 },
  renderer: { id: 'h-bar' },
};

// Signed type with a 0.01 scale — exercises i16 and a fractional scale.
const coolant = {
  schema_version: 2,
  id: 'fixture-coolant',
  name: 'Coolant',
  data: { channel: 'coolant', units: '°C', range: { min: -20, max: 120 }, crit: 110, digits: 0 },
  renderer: { id: 'v-bar' },
};

// f32 with scale 100 / translate -1 — the trim readout.
const trimReadout = {
  schema_version: 2,
  id: 'fixture-trim',
  name: 'VE trim',
  data: {
    channel: 'egoCorrectionForVeAnalyze',
    units: '%',
    range: { min: 80, max: 120 },
    low_warn: 92,
    warn: 108,
    digits: 1,
  },
  renderer: { id: 'digital-readout' },
};

// A lamp on a bitfield channel (`sd_present` = bits, U32, [0:0]).
const sdLamp = {
  schema_version: 2,
  id: 'fixture-sd-lamp',
  name: 'SD',
  data: { channel: 'sd_present', range: { min: 0, max: 1 }, on_when: { op: 'truthy' }, digits: 0 },
  renderer: { id: 'led' },
  style: { lamp: { text_only: true } },
};

// A lamp on an expression channel that evaluates to a boolean.
const wbFaultLamp = {
  schema_version: 2,
  id: 'fixture-wb-fault-lamp',
  name: 'WB',
  data: { channel: 'wbo0_hasFault', range: { min: 0, max: 1 }, on_when: { op: 'truthy' }, digits: 0 },
  renderer: { id: 'led' },
  style: { lamp: { text_only: true } },
};

// A lamp with a threshold rule against a raw channel.
const batteryLamp = {
  schema_version: 2,
  id: 'fixture-battery-lamp',
  name: 'CHARGE',
  data: { channel: 'VBatt', units: 'V', range: { min: 0, max: 16 }, on_when: { op: 'lt', value: 12 }, digits: 1 },
  renderer: { id: 'led' },
  style: { lamp: { text_only: true } },
};

const gauges = [tach, boost, coolant, trimReadout, sdLamp, wbFaultLamp, batteryLamp];

const dash = {
  schema_version: 2,
  name: 'Format Fixture',
  pages: [
    {
      id: 'page-main',
      name: 'Main',
      items: [
        { gauge_ref: 'fixture-tach', layout: { x: 0.02, y: 0.06, w: 0.4, h: 0.88 }, z: 1 },
        { gauge_ref: 'fixture-boost', layout: { x: 0.44, y: 0.1, w: 0.24, h: 0.3 }, z: 1 },
        { gauge_ref: 'fixture-trim', layout: { x: 0.44, y: 0.46, w: 0.24, h: 0.1 }, z: 1 },
        { gauge_ref: 'fixture-coolant', layout: { x: 0.7, y: 0.1, w: 0.1, h: 0.6 }, z: 1 },
        { gauge_ref: 'fixture-battery-lamp', layout: { x: 0.84, y: 0.1, w: 0.12, h: 0.16 }, z: 2 },
        { gauge_ref: 'fixture-sd-lamp', layout: { x: 0.84, y: 0.28, w: 0.12, h: 0.16 }, z: 2 },
        { gauge_ref: 'fixture-wb-fault-lamp', layout: { x: 0.84, y: 0.46, w: 0.12, h: 0.16 }, z: 2 },
      ],
    },
  ],
};

// --- channel closure --------------------------------------------------------

/** Every channel a gauge can ask for: primary, fallbacks, named inputs. */
function referencedBy(gauge) {
  const out = [gauge.data.channel];
  for (const fb of gauge.data.fallbacks ?? []) out.push(fb);
  for (const input of Object.values(gauge.data.inputs ?? {})) {
    out.push(input.channel);
    for (const fb of input.fallbacks ?? []) out.push(fb);
  }
  return out.filter(Boolean);
}

const plainEntry = (name) => {
  const c = channels.get(name);
  if (c.kind === 'bits') {
    return {
      name,
      source: 'raw',
      raw: { offset: c.offset, type: c.type },
      bits: c.bits,
      scale: 1,
      translate: 0,
    };
  }
  const out = { name, source: 'raw', raw: { offset: c.offset, type: c.type }, scale: c.scale, translate: c.translate };
  if (c.units) out.units = c.units;
  return out;
};

const wanted = new Set();
const missing = new Set();
const resolve = (name, stack = []) => {
  if (wanted.has(name)) return;
  const expr = exprByName.get(name);
  if (expr) {
    if (stack.includes(name)) throw new Error(`expression cycle: ${[...stack, name].join(' -> ')}`);
    for (const dep of expr.dependsOn) resolve(dep, [...stack, name]);
    wanted.add(name);
    return;
  }
  if (!channels.has(name)) {
    missing.add(name);
    return;
  }
  wanted.add(name);
};

for (const g of gauges) for (const name of referencedBy(g)) resolve(name);

// `wanted` is insertion-ordered and every dependency is inserted before its
// dependent, so it *is* the evaluation order the decoder needs.
const entries = [...wanted].map((name) => {
  const expr = exprByName.get(name);
  if (!expr) return plainEntry(name);
  return {
    name,
    source: 'expression',
    expression: expr.expression,
    ...(expr.units ? { units: expr.units } : {}),
  };
});

// The v2 catalogue is the dump, not the closure: every output channel the INI
// publishes, in evaluation order. `time = { timeNow }` is omitted because
// `timeNow` is not expressible in v2 (spec: catalogue rules).
const catalogue = [
  ...[...channels.keys()].map(plainEntry),
  ...expressions.map((expr) => ({
    name: expr.name,
    source: 'expression',
    expression: expr.expression,
    ...(expr.units ? { units: expr.units } : {}),
  })),
];

// --- bundle -----------------------------------------------------------------

const signature = ini.match(/^\s*signature\s*=\s*"([^"]+)"/m)?.[1];

const bundle = {
  kind: 'gdash',
  format_version: 2,
  min_reader: 2,
  // Identity is the library filename, slugged: DashFile has no id of its own.
  dashboard_id: 'format-fixture',
  exported_at: '2026-12-07T00:00:00Z',
  exporter: { app: 'gdash-fixture-builder', version: '1' },
  source: {
    ini_file: basename(iniPath),
    ...(signature ? { ini_signature: signature } : {}),
  },
  viewport: { aspect: 2.1667, safe_insets: { top: 0, right: 0, bottom: 0, left: 0 } },
  orientation: 'landscape',
  dash,
  gauges,
  channels: {
    envelope: 'msEnvelope_1.0',
    // Taken from the INI, like block_size: the fixture must be internally
    // consistent, and LibreTune already defaults to little when unspecified.
    byte_order: (ini.match(/^\s*endianness\s*=\s*(\w+)/m)?.[1] ?? 'little').toLowerCase(),
    block_size: Number(ini.match(/^\s*ochBlockSize\s*=\s*(\d+)/m)?.[1] ?? 0),
    has_status_byte: true,
    crc: 'crc32-ieee',
    entries,
    catalogue,
  },
};

// --- self-check -------------------------------------------------------------

const problems = [];
if (missing.size) problems.push(`channels referenced by gauges but absent from the INI: ${[...missing].join(', ')}`);
if (!bundle.channels.block_size) problems.push('ochBlockSize missing from the INI');

const byName = new Map(entries.map((e) => [e.name, e]));
for (const g of gauges) {
  for (const name of referencedBy(g)) {
    if (!byName.has(name)) problems.push(`gauge ${g.id}: channel ${name} missing from the manifest`);
  }
}
for (const p of dash.pages) {
  for (const item of p.items) {
    if (!gauges.some((g) => g.id === item.gauge_ref)) problems.push(`page ${p.id}: dangling gauge_ref ${item.gauge_ref}`);
  }
}
// Evaluation order: a variable must already be defined when its expression runs.
const seen = new Set();
for (const e of entries) {
  const vars = [];
  const walk = (n) => {
    if (!n || typeof n !== 'object') return;
    if (n.k === 'var') vars.push(n.name);
    for (const child of [n.a, n.b, n.c, n.t, n.f, ...(n.args ?? [])].filter(Boolean)) walk(child);
  };
  walk(e.expression);
  for (const v of vars) {
    if (!byName.has(v)) problems.push(`${e.name}: expression reads unknown channel ${v}`);
    else if (!seen.has(v)) problems.push(`${e.name}: reads ${v} before it is defined`);
  }
  seen.add(e.name);
}
// Closure, not the whole INI.
if (entries.length > 40) problems.push(`manifest has ${entries.length} entries — the closure rule is not being applied`);
// The catalogue is a dump, and the closure must be a subset of it.
const catalogueNames = new Set();
for (const e of catalogue) {
  const key = e.name.toLowerCase();
  if (catalogueNames.has(key)) problems.push(`catalogue has two entries named ${e.name}`);
  catalogueNames.add(key);
}
for (const e of entries) {
  if (!catalogueNames.has(e.name.toLowerCase())) problems.push(`entry ${e.name} is missing from the catalogue`);
}

if (problems.length) {
  console.error(problems.join('\n'));
  process.exit(1);
}

writeFileSync(outPath, `${JSON.stringify(bundle, null, 2)}\n`);
console.log(`wrote ${outPath}`);
console.log(`  gauges:   ${gauges.length}`);
console.log(`  channels: ${entries.length} of ${channels.size} defined (${expressions.length} expression)`);
console.log(`  block:    ${bundle.channels.block_size} bytes, ${bundle.channels.byte_order}-endian`);
