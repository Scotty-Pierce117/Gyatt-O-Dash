/**
 * The WebView side of the gauge surface.
 *
 * Contract with Kotlin:
 *   - the bundle is fetched from `/bundle.gdash` (intercepted on the native side),
 *   - `GyattBridge.report(message)` surfaces anything that went wrong, on screen
 *     as well as in logcat, because a phone in a car has no adb,
 *   - `GyattBridge.loaded(pageCount)` tells Kotlin the surface is live, which is
 *     when it captures the thumbnail,
 *   - `GyattBridge.showChrome()` asks for the Back / name / orientation bar on a
 *     downward swipe.
 *
 * Everything under `window.GyattHost` is the seam #9 uses to push channel values
 * instead of the test signal.
 */
(function () {
  'use strict';

  var MAX_DPR = 2;            // ADR 0001: memory beats sharpness past 2x
  var SWEEP_PERIOD_MS = 8000; // one full min -> max -> min sweep
  var SWITCH_PERIOD_MS = 3600; // one on state plus one off state
  var SWEEP_DWELL = 0.12;     // fraction of the sweep resting at each end
  var GOLDEN = 0.6180339887498949; // spaces switch phases evenly
  var MIN_SCALE = 0.25;
  var MAX_SCALE = 4;

  var state = {
    bundle: null,
    pages: [],                // [{ wrap, items: [{ box, host, layout }] }]
    page: 0,
    clock: 0,
    startedAt: 0,
    values: {},               // lowercased channel name -> number (ECU channels)
    deviceValues: {},         // lowercased channel name -> number (phone sensors)
    mode: 'test',
    testSignal: true,         // user toggle; ignored while the link is Live
    scale: 'fill',            // 'fill' stretches to the screen, 'fit' letterboxes
    overrides: { pages: {} }, // phone-side instance patches, keyed by page + gauge_ref
    editMode: false,
    frameRate: null,          // null = the display's own rate; otherwise a cap
    lastFrameAt: 0,           // timestamp of the last drawn frame
    ready: false,
  };

  function report(kind, message) {
    var text = kind + ': ' + message;
    try {
      if (window.GyattBridge && window.GyattBridge.report) window.GyattBridge.report(text);
    } catch (e) { /* bridge unavailable in a plain browser */ }
    if (kind === 'error') {
      var box = document.getElementById('error');
      if (box) { box.style.display = 'block'; box.textContent += text + '\n'; }
    }
    return false;
  }

  function el(tag, cls) {
    var node = document.createElement(tag);
    if (cls) node.className = cls;
    return node;
  }

  function dpr() {
    return Math.min(window.devicePixelRatio || 1, MAX_DPR);
  }

  function rangeOf(gauge) {
    var r = gauge && gauge.data && gauge.data.range;
    if (!r || typeof r.min !== 'number' || typeof r.max !== 'number') return { min: 0, max: 1 };
    return r;
  }

  function isFullPage(layout) {
    var l = layout || {};
    return (l.w || 0) >= 0.99 && (l.h || 0) >= 0.99;
  }

  /** Channel lookup is case-insensitive and trims, matching the desktop. */
  function normalizeChannel(name) {
    return String(name == null ? '' : name).trim().toLowerCase();
  }

  /** Every name one channel reference accepts, primary first, without repeats. */
  function channelNames(channel, fallbacks) {
    var names = [channel].concat(fallbacks || []).map(normalizeChannel);
    return names.filter(function (name, index) {
      return name.length > 0 && names.indexOf(name) === index;
    });
  }

  function isIndicator(gauge) {
    return !!(gauge.renderer && gauge.renderer.id === 'led');
  }

  function finiteNumber(value) {
    return typeof value === 'number' && isFinite(value);
  }

  /** The host's lamp rule, reproduced so the demo can pick two opposing values. */
  function matchesRule(raw, rule) {
    var threshold = rule.value ?? 0;
    var base;
    switch (rule.op) {
      case 'truthy': base = raw !== 0; break;
      case 'gt': base = raw > threshold; break;
      case 'gte': base = raw >= threshold; break;
      case 'lt': base = raw < threshold; break;
      case 'lte': base = raw <= threshold; break;
      case 'eq': base = raw === threshold; break;
      case 'neq': base = raw !== threshold; break;
      default: base = raw !== 0;
    }
    return rule.invert === true ? !base : base;
  }

  /**
   * Two values that put a lamp into opposite states.
   *
   * A switch (`truthy`) alternates 0/1. A threshold lamp uses the range ends
   * whenever the threshold sits between them; a rule that no value in range
   * can flip is stepped just past its threshold instead.
   */
  function switchLevels(gauge) {
    var range = rangeOf(gauge);
    var lo = range.min;
    var hi = range.max;
    var rule = gauge.data && gauge.data.on_when;

    // No rule keeps the host's historical behaviour: lit above the midpoint.
    if (!rule) return { on: hi, off: lo };
    if (rule.op === 'truthy') return rule.invert ? { on: 0, off: 1 } : { on: 1, off: 0 };

    var span = Math.abs(hi - lo) || Math.max(Math.abs(rule.value ?? 0), 1);
    var margin = Math.max(span * 0.1, 0.5);
    var threshold = rule.value ?? 0;

    if (rule.op === 'eq' || rule.op === 'neq') {
      // A sweep would only graze an exact equality for a frame or two; step
      // off it instead, so the lamp has two visible states.
      var offThreshold = threshold === hi ? hi - margin : threshold + margin;
      var lit = rule.op === 'eq' ? threshold : offThreshold;
      var dark = rule.op === 'eq' ? offThreshold : threshold;
      return rule.invert ? { on: dark, off: lit } : { on: lit, off: dark };
    }

    var atLo = matchesRule(lo, rule);
    var atHi = matchesRule(hi, rule);
    if (atLo !== atHi) return atLo ? { on: lo, off: hi } : { on: hi, off: lo };

    var above = threshold + margin;
    var below = threshold - margin;
    var on = matchesRule(above, rule) ? above : below;
    return { on: on, off: on === above ? below : above };
  }

  /** One gauge's interest in a channel: its primary binding or one of its inputs. */
  function channelMember(gauge, range, indicator) {
    return { gauge: gauge, range: range || rangeOf(gauge), indicator: !!indicator };
  }

  /**
   * Build one plan per channel group.
   *
   * Only an all-indicator channel alternates as a switch; as soon as one gauge
   * displays the channel, the value sweeps the union of the displayed ranges,
   * so two gauges on one channel always read the same number.
   */
  function planChannel(members, phaseMs) {
    var displays = members.filter(function (member) { return !member.indicator; });

    if (displays.length === 0) {
      // One rule drives every lamp on the channel; the first is representative.
      var levels = switchLevels(members[0].gauge);
      return { kind: 'switch', on: levels.on, off: levels.off, phaseMs: phaseMs };
    }

    var min = Infinity;
    var max = -Infinity;
    displays.forEach(function (member) {
      var range = member.range || {};
      if (!finiteNumber(range.min) || !finiteNumber(range.max)) return;
      if (range.min < min) min = range.min;
      if (range.max > max) max = range.max;
    });

    // A degenerate range cannot sweep; hold the only value there is.
    if (!finiteNumber(min) || !finiteNumber(max) || max <= min) {
      return { kind: 'constant', value: finiteNumber(min) ? min : 0 };
    }
    return { kind: 'sweep', min: min, max: max };
  }

  /** Where the sweep sits (0 = min, 1 = max) at a 0..1 position in the cycle. */
  function sweepPosition(phase) {
    var travel = 0.5 - SWEEP_DWELL;
    if (phase < SWEEP_DWELL) return 0;
    if (phase < 0.5) return (phase - SWEEP_DWELL) / travel;
    if (phase < 0.5 + SWEEP_DWELL) return 1;
    return 1 - (phase - 0.5 - SWEEP_DWELL) / travel;
  }

  /** Sample a plan at the host clock, deterministically. */
  function samplePlan(plan, nowMs) {
    var t = finiteNumber(nowMs) && nowMs > 0 ? nowMs : 0;

    if (plan.kind === 'constant') return plan.value;
    if (plan.kind === 'sweep') {
      var phase = (t % SWEEP_PERIOD_MS) / SWEEP_PERIOD_MS;
      return plan.min + sweepPosition(phase) * (plan.max - plan.min);
    }
    var switchPhase = (t + plan.phaseMs) % SWITCH_PERIOD_MS;
    return switchPhase < SWITCH_PERIOD_MS / 2 ? plan.on : plan.off;
  }

  /**
   * Union-find over channel names plus fallbacks, so "the same quantity under
   * a different name" ends up in one plan. Each channel reference (the primary
   * binding and each named input) is unioned separately: a gauge's primary and
   * its RPM input are different quantities even though they share a gauge.
   */
  function createTestPlans(gauges) {
    var parent = Object.create(null);
    var groups = Object.create(null);
    var roots = [];
    var plans = Object.create(null);

    function find(name) {
      var root = name;
      while (parent[root] !== undefined && parent[root] !== root) root = parent[root];
      var cursor = name;
      while (parent[cursor] !== undefined && parent[cursor] !== root) {
        var next = parent[cursor];
        parent[cursor] = root;
        cursor = next;
      }
      return root;
    }

    function union(a, b) {
      var rootA = find(a);
      var rootB = find(b);
      if (rootA !== rootB) parent[rootB] = rootA;
    }

    function ensure(name) {
      if (parent[name] === undefined) parent[name] = name;
    }

    gauges.forEach(function (gauge) {
      var data = gauge.data || {};
      var refs = [channelNames(data.channel, data.fallbacks)];
      var inputs = data.inputs || {};
      Object.keys(inputs).forEach(function (name) {
        var input = inputs[name] || {};
        refs.push(channelNames(input.channel, input.fallbacks));
      });
      refs.forEach(function (names) {
        if (!names.length) return;
        names.forEach(ensure);
        for (var i = 1; i < names.length; i += 1) union(names[0], names[i]);
      });
    });

    function addMember(name, member) {
      if (!name) return;
      var root = find(name);
      if (!groups[root]) {
        groups[root] = [];
        roots.push(root);
      }
      groups[root].push(member);
    }

    gauges.forEach(function (gauge) {
      var data = gauge.data || {};
      var key = normalizeChannel(data.channel);
      if (key) addMember(key, channelMember(gauge, data.range, isIndicator(gauge)));

      var inputs = data.inputs || {};
      Object.keys(inputs).forEach(function (name) {
        var input = inputs[name] || {};
        var inputKey = normalizeChannel(input.channel);
        if (inputKey) addMember(inputKey, channelMember(gauge, input.range, false));
      });
    });

    var index = 0;
    roots.forEach(function (root) {
      var phaseMs = Math.floor(((index * GOLDEN) % 1) * SWITCH_PERIOD_MS);
      plans[root] = planChannel(groups[root], phaseMs);
      index += 1;
    });

    return {
      primary: function (gauge) {
        var key = normalizeChannel(gauge.data && gauge.data.channel);
        return key ? plans[find(key)] : undefined;
      },
      input: function (gauge, name) {
        var input = gauge.data && gauge.data.inputs && gauge.data.inputs[name];
        var key = input ? normalizeChannel(input.channel) : '';
        return key ? plans[find(key)] : undefined;
      },
      names: channelNames,
    };
  }

  /** The first live value among a set of names (ECU first, then device sensors). */
  function liveChannelValue(names) {
    for (var i = 0; i < names.length; i += 1) {
      var value = channelValue(names[i]);
      if (typeof value === 'number') return value;
    }
    return undefined;
  }

  function makeValueProvider(gauge, plans) {
    if (state.mode === 'channels' || !state.testSignal) return null;
    var data = gauge.data || {};
    var plan = plans.primary(gauge);
    var names = plans.names(data.channel, data.fallbacks);
    // A live value wins even in test mode: the phone's own sensors (compass,
    // G-meter) animate while every ECU channel sweeps.
    return function () {
      var live = liveChannelValue(names);
      if (typeof live === 'number') return live;
      return plan ? samplePlan(plan, state.clock) : undefined;
    };
  }

  function makeInputProvider(gauge, plans) {
    if (state.mode === 'channels' || !state.testSignal) return null;
    var inputs = (gauge.data && gauge.data.inputs) || {};
    var signals = {};
    var names = {};
    Object.keys(inputs).forEach(function (name) {
      var def = inputs[name] || {};
      var plan = plans.input(gauge, name);
      if (plan) signals[name] = plan;
      names[name] = plans.names(def.channel, def.fallbacks);
    });
    return function (name) {
      var live = liveChannelValue(names[name] || []);
      if (typeof live === 'number') return live;
      var plan = signals[name];
      return plan ? samplePlan(plan, state.clock) : undefined;
    };
  }

  /** A live channel value from the ECU, or from a device sensor, or undefined. */
  function channelValue(name) {
    var key = normalizeChannel(name);
    var v = state.values[key];
    if (typeof v === 'number') return v;
    var d = state.deviceValues[key];
    return typeof d === 'number' ? d : undefined;
  }

  function channelSource() {
    return {
      getValue: function (name) {
        return channelValue(name);
      },
    };
  }

  /**
   * Runs a custom painter in-process.
   *
   * The engine's default runner spawns a Worker from `import.meta.url`, which
   * cannot exist in a bundled IIFE — every custom painter silently fell back to
   * the generic renderer, which is why the Z31 shell, lamps and tach graph drew
   * as text and boxes. Painters draw into a RecordingSink; the host replays the
   * ops onto the canvas.
   */
  function createSandboxRunner(source) {
    if (window.GaugeCore && GaugeCore.validatePainterSource) {
      var check = GaugeCore.validatePainterSource(source);
      if (!check.ok) {
        var first = (check.diagnostics && check.diagnostics[0]) || {};
        report('error', 'painter rejected: ' + (first.message || 'validation failed'));
        throw new Error('painter rejected by the sandbox validator');
      }
    }

    var fns = new Function(
      source +
        '\n;return {' +
        ' drawStatic: typeof drawStatic === "function" ? drawStatic : undefined,' +
        ' drawDynamic: typeof drawDynamic === "function" ? drawDynamic : undefined' +
        ' };',
    )();
    if (!fns.drawStatic && !fns.drawDynamic) {
      throw new Error('painter defines neither drawStatic nor drawDynamic');
    }

    function run(fn, frame) {
      return new Promise(function (resolve) {
        if (!fn) return resolve([]);
        var sink = new GaugeCore.RecordingSink();
        try {
          // Same ctx shape the worker hands a painter: frame fields + sink.
          fn(Object.assign({}, frame, { sink: sink }));
          resolve(sink.getOps());
        } catch (e) {
          report('error', 'painter: ' + (e && e.message ? e.message : e));
          resolve([]);
        }
      });
    }

    return {
      renderStatic: function (frame) { return run(fns.drawStatic, frame); },
      renderDynamic: function (frame) { return run(fns.drawDynamic, frame); },
      dispose: function () {},
    };
  }

  // --- layout ---------------------------------------------------------------

  /**
   * The union of the items that are not full-page backgrounds.
   *
   * A cluster shell spans the page but draws its binnacle in a band, so the
   * shell is useless for measuring; the instruments are what define the content.
   */
  function contentBox(items) {
    var x0 = 1, y0 = 1, x1 = 0, y1 = 0, any = false;
    items.forEach(function (entry) {
      if (entry.full) return;
      var l = entry.layout || {};
      var x = typeof l.x === 'number' ? l.x : 0;
      var y = typeof l.y === 'number' ? l.y : 0;
      var w = typeof l.w === 'number' ? l.w : 0;
      var h = typeof l.h === 'number' ? l.h : 0;
      x0 = Math.min(x0, x);
      y0 = Math.min(y0, y);
      x1 = Math.max(x1, x + w);
      y1 = Math.max(y1, y + h);
      any = true;
    });
    if (!any || x1 <= x0 || y1 <= y0) return { x0: 0, y0: 0, w: 1, h: 1 };
    return { x0: x0, y0: y0, w: x1 - x0, h: y1 - y0 };
  }

  function clamp(value) {
    return Math.min(MAX_SCALE, Math.max(MIN_SCALE, value));
  }

  /**
   * Maps the content box onto the screen and repositions every item — including
   * the full-page shell, so artwork and instruments stay registered.
   *
   * `fill` scales x and y independently (the cluster is much wider than a phone
   * screen, so filling without cropping means stretching); `fit` scales both by
   * the smaller ratio and letterboxes. Either way the item boxes are resized
   * before the canvases are measured, so each gauge renders at its final pixel
   * size instead of being a scaled bitmap.
   */
  function applyLayout() {
    var stage = document.getElementById('stage');
    var stageW = stage.clientWidth || 1;
    var stageH = stage.clientHeight || 1;

    state.pages.forEach(function (page) {
      var box = contentBox(page.items);
      var sx;
      var sy;
      var ox;
      var oy;

      if (state.scale === 'fit') {
        var s = clamp(Math.min(stageW / (box.w * stageW), stageH / (box.h * stageH)));
        sx = s;
        sy = s;
        ox = (1 - box.w * s) / 2 - box.x0 * s;
        oy = (1 - box.h * s) / 2 - box.y0 * s;
      } else {
        sx = clamp(1 / box.w);
        sy = clamp(1 / box.h);
        ox = -box.x0 * sx;
        oy = -box.y0 * sy;
      }

      page.items.forEach(function (entry) {
        var l = entry.layout || {};
        entry.box.style.left = ((l.x || 0) * sx + ox) * 100 + '%';
        entry.box.style.top = ((l.y || 0) * sy + oy) * 100 + '%';
        entry.box.style.width = (l.w || 0) * sx * 100 + '%';
        entry.box.style.height = (l.h || 0) * sy * 100 + '%';
      });
    });

    resizeAll();
    publishInstances();
  }

  function resizeAll() {
    state.pages.forEach(function (page) {
      page.items.forEach(function (entry) {
        var w = entry.box.clientWidth;
        var h = entry.box.clientHeight;
        if (w > 0 && h > 0) entry.host.resize(w, h, dpr());
      });
    });
  }

  // --- overrides ------------------------------------------------------------

  /** The six gauge-core presets, resolved from the engine rather than copied. */
  function presetSpec(name) {
    var presets = (window.GaugeCore && GaugeCore.FEEL_PRESETS) || [];
    for (var i = 0; i < presets.length; i += 1) {
      if (presets[i].id === name) return presets[i].spec;
    }
    return null;
  }

  function patchFor(pageId, gaugeRef) {
    var pages = (state.overrides && state.overrides.pages) || {};
    var page = pageId == null ? null : pages[pageId];
    return page ? page[gaugeRef] : null;
  }

  /**
   * One instance with its phone-side patch merged in, leaving the bundle object
   * itself alone so a reset can rebuild from the authored dashboard.
   */
  function applyInstancePatch(item, patch) {
    if (!patch) return item;
    var next = {};
    Object.keys(item).forEach(function (key) { next[key] = item[key]; });

    if (patch.layout) {
      var base = item.layout || { x: 0, y: 0, w: 1, h: 1 };
      var layout = { x: base.x, y: base.y, w: base.w, h: base.h };
      ['x', 'y', 'w', 'h'].forEach(function (key) {
        if (typeof patch.layout[key] === 'number') layout[key] = patch.layout[key];
      });
      next.layout = layout;
    }
    if (typeof patch.z === 'number') next.z = patch.z;
    if (typeof patch.channel === 'string' && patch.channel) {
      next.channel_override = patch.channel;
    }
    if (patch.motion && typeof patch.motion.preset === 'string') {
      var spec = presetSpec(patch.motion.preset);
      if (spec) {
        // `preset` names what the user chose; the spec fields are what the
        // engine's motion layer merges (it ignores the name).
        var motion = { preset: patch.motion.preset };
        Object.keys(spec).forEach(function (key) { motion[key] = spec[key]; });
        next.motion_overrides = motion;
      }
    }
    return next;
  }

  function normalizeOverrides(input) {
    var value = input;
    if (typeof input === 'string') {
      if (!input.trim()) return { pages: {} };
      try {
        value = JSON.parse(input);
      } catch (e) {
        report('error', 'overrides: ' + (e && e.message ? e.message : e));
        return { pages: {} };
      }
    }
    if (!value || typeof value !== 'object') return { pages: {} };
    if (!value.pages || typeof value.pages !== 'object') return { pages: {} };
    return value;
  }

  /** Only channel and motion changes need a new GaugeHost; geometry does not. */
  function bindingSignature(overrides) {
    var pages = (overrides && overrides.pages) || {};
    var out = [];
    Object.keys(pages).sort().forEach(function (pageId) {
      var page = pages[pageId] || {};
      Object.keys(page).sort().forEach(function (gaugeRef) {
        var patch = page[gaugeRef] || {};
        var preset = patch.motion && patch.motion.preset ? patch.motion.preset : '';
        if (patch.channel || preset) {
          out.push([pageId, gaugeRef, patch.channel || '', preset]);
        }
      });
    });
    return JSON.stringify(out);
  }

  /** Re-derives every entry's rect from the authored item plus the patch. */
  function updateEntryLayouts() {
    state.pages.forEach(function (page) {
      page.items.forEach(function (entry) {
        var item = applyInstancePatch(entry.rawItem, patchFor(entry.pageId, entry.gaugeRef));
        entry.item = item;
        entry.layout = item.layout || { x: 0, y: 0, w: 1, h: 1 };
        entry.full = isFullPage(entry.layout);
        entry.z = typeof item.z === 'number' ? item.z : 0;
        entry.box.style.zIndex = String(entry.z);
      });
    });
  }

  function currentInstances() {
    var page = state.pages[state.page];
    var stage = document.getElementById('stage');
    if (!page || !stage || typeof stage.getBoundingClientRect !== 'function') return [];
    var bounds = stage.getBoundingClientRect();
    var width = bounds.width || stage.clientWidth || 1;
    var height = bounds.height || stage.clientHeight || 1;
    var out = [];
    page.items.forEach(function (entry) {
      if (typeof entry.box.getBoundingClientRect !== 'function') return;
      var rect = entry.box.getBoundingClientRect();
      out.push({
        page_id: entry.pageId,
        gauge_ref: entry.gaugeRef,
        z: entry.z,
        layout: {
          x: entry.layout.x,
          y: entry.layout.y,
          w: entry.layout.w,
          h: entry.layout.h,
        },
        screen: {
          x: (rect.left - bounds.left) / width,
          y: (rect.top - bounds.top) / height,
          w: rect.width / width,
          h: rect.height / height,
        },
      });
    });
    return out;
  }

  /** Pushes the current page's instance rects for the Compose edit overlay. */
  function publishInstances() {
    if (!window.GyattBridge || !window.GyattBridge.instances) return;
    try {
      window.GyattBridge.instances(JSON.stringify(currentInstances()));
    } catch (e) { /* the bridge can go away with the view */ }
  }

  /**
   * The edit seam: merge the phone's sparse patches and re-render.
   *
   * Layout-only changes reposition the existing boxes and re-run `applyLayout`;
   * a channel or motion change rebuilds the hosts so the static layer and the
   * motion layer are constructed from the merged instance.
   */
  function applyOverrides(input) {
    var next = normalizeOverrides(input);
    var previous = state.overrides || { pages: {} };
    var changedBindings = bindingSignature(previous) !== bindingSignature(next);
    state.overrides = next;
    if (!state.bundle || !state.ready) return;

    if (changedBindings) {
      buildHosts(state.bundle);
      return;
    }
    updateEntryLayouts();
    applyLayout();
  }

  // --- fonts ----------------------------------------------------------------

  /**
   * ADR 0001: embedded fonts are decoded before the first static paint, or the
   * first frame is drawn with fallback metrics.
   *
   * Every gauge may carry subset faces in `assets.fonts`; a style's FontRef
   * matches one by family and modulation. Registration is fail-open: a face
   * that will not decode is reported and the engine falls back to the system
   * font, and a decode that outlives FONT_TIMEOUT_MS never holds up the dash —
   * the face is picked up by a static-layer rebuild when it finally lands.
   */
  var FONT_TIMEOUT_MS = 3000;

  /** The distinct faces the bundle embeds, in gauge order. */
  function bundleFonts(bundle) {
    var seen = Object.create(null);
    var fonts = [];
    (bundle.gauges || []).forEach(function (gauge) {
      var list = (gauge.assets && gauge.assets.fonts) || [];
      list.forEach(function (asset) {
        if (!asset || !asset.family) return;
        if (typeof asset.data !== 'string' || !asset.data) {
          report('error', 'font ' + asset.family + ': no embedded data');
          return;
        }
        var key = asset.family + '|' +
          (asset.weight == null ? '' : asset.weight) + '|' +
          (asset.italic ? 'i' : '');
        if (seen[key]) return;
        seen[key] = true;
        fonts.push(asset);
      });
    });
    return fonts;
  }

  function faceFailed(family, error) {
    report('error', 'font ' + family + ': ' + (error && error.message ? error.message : error));
    return false;
  }

  /** Builds, registers and loads one face; resolves false when it cannot decode. */
  function registerFace(asset) {
    var face;
    try {
      face = new FontFace(asset.family, 'data:font/ttf;base64,' + asset.data, {
        weight: asset.weight == null ? 'normal' : String(asset.weight),
        style: asset.italic ? 'italic' : 'normal',
      });
      document.fonts.add(face);
    } catch (e) {
      return Promise.resolve(faceFailed(asset.family, e));
    }
    return face.load().then(function () { return true; }, function (e) {
      return faceFailed(asset.family, e);
    });
  }

  /**
   * Registers every embedded face and resolves once they have settled.
   * Returns null when there is nothing to load, so a bundle without fonts
   * keeps the first paint's current timing.
   */
  function registerBundleFonts(bundle) {
    var assets = bundleFonts(bundle);
    if (assets.length === 0) return null;
    if (typeof FontFace !== 'function' || !document.fonts || !document.fonts.add) {
      report('error', 'fonts: FontFace is unavailable; using the system fallback');
      return null;
    }
    return Promise.all(assets.map(registerFace)).then(function () { return true; });
  }

  /** Resolves 'timeout' when `promise` is still pending after `ms`. */
  function withTimeout(promise, ms) {
    return new Promise(function (resolve) {
      var timer = setTimeout(function () { resolve('timeout'); }, ms);
      promise.then(function (value) {
        clearTimeout(timer);
        resolve(value);
      });
    });
  }

  /** Repaints the static layer so a late face reaches the next frame's metrics. */
  function invalidateStatics() {
    state.pages.forEach(function (page) {
      page.items.forEach(function (entry) {
        if (entry.host && entry.host.invalidateStatic) entry.host.invalidateStatic();
      });
    });
  }

  // --- build ----------------------------------------------------------------

  function buildHosts(bundle) {
    var stage = document.getElementById('stage');
    stage.innerHTML = '';
    var previousPage = state.page;
    state.pages = [];
    state.page = 0;

    var gauges = {};
    (bundle.gauges || []).forEach(function (g) { gauges[g.id] = g; });
    var plans = createTestPlans(bundle.gauges || []);

    var pages = (bundle.dash && bundle.dash.pages) || [];

    pages.forEach(function (page, index) {
      var wrap = el('div', 'page');
      wrap.style.display = index === 0 ? 'block' : 'none';
      stage.appendChild(wrap);

      var items = [];
      (page.items || []).forEach(function (rawItem) {
        var item = applyInstancePatch(rawItem, patchFor(page.id, rawItem.gauge_ref));
        var gauge = gauges[item.gauge_ref];
        var box = el('div', 'gauge');
        wrap.appendChild(box);

        var layout = item.layout || { x: 0, y: 0, w: 1, h: 1 };
        var z = typeof item.z === 'number' ? item.z : 0;
        box.style.zIndex = String(z);
        var entry = {
          box: box,
          layout: layout,
          full: isFullPage(layout),
          host: null,
          rawItem: rawItem,
          item: item,
          pageId: page.id,
          gaugeRef: item.gauge_ref,
          z: z,
        };

        if (!gauge) {
          box.textContent = 'missing gauge: ' + item.gauge_ref;
          box.style.color = '#f88';
          box.style.font = '12px monospace';
          report('error', 'instance references missing gauge ' + item.gauge_ref);
          items.push(entry);
          return;
        }

        var canvas = document.createElement('canvas');
        box.appendChild(canvas);

        try {
          var host = new GaugeCore.GaugeHost({
            canvas: canvas,
            gauge: gauge,
            dashboardDefaults: (bundle.dash && bundle.dash.defaults) || null,
            instance: item,
            valueProvider: makeValueProvider(gauge, plans),
            inputValueProvider: makeInputProvider(gauge, plans),
            channelSource: channelSource(),
            createSandboxRunner: createSandboxRunner,
            createStaticCanvas: function (w, h) {
              var c = document.createElement('canvas');
              c.width = w;
              c.height = h;
              return c;
            },
          });
          entry.host = host;
          items.push(entry);
        } catch (e) {
          report('error', 'gauge ' + item.gauge_ref + ': ' + (e && e.message ? e.message : e));
        }
      });

      state.pages.push({
        wrap: wrap,
        pageId: page.id,
        items: items.filter(function (i) { return i.host; }),
      });
    });

    if (pages.length === 0) report('error', 'the bundle has no pages');

    // A preset or binding rebuild must not throw the user back to page one.
    // Lay out every page first so the kept page has real box styles.
    applyLayout();
    var keep = Math.min(previousPage, Math.max(0, state.pages.length - 1));
    if (keep > 0) setPage(keep);
  }

  // --- frame loop -----------------------------------------------------------

  /**
   * The frame gate: true when a frame stamped `nowMs` should be drawn at `fps`.
   *
   * `null` (the display's own rate) passes every frame. A cap skips only the
   * rAF ticks that arrive less than one period after the last drawn frame, so
   * the display still drives the clock and 30 fps on a 60 Hz panel draws every
   * other tick. The 1 ms tolerance absorbs the display's fractional period,
   * which would otherwise turn two 16.7 ms ticks into a skipped period.
   */
  function frameGate(nowMs, lastMs, fps) {
    if (typeof fps !== 'number' || !isFinite(fps) || fps <= 0) return true;
    if (!lastMs || nowMs <= lastMs) return true;
    return nowMs - lastMs >= 1000 / fps - 1;
  }

  function frame(now) {
    if (!frameGate(now, state.lastFrameAt, state.frameRate)) {
      window.requestAnimationFrame(frame);
      return;
    }
    state.lastFrameAt = now;

    if (!state.startedAt) state.startedAt = now;
    state.clock = now - state.startedAt;

    var page = state.pages[state.page];
    if (page) {
      page.items.forEach(function (entry) {
        try { entry.host.render(state.clock); } catch (e) { report('error', 'render: ' + e.message); }
      });
    }
    window.requestAnimationFrame(frame);
  }

  function setPage(index) {
    if (!state.pages.length) return;
    var next = ((index % state.pages.length) + state.pages.length) % state.pages.length;
    state.pages.forEach(function (p, i) { p.wrap.style.display = i === next ? 'block' : 'none'; });
    state.page = next;
    resizeAll();
    publishInstances();
  }

  // --- input ----------------------------------------------------------------

  function bindInput() {
    var stage = document.getElementById('stage');
    var start = null;

    stage.addEventListener('pointerdown', function (e) {
      if (state.editMode) return;
      start = { x: e.clientX, y: e.clientY };
    });
    stage.addEventListener('pointercancel', function () { start = null; });

    stage.addEventListener('pointerup', function (e) {
      if (state.editMode || !start) return;
      var dx = e.clientX - start.x;
      var dy = e.clientY - start.y;
      start = null;

      // Swipe down asks the shell to reveal its chrome (Back, name, orientation).
      if (dy > 48 && Math.abs(dy) > Math.abs(dx) * 1.5) {
        try {
          if (window.GyattBridge && window.GyattBridge.showChrome) window.GyattBridge.showChrome();
        } catch (err) { /* no bridge in a plain browser */ }
        return;
      }

      // A tap advances a page; with one page it does nothing.
      if (Math.abs(dx) < 16 && Math.abs(dy) < 16 && state.pages.length > 1) {
        setPage(state.page + 1);
      }
    });

    window.addEventListener('resize', applyLayout);
  }

  // --- boot -----------------------------------------------------------------

  /** Builds the surface and starts the frame loop. */
  function startSurface(bundle) {
    buildHosts(bundle);
    bindInput();
    try {
      if (window.GyattBridge && window.GyattBridge.loaded) {
        window.GyattBridge.loaded(state.pages.length);
      }
    } catch (e) { /* ignore */ }
    state.ready = true;
    window.requestAnimationFrame(frame);
  }

  function boot() {
    fetch('/bundle.gdash', { cache: 'no-store' })
      .then(function (r) {
        if (!r.ok) throw new Error('bundle fetch failed: HTTP ' + r.status);
        return r.json();
      })
      .then(function (bundle) {
        state.bundle = bundle;
        var fonts = registerBundleFonts(bundle);
        if (!fonts) { startSurface(bundle); return; }
        return withTimeout(fonts, FONT_TIMEOUT_MS).then(function (outcome) {
          startSurface(bundle);
          // The decode outlived the guard: repaint static once it lands.
          if (outcome === 'timeout') fonts.then(invalidateStatics);
        });
      })
      .catch(function (e) { report('error', e && e.message ? e.message : String(e)); });
  }

  // The seam #9 uses: replace the test signal with real decoded values.
  window.GyattHost = {
    isReady: function () { return state.ready; },
    pageCount: function () { return state.pages.length; },
    setPage: setPage,
    setMode: function (mode) {
      if (mode !== 'test' && mode !== 'channels') return;
      // A repeated push for the current mode is a no-op. Kotlin re-pushes
      // 'channels' on every Live refresh (twice a second, for the chrome's
      // Hz readout), and buildHosts blanks the stage — a rebuild per push is
      // the gauges flickering for as long as the car is connected.
      if (state.mode === mode) return;
      state.mode = mode;
      if (state.bundle) { buildHosts(state.bundle); }
    },
    /**
     * Turns the synthetic test signal on or off. Off leaves gauges unbound,
     * so the engine parks them at their range minimum; live values still win.
     */
    setTestSignal: function (on) {
      var next = !!on;
      if (state.testSignal === next) return;
      state.testSignal = next;
      if (state.bundle && state.mode === 'test') { buildHosts(state.bundle); }
    },
    /** 'fill' stretches the content to the screen; 'fit' letterboxes it. */
    setScale: function (mode) {
      if (mode !== 'fill' && mode !== 'fit') return;
      state.scale = mode;
      applyLayout();
    },
    /**
     * A cap on how often the loop draws: `fps` (30..the display's rate), or
     * null for the display's own rate. Only the drawing is gated; the display
     * still drives the clock. The next frame after a change draws immediately.
     */
    setFrameRate: function (fps) {
      var next = typeof fps === 'number' && isFinite(fps) && fps > 0 ? fps : null;
      if (state.frameRate === next) return;
      state.frameRate = next;
      state.lastFrameAt = 0;
    },
    /** While editing, the WebView must not advance pages or reveal chrome. */
    setEditMode: function (on) {
      state.editMode = !!on;
      publishInstances();
    },
    /**
     * The phone's sparse per-instance patches as JSON (or an object). Safe to
     * call before the bundle lands: the build then uses them from the start.
     */
    applyOverrides: applyOverrides,
    /** The current page's instance rects, for the native edit overlay. */
    instances: currentInstances,
    /** JSON object of channel name -> number; names are matched case-insensitively. */
    pushValues: function (values) {
      if (!values) return;
      Object.keys(values).forEach(function (k) {
        state.values[String(k).toLowerCase()] = values[k];
      });
    },
    replaceValues: function (values) {
      state.values = {};
      if (values) {
        Object.keys(values).forEach(function (k) {
          state.values[String(k).toLowerCase()] = values[k];
        });
      }
    },
    /**
     * Device-sensor channels (compass bearing, G-meter). Kept apart from the
     * ECU stream so an ECU tick's replaceValues never wipes them, and so the
     * sensors can animate while the link is down.
     */
    setDeviceValues: function (values) {
      state.deviceValues = {};
      if (values) {
        Object.keys(values).forEach(function (k) {
          state.deviceValues[String(k).toLowerCase()] = values[k];
        });
      }
    },
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
