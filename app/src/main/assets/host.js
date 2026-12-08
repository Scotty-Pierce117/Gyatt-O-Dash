/**
 * The WebView side of the gauge surface.
 *
 * Contract with Kotlin:
 *   - the bundle is fetched from `/bundle.gydash` (intercepted on the native side),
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
  var TEST_PERIOD_MS = 6000;
  var LAMP_PERIOD_MS = 2400;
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
    scale: 'fill',            // 'fill' stretches to the screen, 'fit' letterboxes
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

  function makeValueProvider(gauge) {
    if (state.mode === 'channels') return null;
    var range = rangeOf(gauge);
    // A lamp reads its channel as a threshold, so a sweep would light it for
    // half a cycle at most. A step signal makes every lamp visibly toggle.
    var isLamp = gauge.renderer && gauge.renderer.id === 'led';
    var signal = GaugeCore.createTestSignal(
      isLamp ? 'step' : 'sweep',
      range.min,
      range.max,
      { periodMs: isLamp ? LAMP_PERIOD_MS : TEST_PERIOD_MS },
    );
    // A live value wins even in test mode: the phone's own sensors (compass,
    // G-meter) animate while every ECU channel sweeps.
    return function () {
      var live = channelValue(gauge.data && gauge.data.channel);
      return typeof live === 'number' ? live : signal(state.clock);
    };
  }

  function makeInputProvider(gauge) {
    if (state.mode === 'channels') return null;
    var inputs = (gauge.data && gauge.data.inputs) || {};
    var signals = {};
    Object.keys(inputs).forEach(function (name) {
      var r = inputs[name] && inputs[name].range;
      if (r && typeof r.min === 'number' && typeof r.max === 'number') {
        signals[name] = GaugeCore.createTestSignal('ramp', r.min, r.max, { periodMs: TEST_PERIOD_MS * 1.5 });
      }
    });
    return function (name) {
      var def = inputs[name];
      var live = def ? channelValue(def.channel) : undefined;
      if (typeof live === 'number') return live;
      var s = signals[name];
      return s ? s(state.clock) : undefined;
    };
  }

  /** A live channel value from the ECU, or from a device sensor, or undefined. */
  function channelValue(name) {
    var key = String(name == null ? '' : name).toLowerCase();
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

  // --- build ----------------------------------------------------------------

  function buildHosts(bundle) {
    var stage = document.getElementById('stage');
    stage.innerHTML = '';
    state.pages = [];
    state.page = 0;

    var gauges = {};
    (bundle.gauges || []).forEach(function (g) { gauges[g.id] = g; });

    var pages = (bundle.dash && bundle.dash.pages) || [];

    pages.forEach(function (page, index) {
      var wrap = el('div', 'page');
      wrap.style.display = index === 0 ? 'block' : 'none';
      stage.appendChild(wrap);

      var items = [];
      (page.items || []).forEach(function (item) {
        var gauge = gauges[item.gauge_ref];
        var box = el('div', 'gauge');
        wrap.appendChild(box);

        var layout = item.layout || { x: 0, y: 0, w: 1, h: 1 };
        var entry = { box: box, layout: layout, full: isFullPage(layout), host: null };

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
            valueProvider: makeValueProvider(gauge),
            inputValueProvider: makeInputProvider(gauge),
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

      state.pages.push({ wrap: wrap, items: items.filter(function (i) { return i.host; }) });
    });

    if (pages.length === 0) report('error', 'the bundle has no pages');

    applyLayout();
  }

  // --- frame loop -----------------------------------------------------------

  function frame(now) {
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
  }

  // --- input ----------------------------------------------------------------

  function bindInput() {
    var stage = document.getElementById('stage');
    var start = null;

    stage.addEventListener('pointerdown', function (e) {
      start = { x: e.clientX, y: e.clientY };
    });
    stage.addEventListener('pointercancel', function () { start = null; });

    stage.addEventListener('pointerup', function (e) {
      if (!start) return;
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

  function boot() {
    fetch('/bundle.gydash', { cache: 'no-store' })
      .then(function (r) {
        if (!r.ok) throw new Error('bundle fetch failed: HTTP ' + r.status);
        return r.json();
      })
      .then(function (bundle) {
        state.bundle = bundle;
        buildHosts(bundle);
        bindInput();
        try {
          if (window.GyattBridge && window.GyattBridge.loaded) {
            window.GyattBridge.loaded(state.pages.length);
          }
        } catch (e) { /* ignore */ }
        state.ready = true;
        window.requestAnimationFrame(frame);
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
      state.mode = mode;
      if (state.bundle) { buildHosts(state.bundle); }
    },
    /** 'fill' stretches the content to the screen; 'fit' letterboxes it. */
    setScale: function (mode) {
      if (mode !== 'fill' && mode !== 'fit') return;
      state.scale = mode;
      applyLayout();
    },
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
