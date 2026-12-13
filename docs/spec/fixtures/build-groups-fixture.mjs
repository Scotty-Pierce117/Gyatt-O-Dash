/**
 * Regenerates `groups-demo.gdash` — the group-carrying bundle the decoder's
 * verbatim tests import, thaw and export.
 *
 *   node docs/spec/fixtures/build-groups-fixture.mjs
 *
 * The `dash` and `gauges` are copied **verbatim** from LibreTune's fixture for
 * the groups model (`packages/gauge-core/fixtures/dashboards/groups-demo/`), so
 * the phone's tests exercise the same document the desktop authored: one
 * `coolant` group with four boundaries and three members, per-state
 * `state_style` on the members, and a standalone gauge that is not a member.
 *
 * The envelope (`channels`, `source`, `viewport`) is taken from this repo's
 * `format-fixture.gdash`, trimmed to the two channels the demo binds. The
 * fallbacks those gauges name (`clt`/`CLT`, `oilPress`/`oilpressure`) are not
 * in that INI's catalogue, which is exactly why an export reports them as
 * unresolved while still letting every document travel.
 *
 * The output is committed: CI has no LibreTune sibling checkout, and a fixture
 * that regenerates differently on someone else's machine is not a fixture.
 */
import { readFileSync, writeFileSync, readdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join, resolve } from 'node:path';

const here = dirname(fileURLToPath(import.meta.url));

/** LibreTune's fixture tree; override with LIBRETUNE_DASHBOARDS=<dir>. */
const libretuneDashboards =
  process.env.LIBRETUNE_DASHBOARDS ??
  resolve(here, '../../../../LibreTune/source_code/packages/gauge-core/fixtures/dashboards');

const demoDir = join(libretuneDashboards, 'groups-demo');
const demoDash = join(demoDir, 'groups-demo.ltdash');
const demoGauges = join(demoDir, 'gauges');

const local = JSON.parse(readFileSync(join(here, 'format-fixture.gdash'), 'utf8'));
const dash = JSON.parse(readFileSync(demoDash, 'utf8'));

// One file per gauge, in the name order the desktop's library exports.
const gauges = readdirSync(demoGauges)
  .filter((name) => name.endsWith('.ltgauge'))
  .sort()
  .map((name) => JSON.parse(readFileSync(join(demoGauges, name), 'utf8')));

const catalogue = new Map((local.channels.catalogue ?? []).map((entry) => [entry.name, entry]));
const entries = ['coolant', 'oilPressure'].map((name) => {
  const entry = catalogue.get(name);
  if (!entry) throw new Error(`format-fixture has no "${name}" channel to carry`);
  return entry;
});

// Everything a bundle needs to be one this reader accepts, from a bundle it
// already accepts: the decode contract's shape is not what this fixture is for.
const bundle = {
  kind: 'gdash',
  format_version: 2,
  min_reader: 2,
  dashboard_id: 'groups-demo',
  exported_at: '2026-12-13T00:00:00Z',
  exporter: { app: 'LibreTune', version: 'groups-fixture' },
  source: local.source,
  viewport: local.viewport,
  orientation: local.orientation ?? 'landscape',
  dash,
  gauges,
  channels: {
    envelope: local.channels.envelope,
    byte_order: local.channels.byte_order,
    block_size: local.channels.block_size,
    has_status_byte: local.channels.has_status_byte,
    crc: local.channels.crc,
    entries,
  },
};

const out = join(here, 'groups-demo.gdash');
writeFileSync(out, `${JSON.stringify(bundle, null, 2)}\n`, 'utf8');
const groups = bundle.dash.groups ?? [];
console.log(
  `wrote ${out} (${readFileSync(out).length} bytes): ` +
    `${groups.length} group(s), ${gauges.length} gauge(s), ` +
    `${entries.length} channel(s)`,
);
