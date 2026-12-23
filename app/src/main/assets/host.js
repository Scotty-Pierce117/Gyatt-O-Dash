/**
 * The WebView side of the gauge surface.
 *
 * Contract with Kotlin:
 *   - the bundle is fetched from `/bundle.gdash` (intercepted on the native side);
 *     its `dash` object is the live document the phone edits (ADR 0004),
 *   - Kotlin pushes the current dash document with `GyattHost.setDash` when the
 *     surface loads and after every completed edit — there is no patch layer.
 *     During a buffered edit session (issue #62) the pushed document is the
 *     session buffer; the host neither knows nor cares where it came from,
 *   - a drag preview is geometry only: `GyattHost.setLayouts` repositions the
 *     boxes that are already built, so a touch move never re-sends the document
 *     (and its multi-megabyte background asset),
 *   - a gauge document the phone edited (its display range or units) arrives
 *     through `GyattHost.setGauges`, which replaces the bundle's gauge of that
 *     id by value and rebuilds the host it is drawn by; a gauge document the
 *     bundle does not carry yet (the palette added one, issue #65) is appended
 *     to the bundle, and the instance that names it arrives with the next
 *     `setDash`,
 *   - `GyattBridge.report(message)` surfaces anything that went wrong, on screen
 *     as well as in logcat, because a phone in a car has no adb,
 *   - `GyattBridge.loaded(pageCount)` tells Kotlin the surface is live,
 *   - `GyattHost.prepareThumbnail()` puts the host into the deterministic
 *     thumbnail pose (issue #104: page 0, normal mode, test signal on, frozen
 *     representative sample) and reports `info: thumbnail-ready` once fonts
 *     and several rendered frames have settled,
 *   - `GyattBridge.report('info: first-painted')` fires once after the first
 *     frame renders a page, so native preview/staged surfaces can hold a
 *     themed loading placeholder until the dashboard has actually painted.
 *     `preview.js` reports the same token after its first sized gauge frame
 *     (see `FirstPaintGate.FIRST_PAINT_REPORT`).
 *   - `GyattBridge.showChrome()` asks for the Back / name / orientation bar on a
 *     downward swipe,
 *   - `GyattHost.setSafeInset(top)` pushes the top system inset in CSS pixels
 *     (issue #67): a swipe originating inside that Android-owned region never
 *     opens app chrome; a canvas-origin swipe behaves as before,
 *   - `GyattHost.clearValues()` drops retained ECU values on link loss and
 *     `GyattHost.setDataStale(stale)` drives the engine's stale contract on
 *     every host (including hosts rebuilt later); `GyattHost.resetTelltales()`
 *     clears every live host's volatile peak/min telltales.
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
  // Issue #104: library thumbnails freeze the test signal at a representative
  // mid-high sample (not the cold-start minimum, not a peak) so every row's
  // first-page capture is deterministic.
  var THUMBNAIL_CLOCK_MS = 2720;
  var THUMBNAIL_SETTLE_FRAMES = 3;

  /**
   * The reference frame: the Galaxy S26 Ultra's 19.5:9 landscape panel. A
   * bundle without `viewport.aspect` is laid out as if designed for it.
   */
  var DEFAULT_ASPECT = 19.5 / 9;

  var state = {
    bundle: null,
    dash: null,               // the live dash document; wins over bundle.dash
    pages: [],                // [{ wrap, items: [{ box, host, layout }] }]
    page: 0,
    clock: 0,
    startedAt: 0,
    values: {},               // lowercased channel name -> number (ECU channels)
    deviceValues: {},         // lowercased channel name -> number (phone sensors)
    mode: 'test',
    testSignal: false,        // user toggle; off at start, ignored while Live
    dataStale: false,         // link/watchdog stale flag pushed into every GaugeHost
    aspect: DEFAULT_ASPECT,   // the page frame's width / height (ADR 0005)
    aspectPinned: false,      // Kotlin pushed the entry's decoded frame aspect
    editMode: false,
    safeInsetTop: 0,          // top system inset in CSS px; Android owns this zone
    frameRate: null,          // null = the display's own rate; otherwise a cap
    lastFrameAt: 0,           // timestamp of the last drawn frame
    ready: false,
    firstPainted: false,      // first render frame reported through the bridge
    stillClock: null,         // frozen sample for the thumbnail pose; null = live clock
    thumbnailPose: false,     // thumbnail renderer asked for its deterministic frame
    thumbnailFrames: 0,       // rendered frames since the thumbnail pose began
    thumbnailReady: false,    // info: thumbnail-ready reported once
    // A background is warned about once per (page, asset): applyLayout runs at
    // drag rate, and Diag flushes every line it is handed.
    backgroundWarnings: {},
    // Composed data URLs keyed by (page, image id, payload length). A geometry
    // push must not re-trim and re-validate a multi-megabyte base64 string.
    backgroundCache: {},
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

  /**
   * The dashboard's design frame (ADR 0005): `viewport.aspect` when the bundle
   * carries one, else the orientation's panel shape. Every page is laid out
   * as a 0..1 canvas of this aspect.
   */
  function bundleAspect(bundle) {
    var aspect = bundle && bundle.viewport && bundle.viewport.aspect;
    if (finiteNumber(aspect) && aspect > 0) return aspect;
    if (bundle && bundle.orientation === 'portrait') return 9 / 19.5;
    return DEFAULT_ASPECT;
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
   * The page's design frame mapped onto the stage, always fit (ADR 0005 as
   * amended): the frame scales uniformly to the largest rectangle that fits
   * and is centred, leaving letterbox bars when the stage aspect differs. When
   * they match, the frame fills the stage naturally. Nothing here depends on
   * the items.
   */
  function pageFrame(stageW, stageH) {
    var width = stageW > 0 ? stageW : 1;
    var height = stageH > 0 ? stageH : 1;
    var aspect = state.aspect > 0 ? state.aspect : DEFAULT_ASPECT;
    var stageAspect = width / height;
    // One dimension is always the full stage; the other letterboxes.
    var w = stageAspect >= aspect ? aspect / stageAspect : 1;
    var h = stageAspect >= aspect ? 1 : stageAspect / aspect;
    return { x: (1 - w) / 2, y: (1 - h) / 2, w: w, h: h };
  }

  // --- page backgrounds -------------------------------------------------------

  /** MIME for a dashboard image asset kind (the engine's AssetCache mapping). */
  function imageMime(kind) {
    if (kind === 'svg') return 'image/svg+xml';
    if (kind === 'gif') return 'image/gif';
    return 'image/png';
  }

  /** The base64 payload, or null when it cannot safely become a data URL. */
  function base64Payload(value) {
    if (typeof value !== 'string') return null;
    var text = value.trim();
    if (!text || text.length % 4 === 1) return null;
    if (!/^[A-Za-z0-9+/]+={0,2}$/.test(text)) return null;
    return text;
  }

  /** A dashboard-owned image asset by id (`DashFile.assets.images`). */
  function imageAsset(dash, id) {
    if (typeof id !== 'string' || !id) return null;
    var assets = dash && dash.assets;
    var images = assets && assets.images;
    if (!Array.isArray(images)) return null;
    for (var i = 0; i < images.length; i += 1) {
      if (images[i] && images[i].id === id) return images[i];
    }
    return null;
  }

  /**
   * Paints one page's `background` inside its frame (ADR 0005). The colour is
   * the page element's own background (the stage's colour shows when absent);
   * a dashboard image asset becomes a cover-sized data URL behind every gauge.
   * The page's existing `overflow: hidden` is the clip.
   *
   * A missing asset id or an unusable payload is a warning, never a crash: the
   * colour is still drawn and the dash keeps rendering (bundle-v2's
   * "warnings, never fatal"). The warning is remembered per (page, asset)
   * because this runs on every layout, which includes every drag tick.
   */
  function applyPageBackground(page) {
    var wrap = page.wrap;
    var bg = (page.doc && page.doc.background) || {};
    var color = typeof bg.color === 'string' ? bg.color.trim() : '';
    var imageId = typeof bg.image === 'string' ? bg.image : '';

    var url = '';
    if (imageId) {
      var resolved = resolveBackgroundImage(page, imageId);
      if (resolved.url) {
        url = resolved.url;
        // A repaired asset may break again; let that warn once more.
        delete state.backgroundWarnings[String(page.pageId || '?') + '\u0000' + imageId];
      } else {
        warnBackground(page, imageId, resolved.warning);
      }
    }

    // Re-setting the same multi-megabyte CSS string on every tick would make
    // the browser re-parse it; the colour + asset + length is the whole input.
    var key = color + '\u0000' + imageId + '\u0000' + url.length;
    if (page.backgroundKey === key) return;
    page.backgroundKey = key;

    wrap.style.backgroundColor = color;
    wrap.style.backgroundImage = url ? 'url("' + url + '")' : '';
    wrap.style.backgroundSize = 'cover';
    wrap.style.backgroundPosition = 'center';
    wrap.style.backgroundRepeat = 'no-repeat';
  }

  /**
   * The composed data URL for one page's asset, or a warning when it cannot be
   * built. The URL is cached by (page, image id, payload length): a geometry
   * push re-resolves the same asset many times per second.
   */
  function resolveBackgroundImage(page, imageId) {
    var asset = imageAsset(state.dash || {}, imageId);
    if (!asset) {
      return { warning: 'background image "' + imageId + '" is not in the dashboard assets' };
    }
    var rawData = asset.data;
    // `length` is O(1); trimming here would scan the multi-megabyte payload on
    // every drag tick just to look up the cache.
    var length = typeof rawData === 'string' ? rawData.length : 0;
    var key = String(page.pageId) + '\u0000' + imageId + '\u0000' + length;
    var cached = state.backgroundCache[key];
    if (cached) return { url: cached };

    var data = base64Payload(rawData);
    if (!data) {
      return { warning: 'background image "' + imageId + '" has no decodable data' };
    }
    var url = 'data:' + imageMime(asset.kind) + ';base64,' + data;
    // Keep only the active page's composed URL: an old multi-megabyte data URL
    // must not stay resident after a background swap.
    state.backgroundCache = {};
    state.backgroundCache[key] = url;
    return { url: url };
  }

  /**
   * One warning per (page, asset). A later successful resolve clears the pair,
   * so a repaired asset that breaks again warns again.
   */
  function warnBackground(page, imageId, message) {
    var key = String(page.pageId || '?') + '\u0000' + imageId;
    if (state.backgroundWarnings[key]) return;
    state.backgroundWarnings[key] = true;
    report('warning', 'page ' + (page.pageId || '?') + ': ' + message);
  }

  /**
   * Re-resolves page backgrounds from the live document: a page switch, a mode
   * rebuild and a background edit all land here, so a background edit survives
   * `setDash` without a host rebuild.
   *
   * Only the active page is composed (its data URL is built and its
   * `backgroundImage` painted) before it is shown; a hidden page is not
   * painted on a rebuild. A page that has been visited keeps its composed CSS
   * `backgroundImage` on its (hidden) wrapper for the life of the surface —
   * switching away does not clear it — while `backgroundCache` retains only
   * the active page's key (and is dropped when `dash.assets` changes).
   */
  function applyPageBackgrounds() {
    var dash = state.dash || {};
    var byId = {};
    (dash.pages || []).forEach(function (page) {
      if (page && page.id != null) byId[String(page.id)] = page;
    });
    state.pages.forEach(function (page) {
      var doc = byId[String(page.pageId)];
      if (doc) page.doc = doc;
    });
    var active = state.pages[state.page];
    if (active) {
      // Keep only the active page's composed data URL; a visited page's CSS
      // string stays on its wrapper, but its cache entry does not accumulate.
      var prefix = String(active.pageId) + '\u0000';
      Object.keys(state.backgroundCache).forEach(function (key) {
        if (key.indexOf(prefix) !== 0) delete state.backgroundCache[key];
      });
      applyPageBackground(active);
    }
  }


  /**
   * Maps the fixed page frame onto the stage and places every instance
   * relative to the frame (percentages of the page, never of the union of
   * neighbour rects). The frame is always fit uniformly and letterboxed when
   * the stage differs. Moving or resizing one gauge cannot move another
   * (ADR 0005).
   */
  function applyLayout() {
    var stage = document.getElementById('stage');
    var stageW = stage.clientWidth || 1;
    var stageH = stage.clientHeight || 1;
    var frame = pageFrame(stageW, stageH);

    state.pages.forEach(function (page) {
      // The frame is the page: items are placed in it and anything past its
      // edge clips. It never grows to fit its items.
      page.wrap.style.overflow = 'hidden';
      page.wrap.style.left = (frame.x * 100) + '%';
      page.wrap.style.top = (frame.y * 100) + '%';
      page.wrap.style.width = (frame.w * 100) + '%';
      page.wrap.style.height = (frame.h * 100) + '%';

      page.items.forEach(function (entry) {
        var l = entry.layout || {};
        entry.box.style.left = ((l.x || 0) * 100) + '%';
        entry.box.style.top = ((l.y || 0) * 100) + '%';
        entry.box.style.width = ((l.w || 0) * 100) + '%';
        entry.box.style.height = ((l.h || 0) * 100) + '%';
      });
    });

    resizeAll();
    applyPageBackgrounds();
    publishFrame(frame);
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

  // --- the dash document -----------------------------------------------------

  /**
   * The dash document is the source of truth for placement, draw order and
   * bindings (ADR 0004). Kotlin pushes the whole document after every commit
   * or preview; there is no patch layer to merge — the values are already in
   * the document.
   */

  /**
   * A textual id the way the decoder's `Thresholds.text` reads it: primitive
   * content trimmed, with blank/non-primitive/missing values null. Numeric
   * and boolean primitives coerce to their string content.
   */
  function trimmedText(value) {
    if (typeof value === 'string') {
      var text = value.trim();
      return text ? text : null;
    }
    if (typeof value === 'number' && isFinite(value)) return String(value);
    if (typeof value === 'boolean') return String(value);
    return null;
  }

  /**
   * The JSON number a threshold/jitter/range field reads as, matching the
   * decoder's `JsonPrimitive.doubleOrNull` (finite numbers and numeric text).
   * Anything else is absent (null) rather than reaching arithmetic as NaN.
   */
  function finiteDouble(value) {
    if (typeof value === 'number') return isFinite(value) ? value : null;
    if (typeof value === 'string') {
      var text = value.trim();
      if (!text) return null;
      var parsed = Number(text);
      return isFinite(parsed) ? parsed : null;
    }
    return null;
  }

  function isRecord(value) {
    return !!value && typeof value === 'object' && !Array.isArray(value);
  }

  /**
   * Placements indexed by their normalized `(page_id, gauge_ref)` key, each
   * list carrying the placement's normalized `group` hint(s). The decoder's
   * `Thresholds.text` trims both the member ids and the hint/group id, so the
   * engine's group binding must only see members whose placement actually
   * names that group.
   */
  function placementHintsForHost(dash) {
    var placements = Object.create(null);
    var pages = dash && Array.isArray(dash.pages) ? dash.pages : [];
    pages.forEach(function (page) {
      if (!isRecord(page)) return;
      var pageId = trimmedText(page.id);
      if (pageId == null) return;
      var items = Array.isArray(page.items) ? page.items : [];
      items.forEach(function (item) {
        if (!isRecord(item)) return;
        var gaugeRef = trimmedText(item.gauge_ref);
        var hint = trimmedText(item.group);
        if (gaugeRef == null || hint == null) return;
        var key = pageId + '\u0000' + gaugeRef;
        if (!placements[key]) placements[key] = [];
        placements[key].push(hint);
      });
    });
    return placements;
  }

  /**
   * One dash-level group rewritten into the shape the engine can consume
   * without throwing or reading malformed values: a required normalized `id`
   * and `channel`, a member list of objects whose `page_id`/`gauge_ref` are
   * primitives trimmed the way the decoder's `Thresholds.text` reads them
   * (so the engine's exact `===` lookup agrees with `agreedGroupMember`), and
   * only members whose placement's `group` hint names this group id (the
   * engine's lookup has no hint check of its own). Numeric
   * thresholds/jitter/range, text channel and trimmed non-blank fallbacks are
   * normalized; malformed member entries (and a group without an array of
   * members, id or channel) are dropped; valid agreed groups pass through
   * unchanged in key order and values, without touching the document.
   */
  function groupForHost(group, placements) {
    if (!isRecord(group) || !Array.isArray(group.members)) return null;
    var groupId = trimmedText(group.id);
    var channel = trimmedText(group.channel);
    if (groupId == null || channel == null) return null;
    var next = {};
    Object.keys(group).forEach(function (key) {
      var value = group[key];
      if (key === 'id') {
        next[key] = groupId;
      } else if (key === 'channel') {
        next[key] = channel;
      } else if (key === 'fallbacks') {
        if (Array.isArray(value)) {
          var fallbacks = [];
          value.forEach(function (entry) {
            var text = trimmedText(entry);
            if (text != null) fallbacks.push(text);
          });
          next[key] = fallbacks;
        }
      } else if (key === 'range') {
        if (isRecord(value)) {
          var min = finiteDouble(value.min);
          var max = finiteDouble(value.max);
          if (min != null && max != null && min < max) {
            var range = {};
            Object.keys(value).forEach(function (rangeKey) {
              if (rangeKey === 'min') range.min = min;
              else if (rangeKey === 'max') range.max = max;
              else range[rangeKey] = value[rangeKey];
            });
            next[key] = range;
          }
        }
      } else if (key === 'jitter') {
        if (isRecord(value)) {
          var jitter = {};
          Object.keys(value).forEach(function (boundary) {
            if (boundary === 'low_crit' || boundary === 'low_warn' ||
                boundary === 'warn' || boundary === 'crit') {
              var margin = finiteDouble(value[boundary]);
              if (margin != null) jitter[boundary] = margin;
            } else {
              jitter[boundary] = value[boundary];
            }
          });
          next[key] = jitter;
        }
      } else if (key === 'low_crit' || key === 'low_warn' ||
                 key === 'warn' || key === 'crit') {
        var threshold = finiteDouble(value);
        if (threshold != null) next[key] = threshold;
      } else if (key === 'members') {
        var members = [];
        value.forEach(function (entry) {
          if (!isRecord(entry)) return;
          var pageId = trimmedText(entry.page_id);
          var gaugeRef = trimmedText(entry.gauge_ref);
          if (pageId == null || gaugeRef == null) return;
          var placementKey = pageId + '\u0000' + gaugeRef;
          var hints = placements[placementKey];
          if (!hints || hints.indexOf(groupId) < 0) return;
          var member = {};
          Object.keys(entry).forEach(function (memberKey) {
            if (memberKey === 'page_id') member.page_id = pageId;
            else if (memberKey === 'gauge_ref') member.gauge_ref = gaugeRef;
            else member[memberKey] = entry[memberKey];
          });
          members.push(member);
        });
        next.members = members;
      } else {
        next[key] = value;
      }
    });
    return next;
  }

  /**
   * The dash-level groups safe to hand the engine: only a real array of group
   * objects carrying a `members` array and an id/channel, each sanitized by
   * `groupForHost` against the dash's own placement hints. Malformed values
   * become no groups rather than throwing in `GaugeHost`'s membership lookup,
   * and the same normalized list decides both `state_style` membership and
   * the engine's group binding.
   */
  function groupsForHost(dash) {
    if (!dash || !Array.isArray(dash.groups)) return null;
    var placements = placementHintsForHost(dash);
    var groups = [];
    dash.groups.forEach(function (group) {
      var clean = groupForHost(group, placements);
      if (clean) groups.push(clean);
    });
    return groups;
  }

  /** The gauge document with its id normalized for the engine's lookup. */
  function gaugeForHost(gauge) {
    if (!gauge || typeof gauge !== 'object') return gauge;
    var id = trimmedText(gauge.id);
    if (id == null || id === gauge.id) return gauge;
    var copy = {};
    Object.keys(gauge).forEach(function (key) {
      copy[key] = key === 'id' ? id : gauge[key];
    });
    return copy;
  }

  /**
   * Whether [item] is an agreed member of a dash-level group: its `group`
   * hint names a `dash.groups` entry whose `members` list contains this
   * placement (`page_id` + `gauge_ref`). The decoder and editor use the same
   * agreement rule (`GroupEdits.agreedGroup`) with `Thresholds.text` ids
   * (trimmed primitive strings; blank or missing ids never match).
   */
  function agreedGroupMember(groups, pageId, item) {
    var hint = trimmedText(item && item.group);
    var placementPage = trimmedText(pageId);
    var placementRef = trimmedText(item && item.gauge_ref);
    if (hint == null || placementPage == null || placementRef == null ||
        !Array.isArray(groups)) return false;
    for (var i = 0; i < groups.length; i += 1) {
      var group = groups[i];
      if (!group || trimmedText(group.id) !== hint || !Array.isArray(group.members)) continue;
      for (var j = 0; j < group.members.length; j += 1) {
        var member = group.members[j];
        if (member &&
            trimmedText(member.page_id) === placementPage &&
            trimmedText(member.gauge_ref) === placementRef) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * The instance handed to `GaugeHost`. `state_style` is a group-member-only
   * layer: the vendored engine applies `instance.state_style` in the
   * constructor regardless of membership, so a standalone placement carrying
   * a leftover `state_style` from a group it left would paint stale colours
   * on the live dashboard while the editor shows the gauge's base palette.
   * Drop that layer for non-members without mutating the document.
   */
  function instanceForHost(item, groups, pageId) {
    if (!item || !Object.prototype.hasOwnProperty.call(item, 'state_style')) return item;
    if (agreedGroupMember(groups, pageId, item)) return item;
    var trimmed = {};
    Object.keys(item).forEach(function (key) {
      if (key !== 'state_style') trimmed[key] = item[key];
    });
    return trimmed;
  }

  /**
   * Per-instance binding facts, so a document diff knows what must rebuild.
   *
   * `state_style` and the group membership are host-construction inputs as
   * much as the channel and motion are: the per-state layers and the very
   * thresholds a member is judged against are resolved once, in the
   * constructor. The dash's `groups` are part of the same fact — their
   * thresholds, channel and margins never reach a gate that only compared
   * placements.
   *
   * A gauge's own display range and units are binding facts too (issue #60):
   * the static layer is drawn against `data.range` and the readout prints
   * `data.units`, both read once in the constructor. They live in the gauge
   * document rather than the dash, so the signature is handed the bundle's
   * gauges; an instance naming a gauge the bundle does not carry answers
   * `'absent'`, a different fact from any document — and the difference is
   * what rebuilds when a new gauge's document arrives (issue #65).
   *
   * The readout family's typography joins them (stage 3): `style.readout` is
   * the whole text look - font family/weight/italic/tracking, size, alignment
   * and the inline-units switch - and `data.digits` is the decimal count the
   * same readout formats with. Both are resolved in the constructor, so a
   * gauge-document push that moves any of them must rebuild; without them a
   * typography edit would reach the bundle and never the screen.
   *
   * The label's authored text + typography (`style.label`) and a pictogram's
   * per-state artwork map (`style.pictogram.images`), lamp placement
   * (`style.lamp`) and embedded `assets` (images and fonts — the host decodes
   * and registers both before painting) are constructor inputs too
   * (issues #64 / #44): the style and artwork resolve once, so editing them
   * must rebuild the same way.
   */
  function bindingSignature(dash, gauges) {
    var pages = (dash && dash.pages) || [];
    var byId = {};
    (gauges || []).forEach(function (gauge) {
      if (gauge && gauge.id != null) byId[String(gauge.id)] = gauge;
    });
    function gaugeFacts(ref) {
      var gauge = byId[String(ref)];
      // Membership itself is a fact: a gauge document the bundle does not
      // carry (yet) must not answer the same as one that does, or adding a
      // gauge's document would never rebuild the instance that names it
      // (issue #65).
      if (!gauge) return 'absent';
      // Every gauge-document fact the engine resolves in the constructor is a
      // rebuild fact: renderer, data (range, units, thresholds, gain/offset,
      // scale, multiplier, telltale holds, inputs, on_when), motion (presets,
      // primitives, refresh_hz, startup_sweep, zone jitter/fade), the whole
      // style tree (palette, geometry, surround, scale, labels, zones,
      // markers, telltales, indicators, branding, stale, range, effects) and
      // embedded image assets. A push that moves any of them must rebuild.
      return JSON.stringify([
        'present',
        gauge.name == null ? '' : gauge.name,
        gauge.renderer || null,
        gauge.data || null,
        gauge.motion || null,
        gauge.style || null,
        gauge.assets || null,
      ]);
    }
    function itemFacts(item) {
      // Placement facts are every instance field except geometry and draw
      // order, which are applied in place without reconstructing hosts:
      // channel/motion/style overrides, state_style, group membership.
      var out = {};
      Object.keys(item || {}).sort().forEach(function (key) {
        if (key === 'layout' || key === 'z') return;
        out[key] = item[key];
      });
      return JSON.stringify(out);
    }
    var out = [
      ['groups', dash && dash.groups ? JSON.stringify(dash.groups) : ''],
      ['defaults', dash && dash.defaults ? JSON.stringify(dash.defaults) : ''],
    ];
    pages.forEach(function (page) {
      (page && page.items || []).forEach(function (item) {
        out.push([
          page.id,
          item.gauge_ref,
          itemFacts(item),
          gaugeFacts(item.gauge_ref),
        ]);
      });
    });
    return JSON.stringify(out);
  }

  /** Re-derives every entry's rect from the pushed document. */
  function updateEntryLayouts(dash) {
    var byPage = {};
    (dash.pages || []).forEach(function (page) {
      if (page && page.id != null) byPage[String(page.id)] = page;
    });

    var ok = true;
    state.pages.forEach(function (page) {
      var doc = byPage[String(page.pageId)];
      var byRef = {};
      ((doc && doc.items) || []).forEach(function (item) {
        if (item && item.gauge_ref != null) byRef[String(item.gauge_ref)] = item;
      });

      page.items.forEach(function (entry) {
        var item = byRef[String(entry.gaugeRef)];
        // A dropped or added instance needs a rebuild, not a remap.
        if (!item) { ok = false; return; }
        entry.rawItem = item;
        entry.item = item;
        entry.layout = item.layout || { x: 0, y: 0, w: 1, h: 1 };
        entry.z = typeof item.z === 'number' ? item.z : 0;
        entry.box.style.zIndex = String(entry.z);
      });
    });
    return ok;
  }

  /** Applies one in-memory rect per built instance; false if one is unknown. */
  function applyPlacements(placements) {
    var byKey = {};
    placements.forEach(function (placement) {
      if (!placement || placement.gauge_ref == null) return;
      byKey[String(placement.page_id) + '\u0000' + String(placement.gauge_ref)] = placement;
    });
    var applied = 0;
    state.pages.forEach(function (page) {
      page.items.forEach(function (entry) {
        var placement = byKey[String(entry.pageId) + '\u0000' + String(entry.gaugeRef)];
        if (!placement) return;
        var l = placement.layout || {};
        entry.layout = {
          x: finiteNumber(l.x) ? l.x : 0,
          y: finiteNumber(l.y) ? l.y : 0,
          w: finiteNumber(l.w) ? l.w : 0,
          h: finiteNumber(l.h) ? l.h : 0,
        };
        applied += 1;
      });
    });
    return applied === placements.length;
  }

  /**
   * The drag preview's seam: reposition already-built boxes from in-memory
   * rects, with no document, no asset work and no rebuild. `input` is
   * `[{ page_id, gauge_ref, layout }]`; null, an empty string or an empty
   * array restores the geometry of the pushed document (a preview that was
   * cancelled rather than committed).
   */
  function setLayouts(input) {
    var placements = input;
    if (typeof input === 'string') {
      if (!input.trim()) {
        placements = null;
      } else {
        try {
          placements = JSON.parse(input);
        } catch (e) {
          report('error', 'layouts: ' + (e && e.message ? e.message : e));
          return false;
        }
      }
    }

    if (placements == null || (Array.isArray(placements) && placements.length === 0)) {
      if (!state.ready) return false;
      updateEntryLayouts(state.dash || {});
      applyLayout();
      return true;
    }
    if (!Array.isArray(placements)) {
      report('error', 'layouts: not a list of placements');
      return false;
    }
    if (!state.ready) return false;
    if (!applyPlacements(placements)) return false;
    applyLayout();
    return true;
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
   * The frame's on-screen rect, normalized to the stage. The native edit
   * overlay maps its gestures with this same rect, so a letterboxed page is
   * edited inside its letterbox exactly as it renders.
   */
  function publishFrame(frame) {
    if (!window.GyattBridge || !window.GyattBridge.frame) return;
    try {
      window.GyattBridge.frame(JSON.stringify(frame));
    } catch (e) { /* the bridge can go away with the view */ }
  }

  /**
   * The edit seam: lay the pushed dash document out and re-render.
   *
   * A binding change (channel_override or motion_overrides) rebuilds the
   * hosts so the static layer and the motion layer are constructed from the
   * pushed values; a geometry-only push repositions the existing boxes, which
   * is what a drag preview needs at touch frequency. A drag preview itself
   * arrives through [setLayouts], never as a document.
   */
  function applyDashValue(value) {
    if (!value || typeof value !== 'object' || !Array.isArray(value.pages)) {
      report('error', 'dash: not a dashboard document');
      return false;
    }

    var previous = state.dash;
    var changedBindings = bindingSignature(previous, bundleGauges()) !==
      bindingSignature(value, bundleGauges());
    // Composed background data URLs are keyed by (page, image id, payload
    // length). When the document's assets change, that key can collide (same
    // length, new bytes) or refer to a removed image: drop the whole cache so
    // the old multi-megabyte URLs are not retained and the next resolve
    // composes from the new asset bytes.
    var previousAssets = previous && previous.assets ? JSON.stringify(previous.assets) : '';
    var nextAssets = value.assets ? JSON.stringify(value.assets) : '';
    if (previousAssets !== nextAssets) state.backgroundCache = {};
    state.dash = value;
    if (state.bundle) state.bundle.dash = value;
    if (!state.ready) return true;

    if (changedBindings || !previous) {
      buildHosts(state.bundle);
      return true;
    }
    if (!updateEntryLayouts(value)) {
      // The instances the document names are not the ones built: rebuild.
      buildHosts(state.bundle);
      return true;
    }
    applyLayout();
    return true;
  }

  function setDash(input) {
    var value = input;
    if (typeof input === 'string') {
      if (!input.trim()) return;
      try {
        value = JSON.parse(input);
      } catch (e) {
        report('error', 'dash: ' + (e && e.message ? e.message : e));
        return;
      }
    }
    applyDashValue(value);
  }

  /**
   * The orientation-layout seam (Spec #112): switches the active orientation
   * layout atomically — its pinned frame aspect and its dash document (page,
   * gauge and selection rects) together. Kotlin sends `{ aspect, dash }` (or
   * JSON text of it); `dash` is optional when only the aspect moved. A bad
   * payload changes nothing and reports why.
   */
  function setOrientationLayout(input) {
    var value = input;
    if (typeof input === 'string') {
      if (!input.trim()) {
        report('error', 'orientation-layout: empty payload');
        return false;
      }
      try {
        value = JSON.parse(input);
      } catch (e) {
        report('error', 'orientation-layout: ' + (e && e.message ? e.message : e));
        return false;
      }
    }
    if (!value || typeof value !== 'object') {
      report('error', 'orientation-layout: not an object');
      return false;
    }
    var hasAspect = value.aspect !== undefined && value.aspect !== null;
    if (hasAspect && (!finiteNumber(value.aspect) || value.aspect <= 0)) {
      report('error', 'orientation-layout: unusable aspect');
      return false;
    }
    var hasDash = value.dash !== undefined && value.dash !== null;
    var dashValue = value.dash;
    if (hasDash && typeof dashValue === 'string') {
      try {
        dashValue = JSON.parse(dashValue);
      } catch (e) {
        report('error', 'orientation-layout: ' + (e && e.message ? e.message : e));
        return false;
      }
    }
    if (hasDash && (!dashValue || typeof dashValue !== 'object' || !Array.isArray(dashValue.pages))) {
      report('error', 'orientation-layout: dash is not a dashboard document');
      return false;
    }
    if (hasAspect) {
      state.aspect = value.aspect;
      state.aspectPinned = true;
    }
    if (hasDash) {
      applyDashValue(dashValue);
    } else if (state.ready) {
      applyLayout();
    }
    return true;
  }

  /** The gauges the host is built from, in bundle order. */
  function bundleGauges() {
    return (state.bundle && state.bundle.gauges) || [];
  }

  /**
   * The gauge documents' seam (issue #60): the phone edited a gauge's display
   * range or units, which changes what the host is built from but not where
   * any box goes. `input` is an array of gauge documents (or JSON text); each
   * replaces the bundle's gauge of the same id, and a changed binding
   * signature rebuilds — the same rule a channel override takes, because the
   * range is the scale the static layer was drawn at and the units are
   * printed on the face.
   *
   * **A new gauge document is added** (issue #65): the palette's Add creates
   * one in the dash's gauge set, and the host's bundle is what every instance
   * is built from. A document this bundle does not carry yet is appended, so
   * the instance that references it has something to draw; the instance itself
   * arrives through `setDash`, and the signature's presence fact is what makes
   * the later push rebuild.
   *
   * Returns whether anything rebuild; the same document again is a no-op, and
   * unusable input is reported rather than thrown.
   */
  function setGauges(input) {
    var list = input;
    if (typeof input === 'string') {
      if (!input.trim()) return false;
      try {
        list = JSON.parse(input);
      } catch (e) {
        report('error', 'gauges: ' + (e && e.message ? e.message : e));
        return false;
      }
    }
    if (!Array.isArray(list) || list.length === 0) {
      report('error', 'gauges: not a list of gauge documents');
      return false;
    }
    if (!state.bundle) return false;

    var previous = bundleGauges();
    var next = previous.slice();
    var touched = 0;
    var seen = {};
    list.forEach(function (gauge) {
      if (!gauge || gauge.id == null) return;
      var key = String(gauge.id);
      if (seen[key]) return;
      seen[key] = true;
      var index = -1;
      for (var i = 0; i < next.length; i += 1) {
        if (next[i] && String(next[i].id) === key) { index = i; break; }
      }
      if (index >= 0) {
        next[index] = gauge;
      } else {
        // A new gauge document: the dashboard's gauge set grew (issue #65).
        next.push(gauge);
      }
      touched += 1;
    });
    if (touched === 0) return false;

    var changed = bindingSignature(state.dash, previous) !==
      bindingSignature(state.dash, next);
    state.bundle.gauges = next;
    if (!changed || !state.ready) return changed;
    buildHosts(state.bundle);
    return true;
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
      face = new FontFace(asset.family, 'url("data:font/ttf;base64,' + asset.data + '")', {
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
    // Kotlin pins the entry's decoded aspect (Baseline or cloned manifest,
    // derived from orientation when absent); this fallback keeps a plain
    // browser host — the verification harness — working from the bundle.
    if (!state.aspectPinned) state.aspect = bundleAspect(bundle);
    var previousPage = state.page;
    state.pages = [];
    state.page = 0;

    var gauges = {};
    (bundle.gauges || []).forEach(function (g) { gauges[g.id] = g; });
    var plans = createTestPlans(bundle.gauges || []);

    var dash = state.dash || bundle.dash || {};
    state.dash = dash;
    var pages = dash.pages || [];
    var groups = groupsForHost(dash);

    pages.forEach(function (page, index) {
      var wrap = el('div', 'page');
      wrap.style.display = index === 0 ? 'block' : 'none';
      stage.appendChild(wrap);

      // The engine's membership lookup compares raw `===`; both sides use the
      // decoder's trimmed text so a padded/numeric page id still agrees with
      // the normalized group membership the host agreed on.
      var hostPageId = trimmedText(page.id);
      var items = [];
      (page.items || []).forEach(function (rawItem) {
        var item = rawItem;
        var gauge = gauges[item.gauge_ref];
        var box = el('div', 'gauge');
        wrap.appendChild(box);

        var layout = item.layout || { x: 0, y: 0, w: 1, h: 1 };
        var z = typeof item.z === 'number' ? item.z : 0;
        box.style.zIndex = String(z);
        var entry = {
          box: box,
          layout: layout,
          host: null,
          rawItem: rawItem,
          item: item,
          pageId: page.id,
          gaugeRef: item.gauge_ref,
          z: z,
          lastRenderAt: 0,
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
            gauge: gaugeForHost(gauge),
            dashboardDefaults: dash.defaults || null,
            instance: instanceForHost(item, groups, hostPageId),
            // Dash-level groups own one channel binding and the threshold set
            // for their members; the page id is half of the membership key
            // (the same gauge placed on two pages is two members).
            groups: groups,
            pageId: hostPageId,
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
          if (state.dataStale && typeof host.setDataStale === 'function') {
            host.setDataStale(true);
          }
          entry.host = host;
          items.push(entry);
        } catch (e) {
          report('error', 'gauge ' + item.gauge_ref + ': ' + (e && e.message ? e.message : e));
        }
      });

      state.pages.push({
        wrap: wrap,
        pageId: page.id,
        doc: page,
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

  /**
   * Per-gauge draw-rate gate under the global frame cap. A gauge whose
   * resolved `motion.refresh_hz` is set draws at most that many times a second;
   * unset/invalid follows every frame the global cap lets through.
   */
  function gaugeFrameDue(entry, nowMs) {
    var hz = entry.host && entry.host.refreshHz;
    if (typeof hz !== 'number' || !isFinite(hz) || hz <= 0) return true;
    if (!entry.lastRenderAt) return true;
    if (nowMs <= entry.lastRenderAt) return true;
    return nowMs - entry.lastRenderAt >= 1000 / hz - 1;
  }

  function frame(now) {
    if (!frameGate(now, state.lastFrameAt, state.frameRate)) {
      window.requestAnimationFrame(frame);
      return;
    }
    state.lastFrameAt = now;

    if (!state.startedAt) state.startedAt = now;
    state.clock = state.stillClock != null ? state.stillClock : now - state.startedAt;

    var page = state.pages[state.page];
    if (page) {
      page.items.forEach(function (entry) {
        if (!gaugeFrameDue(entry, now)) return;
        entry.lastRenderAt = now;
        try { entry.host.render(state.clock); } catch (e) { report('error', 'render: ' + e.message); }
      });
      if (!state.firstPainted) {
        state.firstPainted = true;
        report('info', 'first-painted');
      }
      if (state.thumbnailPose && !state.thumbnailReady) {
        state.thumbnailFrames += 1;
        if (state.thumbnailFrames >= THUMBNAIL_SETTLE_FRAMES) {
          state.thumbnailReady = true;
          report('info', 'thumbnail-ready');
        }
      }
    }
    window.requestAnimationFrame(frame);
  }

  /**
   * Issue #104: the deterministic first-page pose for library thumbnails.
   * Normal (non-edit) viewer mode with the synthetic test signal on, page 0,
   * and the demo clock frozen at a mid-sweep sample so gauges read realistic
   * values. The bridge reports `info: thumbnail-ready` after a few rendered
   * frames settle.
   */
  function prepareThumbnail() {
    if (!state.bundle) return false;
    state.mode = 'test';
    state.testSignal = true;
    state.stillClock = THUMBNAIL_CLOCK_MS;
    state.thumbnailPose = true;
    state.thumbnailFrames = 0;
    state.thumbnailReady = false;
    state.page = 0;
    buildHosts(state.bundle);
    setPage(0);
    return true;
  }

  function setPage(index) {
    if (!state.pages.length) return;
    var next = ((index % state.pages.length) + state.pages.length) % state.pages.length;
    state.pages.forEach(function (p, i) { p.wrap.style.display = i === next ? 'block' : 'none'; });
    state.page = next;
    // A background belongs to a page: re-resolve it as the page comes forward.
    applyPageBackgrounds();
    resizeAll();
    publishInstances();
  }

  // --- input ----------------------------------------------------------------

  /**
   * The gesture-zone predicate (issue #67): a press whose origin is at or
   * below the pushed top inset is canvas; one starting inside the inset
   * (originY < inset) belongs to Android and never opens app chrome. A
   * missing, negative or non-finite inset is "no reserved zone".
   */
  function originInCanvas(originY, safeInset) {
    var inset = finiteNumber(safeInset) && safeInset > 0 ? safeInset : 0;
    return !finiteNumber(originY) || originY >= inset;
  }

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
      var originY = start.y;
      start = null;

      // Swipe down asks the shell to reveal its chrome (Back, name, orientation).
      // A swipe that began in the top system inset instead belongs to Android:
      // its transient bars answer that gesture, never the app's chrome.
      if (dy > 48 && Math.abs(dy) > Math.abs(dx) * 1.5 &&
          originInCanvas(originY, state.safeInsetTop)) {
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
    /** Issue #104: freeze the page in its deterministic thumbnail pose. */
    prepareThumbnail: prepareThumbnail,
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
    /**
     * The entry's decoded design aspect (`viewport.aspect` from the Baseline or
     * the cloned manifest, derived from the orientation hint when absent).
     * Kotlin owns the parse; pushing it keeps the viewer and the edit overlay
     * on one mapping. It survives a rebuild (`setMode`, a binding change).
     */
    setAspect: function (aspect) {
      if (!finiteNumber(aspect) || aspect <= 0) return false;
      state.aspect = aspect;
      state.aspectPinned = true;
      applyLayout();
      return true;
    },
    /** The current page frame, normalized to the stage; for the edit seam. */
    frame: function () {
      var stage = document.getElementById('stage');
      var frame = pageFrame(
        stage ? (stage.clientWidth || 1) : 1,
        stage ? (stage.clientHeight || 1) : 1,
      );
      frame.aspect = state.aspect;
      return frame;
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
     * The top system inset in CSS pixels (issue #67). Swipes starting inside
     * it are Android's; canvas-origin swipes reveal app chrome.
     */
    setSafeInset: function (top) {
      state.safeInsetTop = finiteNumber(top) && top > 0 ? top : 0;
    },
    /**
     * The pushed dash document (object or JSON text). Safe to call before the
     * bundle lands: the build then lays out from it from the start. The full
     * document is pushed on load and on commit, not per drag tick.
     */
    setDash: setDash,
    /**
     * The active orientation layout's rects and pinned frame aspect together
     * (`{ aspect, dash }` or JSON text). A layout switch updates the frame,
     * page, gauge and publish rects in one step.
     */
    setOrientationLayout: setOrientationLayout,
    /**
     * The gauge documents' seam: `[gauge, …]` (JSON text or an array), each
     * replacing the bundle's gauge of the same id. A range or units change
     * rebuilds the host it is drawn by (issue #60).
     */
    setGauges: setGauges,
    /**
     * The drag preview's geometry-only seam: `[{ page_id, gauge_ref, layout }]`
     * (JSON text or an array), or null/empty to restore the document's own
     * geometry. Never carries the document or its assets.
     */
    setLayouts: setLayouts,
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
    /** Drop retained ECU values (link loss / disconnect) so none look live. */
    clearValues: function () {
      state.values = {};
    },
    /**
     * Link/watchdog stale flag pushed into every GaugeHost (and applied to
     * hosts built later). While stale, motion freezes, lamps fail safe off,
     * thresholds/peak/min do not advance and the gauge draws its stale look;
     * false resumes live treatment from the frozen state.
     */
    setDataStale: function (stale) {
      var next = !!stale;
      state.dataStale = next;
      state.pages.forEach(function (page) {
        page.items.forEach(function (entry) {
          if (entry.host && typeof entry.host.setDataStale === 'function') {
            entry.host.setDataStale(next);
          }
        });
      });
      return next;
    },
    /**
     * Reset every live host's volatile peak/min telltales. Returns the number
     * of hosts cleared; the markers re-seed from the next live sample.
     */
    resetTelltales: function () {
      var count = 0;
      state.pages.forEach(function (page) {
        page.items.forEach(function (entry) {
          if (entry.host && typeof entry.host.resetTelltales === 'function') {
            entry.host.resetTelltales();
            count += 1;
          }
        });
      });
      return count;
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
