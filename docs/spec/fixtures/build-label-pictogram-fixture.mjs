/**
 * Regenerates `label-pictogram.gdash` — the label + pictogram bundle the
 * decoder's verbatim tests and the host harness exercise.
 *
 *   node docs/spec/fixtures/build-label-pictogram-fixture.mjs
 *
 * The `dash` and `gauges` are copied **verbatim** from LibreTune's fixture for
 * the two curated renderers (`packages/gauge-core/fixtures/dashboards/label-pictogram/`):
 * a coolant `pictogram` with five inline SVG state artworks, and a caption
 * `label` whose authored text lives in `style.label.text` (binding nothing).
 *
 * The envelope (`channels`, `source`, `viewport`) is taken from this repo's
 * `format-fixture.gdash`, trimmed to the one channel the pictogram binds. Its
 * fallbacks (`clt`/`CLT`) are not in that INI's catalogue, which is why an
 * export reports them as unresolved while every document still travels.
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

const demoDir = join(libretuneDashboards, 'label-pictogram');
const demoDash = join(demoDir, 'label-pictogram.ltdash');
const demoGauges = join(demoDir, 'gauges');

const local = JSON.parse(readFileSync(join(here, 'format-fixture.gdash'), 'utf8'));
const dash = JSON.parse(readFileSync(demoDash, 'utf8'));

// One file per gauge, in the name order the desktop's library exports.
const gauges = readdirSync(demoGauges)
  .filter((name) => name.endsWith('.ltgauge'))
  .sort()
  .map((name) => JSON.parse(readFileSync(join(demoGauges, name), 'utf8')));

const catalogue = new Map((local.channels.catalogue ?? []).map((entry) => [entry.name, entry]));
const entry = catalogue.get('coolant');
if (!entry) throw new Error('format-fixture has no "coolant" channel to carry');

const bundle = {
  kind: 'gdash',
  format_version: 2,
  min_reader: 2,
  dashboard_id: 'label-pictogram',
  exported_at: '2026-12-14T00:00:00Z',
  exporter: { app: 'LibreTune', version: 'label-pictogram-fixture' },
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
    entries: [entry],
  },
};

const out = join(here, 'label-pictogram.gdash');
writeFileSync(out, `${JSON.stringify(bundle, null, 2)}\n`, 'utf8');
console.log(
  `wrote ${out} (${readFileSync(out).length} bytes): ` +
    `${gauges.length} gauge(s), ${bundle.channels.entries.length} channel(s)`,
);
