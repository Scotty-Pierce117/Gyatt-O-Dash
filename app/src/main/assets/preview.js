/**
 * The single-gauge preview mount for the preview window (issue #68 re-scope).
 *
 * This is a preview-specific page, deliberately separate from host.js's
 * dashboard contract: it fetches one `.ltgauge` document from
 * `/preview-gauge.ltgauge` (intercepted by PreviewActivity), mounts one
 * gauge-core GaugeHost on the page's canvas, and drives it with a JS-side
 * synthetic channel value that sweeps the gauge's range min → max → min over
 * an 8 s cycle (with a short dwell at each end, matching host.js's test
 * signal). The engine's own motion smoothing animates the needle/bar; zone
 * colours and threshold transitions follow the raw value; an `led` lamp
 * toggles its on_when rule over a 3.6 s cycle so both states show.
 */
(function () {
  'use strict';

  var SWEEP_PERIOD_MS = 8000;   // one full min -> max -> min sweep
  var SWITCH_PERIOD_MS = 3600;  // one on state plus one off state for lamps
  var SWEEP_DWELL = 0.12;       // fraction resting at each end
  var MAX_DPR = 2;
  var FONT_TIMEOUT_MS = 3000;
  var ZERO_STAGE_REPORT_MS = 1000;

  /**
   * Opt-in test-signal control protocol (issue #146): the gauge editor loads
   * the mount with `?controls=1` and drives `window.PreviewControls`
   * (`play`, `pause`, `restart`, `step`, `snapshot`). The palette window and
   * preview window keep the plain URL and the automatic sweep unchanged.
   */
  function controlsEnabled() {
    try {
      var search = (window.location && window.location.search) || '';
      return /(?:^|[?&])controls=1(?:&|$)/.test(search);
    } catch (e) {
      return false;
    }
  }

  /**
   * Opt-in group-override payload for the gauge editor's live preview: with
   * `?group=1` the mount also fetches `/preview-group.json` and mounts that
   * group for the single preview member, so per-boundary jitter and group
   * thresholds reach the engine. The default palette/preview mount never
   * requests it and keeps `groups: null`.
   */
  function groupEnabled() {
    try {
      var search = (window.location && window.location.search) || '';
      return /(?:^|[?&])group=1(?:&|$)/.test(search);
    } catch (e) {
      return false;
    }
  }

  var controlsOn = controlsEnabled();
  var groupsOn = groupEnabled();

  var state = {
    gauge: null,
    group: null,
    host: null,
    plan: null,
    clock: 0,
    startedAt: 0,
    lastRenderAt: 0,
    ready: false,
    sized: false,
    sizeReported: false,
    stagePollStartedAt: null,
    zeroStageReported: false,
    paintedReported: false,
    controls: controlsOn
      ? {
          playing: true,
          signalClock: 0,
          renderClock: 0,
          lastNow: null,
          stepAtMax: null,
        }
      : null,
  };

  function report(kind, message) {
    var text = kind + ': ' + message;
    try {
      if (window.PreviewBridge && window.PreviewBridge.report) {
        window.PreviewBridge.report(text);
      }
    } catch (e) { /* bridge unavailable in a plain browser */ }
    if (kind === 'error') {
      var box = document.getElementById('error');
      if (box) {
        box.style.display = 'block';
        box.textContent += text + '\n';
      }
    }
    return false;
  }

  function finiteNumber(value) {
    return typeof value === 'number' && isFinite(value);
  }

  function normalizeChannel(name) {
    return String(name == null ? '' : name).trim().toLowerCase();
  }

  function rangeOf(gauge) {
    var r = gauge && gauge.data && gauge.data.range;
    if (!r || !finiteNumber(r.min) || !finiteNumber(r.max)) return { min: 0, max: 1 };
    return r;
  }

  function isIndicator(gauge) {
    return !!(gauge.renderer && gauge.renderer.id === 'led');
  }

  /** The host's lamp rule, reproduced so the preview shows both lamp states. */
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

  /** Two values that put a lamp into opposite states (same rule as host.js). */
  function switchLevels(gauge) {
    var range = rangeOf(gauge);
    var lo = range.min;
    var hi = range.max;
    var rule = gauge.data && gauge.data.on_when;
    if (!rule) return { on: hi, off: lo };
    if (rule.op === 'truthy') return rule.invert ? { on: 0, off: 1 } : { on: 1, off: 0 };

    var span = Math.abs(hi - lo) || Math.max(Math.abs(rule.value ?? 0), 1);
    var margin = Math.max(span * 0.1, 0.5);
    var threshold = rule.value ?? 0;

    if (rule.op === 'eq' || rule.op === 'neq') {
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

  /** Where the sweep sits (0 = min, 1 = max) at a 0..1 position in the cycle. */
  function sweepPosition(phase) {
    var travel = 0.5 - SWEEP_DWELL;
    if (phase < SWEEP_DWELL) return 0;
    if (phase < 0.5) return (phase - SWEEP_DWELL) / travel;
    if (phase < 0.5 + SWEEP_DWELL) return 1;
    return 1 - (phase - 0.5 - SWEEP_DWELL) / travel;
  }

  function planFor(gauge) {
    if (isIndicator(gauge)) {
      var levels = switchLevels(gauge);
      return { kind: 'switch', on: levels.on, off: levels.off, phaseMs: 0 };
    }
    var range = rangeOf(gauge);
    if (!finiteNumber(range.min) || !finiteNumber(range.max) || range.max <= range.min) {
      return { kind: 'constant', value: finiteNumber(range.min) ? range.min : 0 };
    }
    return { kind: 'sweep', min: range.min, max: range.max };
  }

  function inputPlanFor(input) {
    var r = input && input.range;
    if (!r || !finiteNumber(r.min) || !finiteNumber(r.max) || r.max <= r.min) {
      return { kind: 'constant', value: finiteNumber(r && r.min) ? r.min : 0 };
    }
    return { kind: 'sweep', min: r.min, max: r.max };
  }

  function samplePlan(plan, nowMs) {
    var t = finiteNumber(nowMs) && nowMs > 0 ? nowMs : 0;
    if (plan.kind === 'constant') return plan.value;
    if (plan.kind === 'sweep') {
      var phase = (t % SWEEP_PERIOD_MS) / SWEEP_PERIOD_MS;
      return plan.min + sweepPosition(phase) * (plan.max - plan.min);
    }
    var switchPhase = (t + (plan.phaseMs || 0)) % SWITCH_PERIOD_MS;
    return switchPhase < SWITCH_PERIOD_MS / 2 ? plan.on : plan.off;
  }

  /** A plan's two Step endpoints: [low, high]. */
  function stepLevels(plan) {
    if (plan.kind === 'sweep') return [plan.min, plan.max];
    if (plan.kind === 'switch') return [plan.off, plan.on];
    return [plan.value, plan.value];
  }

  function stepSample(plan, high) {
    var levels = stepLevels(plan);
    return high ? levels[1] : levels[0];
  }

  /** One plan's raw sample: manual step endpoints when active, else the sweep. */
  function sampleCurrent(plan) {
    var controls = state.controls;
    if (controls && controls.stepAtMax !== null) {
      if (!plan) return undefined;
      return stepSample(plan, controls.stepAtMax);
    }
    return samplePlan(plan, state.clock);
  }

  function oppositeStepHigh(plan) {
    if (!plan || plan.kind === 'constant') return true;
    var current = sampleCurrent(plan);
    var levels = stepLevels(plan);
    var low = levels[0];
    var high = levels[1];
    if (typeof current !== 'number' || !finiteNumber(current)) return true;
    var nearLow = Math.abs(current - low) <= Math.abs(current - high);
    return nearLow;
  }

  /** Runs a custom painter in-process, exactly as host.js does. */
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

  // --- fonts (fail-open, same rule as host.js) -------------------------------

  function faceFailed(family, error) {
    report('error', 'font ' + family + ': ' + (error && error.message ? error.message : error));
    return false;
  }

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

  function registerGaugeFonts(gauge) {
    var assets = (gauge.assets && gauge.assets.fonts) || [];
    if (assets.length === 0) return null;
    if (typeof FontFace !== 'function' || !document.fonts || !document.fonts.add) {
      report('error', 'fonts: FontFace is unavailable; using the system fallback');
      return null;
    }
    var seen = Object.create(null);
    var unique = [];
    assets.forEach(function (asset) {
      if (!asset || !asset.family) return;
      if (typeof asset.data !== 'string' || !asset.data) {
        report('error', 'font ' + asset.family + ': no embedded data');
        return;
      }
      var key = asset.family + '|' +
        (asset.weight == null ? '' : asset.weight) + '|' + (asset.italic ? 'i' : '');
      if (seen[key]) return;
      seen[key] = true;
      unique.push(asset);
    });
    if (unique.length === 0) return null;
    return Promise.all(unique.map(registerFace)).then(function () { return true; });
  }

  function withTimeout(promise, ms) {
    return new Promise(function (resolve) {
      var timer = setTimeout(function () { resolve('timeout'); }, ms);
      promise.then(function (value) {
        clearTimeout(timer);
        resolve(value);
      });
    });
  }

  // --- the mount -------------------------------------------------------------

  function boxSize(id) {
    var element = document.getElementById(id);
    return {
      w: element ? (element.clientWidth || 0) : 0,
      h: element ? (element.clientHeight || 0) : 0,
    };
  }

  /**
   * The gauge box is what the engine paints into, but sizes are named for
   * both layers (#stage and #gauge) in every report so a zero names the layer
   * it belongs to instead of leaving the pane silently black.
   */
  function sizesText() {
    var stage = boxSize('stage');
    var gauge = boxSize('gauge');
    return 'stage ' + stage.w + 'x' + stage.h + ', gauge ' + gauge.w + 'x' + gauge.h;
  }

  function resize() {
    var size = boxSize('gauge');
    if (!state.host || size.w <= 0 || size.h <= 0) return false;
    state.host.resize(size.w, size.h, Math.min(window.devicePixelRatio || 1, MAX_DPR));
    state.sized = true;
    if (!state.sizeReported) {
      state.sizeReported = true;
      report('info', sizesText());
    }
    return true;
  }

  /**
   * A WebView created mid-layout can report a 0x0 stage at mount and then
   * never deliver a window 'resize' event once layout settles. Poll the stage
   * on rAF until it has a real size, resize the host once, and stop polling;
   * the window 'resize' listener stays for later orientation changes. If the
   * stage stays empty for a second, say so through the bridge and the error
   * overlay instead of leaving a silent black pane.
   */
  function pollStageSize(now) {
    if (state.sized) return;
    if (resize()) return;
    var timestamp = finiteNumber(now) ? now : 0;
    if (state.stagePollStartedAt === null) state.stagePollStartedAt = timestamp;
    if (!state.zeroStageReported &&
        timestamp - state.stagePollStartedAt >= ZERO_STAGE_REPORT_MS) {
      state.zeroStageReported = true;
      report(
        'error',
        sizesText() + ' stayed for ' +
          Math.round(timestamp - state.stagePollStartedAt) + ' ms - nothing can paint',
      );
    }
    window.requestAnimationFrame(pollStageSize);
  }

  function advanceClock(now) {
    var timestamp = finiteNumber(now) ? now : 0;
    if (!state.startedAt) {
      state.startedAt = timestamp;
      if (state.controls) {
        state.controls.lastNow = timestamp;
        state.controls.signalClock = 0;
        state.controls.renderClock = 0;
      }
    }
    if (!state.controls) {
      state.clock = timestamp - state.startedAt;
      return;
    }
    var last = finiteNumber(state.controls.lastNow) ? state.controls.lastNow : timestamp;
    var delta = timestamp - last;
    if (delta < 0) delta = 0;
    state.controls.lastNow = timestamp;
    // The render clock keeps moving while paused or stepped so the engine's
    // motion smoothing can settle toward the held signal (damping/overshoot).
    state.controls.renderClock += delta;
    if (state.controls.playing) state.controls.signalClock += delta;
    state.clock = state.controls.signalClock;
  }

  /** Per-gauge draw-rate gate: `motion.refresh_hz` sets the preview cap too. */
  function previewFrameDue(nowMs) {
    var hz = state.host && state.host.refreshHz;
    if (typeof hz !== 'number' || !isFinite(hz) || hz <= 0) return true;
    if (!state.lastRenderAt) return true;
    if (nowMs <= state.lastRenderAt) return true;
    return nowMs - state.lastRenderAt >= 1000 / hz - 1;
  }

  function frame(now) {
    advanceClock(now);
    if (state.host && previewFrameDue(now)) {
      state.lastRenderAt = now;
      var renderTime = state.controls ? state.controls.renderClock : state.clock;
      try {
        state.host.render(renderTime);
        if (state.sized && !state.paintedReported) {
          state.paintedReported = true;
          report('info', 'first-painted');
        }
      } catch (e) {
        report('error', 'render: ' + (e && e.message ? e.message : e));
      }
    }
    window.requestAnimationFrame(frame);
  }

  function build(gauge) {
    var canvas = document.getElementById('gauge-canvas');
    if (!canvas) throw new Error('the preview canvas is missing');
    var plan = planFor(gauge);
    state.plan = plan;

    var inputs = (gauge.data && gauge.data.inputs) || {};
    var inputPlans = {};
    var inputNames = {};
    Object.keys(inputs).forEach(function (name) {
      var def = inputs[name] || {};
      inputPlans[name] = inputPlanFor(def);
      inputNames[name] = [def.channel].concat(def.fallbacks || [])
        .map(normalizeChannel)
        .filter(function (n, i, all) { return n.length > 0 && all.indexOf(n) === i; });
    });

    var primaryName = normalizeChannel(gauge.data && gauge.data.channel);
    var channelNames = [primaryName];
    if (state.group) {
      channelNames.push(normalizeChannel(state.group.channel));
      (state.group.fallbacks || []).forEach(function (name) {
        channelNames.push(normalizeChannel(name));
      });
    }
    var channelSource = {
      getValue: function (name) {
        var normalized = normalizeChannel(name);
        return channelNames.indexOf(normalized) >= 0 ? sampleCurrent(plan) : undefined;
      },
    };

    state.host = new GaugeCore.GaugeHost({
      canvas: canvas,
      gauge: gauge,
      dashboardDefaults: null,
      instance: { gauge_ref: gauge.id, layout: { x: 0, y: 0, w: 1, h: 1 }, z: 0 },
      groups: state.group ? [state.group] : null,
      pageId: 'preview',
      valueProvider: function () { return sampleCurrent(plan); },
      inputValueProvider: function (name) {
        var p = inputPlans[name];
        return p ? sampleCurrent(p) : undefined;
      },
      channelSource: channelSource,
      createSandboxRunner: createSandboxRunner,
      createStaticCanvas: function (w, h) {
        var c = document.createElement('canvas');
        c.width = w;
        c.height = h;
        return c;
      },
    });

    state.ready = true;
    if (state.controls) {
      // Install the opt-in controls and report the controls-ready handshake
      // only once the host is built; Compose enables/resets its control UI on
      // this line after every mount/reload.
      installControls();
      report('controls', 'ready');
    }
    if (!resize()) {
      state.stagePollStartedAt = null;
      window.requestAnimationFrame(pollStageSize);
    }
    window.requestAnimationFrame(frame);
  }

  function controlSnapshot() {
    var controls = state.controls;
    if (!controls) return null;
    return {
      playing: controls.playing,
      stepped: controls.stepAtMax !== null,
      stepAtMax: controls.stepAtMax,
      signalClock: controls.signalClock,
      renderClock: controls.renderClock,
    };
  }

  function installControls() {
    if (!state.controls || typeof window === 'undefined') return;
    window.PreviewControls = {
      play: function () {
        state.controls.playing = true;
        state.controls.stepAtMax = null;
        return controlSnapshot();
      },
      pause: function () {
        state.controls.playing = false;
        return controlSnapshot();
      },
      restart: function () {
        state.controls.signalClock = 0;
        state.controls.playing = true;
        state.controls.stepAtMax = null;
        state.clock = 0;
        return controlSnapshot();
      },
      step: function () {
        state.controls.playing = false;
        state.controls.stepAtMax = state.controls.stepAtMax === null
          ? oppositeStepHigh(state.plan)
          : !state.controls.stepAtMax;
        return controlSnapshot();
      },
      snapshot: function () {
        return controlSnapshot();
      },
    };
  }

  function fetchPreviewGroup() {
    if (!groupsOn) return Promise.resolve(null);
    return fetch('/preview-group.json', { cache: 'no-store' })
      .then(function (r) {
        if (!r.ok) return null;
        return r.json();
      })
      .then(function (group) {
        return group && typeof group === 'object' ? group : null;
      })
      .catch(function () { return null; });
  }

  function boot() {
    report('info', 'mounted');
    report('info', 'gauge fetch: requesting /preview-gauge.ltgauge');
    fetch('/preview-gauge.ltgauge', { cache: 'no-store' })
      .then(function (r) {
        if (!r.ok) throw new Error('gauge fetch failed: HTTP ' + r.status);
        report('info', 'gauge fetch: ok HTTP ' + r.status);
        return r.json();
      })
      .then(function (gauge) {
        return fetchPreviewGroup().then(function (group) {
          state.gauge = gauge;
          state.group = group;
          return gauge;
        });
      })
      .then(function (gauge) {
        var fonts = registerGaugeFonts(gauge);
        if (!fonts) { build(gauge); return; }
        return withTimeout(fonts, FONT_TIMEOUT_MS).then(function () { build(gauge); });
      })
      .catch(function (e) {
        report('error', e && e.message ? e.message : String(e));
      });
  }

  window.addEventListener('resize', resize);

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
