/**
 * The WebView side of the gauge surface.
 *
 * Contract with Kotlin:
 *   - the bundle is fetched from `/bundle.gydash` (intercepted on the native side),
 *   - `GyattBridge.report(message)` surfaces anything that went wrong, on screen
 *     as well as in logcat, because a phone in a car has no adb,
 *   - `GyattBridge.loaded(pageCount)` tells Kotlin the surface is live, which is
 *     when it captures the thumbnail.
 *
 * Everything under `window.GyattHost` is the seam #9 uses to push channel values
 * instead of the test signal.
 */
(function () {
  'use strict';

  var MAX_DPR = 2;            // ADR 0001: memory beats sharpness past 2x
  var TEST_PERIOD_MS = 6000;

  var state = {
    bundle: null,
    pages: [],                // [{ wrap, hosts: [{ host, box }] }]
    page: 0,
    clock: 0,
    startedAt: 0,
    values: {},               // lowercased channel name -> number (channels mode)
    mode: 'test',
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

  function makeValueProvider(gauge) {
    if (state.mode === 'channels') return null;
    var range = rangeOf(gauge);
    // A lamp reads its channel as a threshold, so a sweep would light it for
    // half a cycle at most. A step signal makes every bound lamp toggle.
    var isLamp = gauge.renderer && gauge.renderer.id === 'led';
    var signal = GaugeCore.createTestSignal(
      isLamp ? 'step' : 'sweep',
      range.min,
      range.max,
      { periodMs: isLamp ? 2400 : TEST_PERIOD_MS },
    );
    return function () { return signal(state.clock); };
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
      var s = signals[name];
      return s ? s(state.clock) : undefined;
    };
  }

  function channelSource() {
    return {
      getValue: function (name) {
        var v = state.values[String(name).toLowerCase()];
        return typeof v === 'number' ? v : undefined;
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
      centerPage(wrap, page);

      var hosts = [];
      (page.items || []).forEach(function (item) {
        var gauge = gauges[item.gauge_ref];
        var box = el('div', 'gauge');
        var l = item.layout || { x: 0, y: 0, w: 1, h: 1 };
        box.style.left = (l.x * 100) + '%';
        box.style.top = (l.y * 100) + '%';
        box.style.width = (l.w * 100) + '%';
        box.style.height = (l.h * 100) + '%';
        wrap.appendChild(box);

        if (!gauge) {
          box.textContent = 'missing gauge: ' + item.gauge_ref;
          box.style.color = '#f88';
          box.style.font = '12px monospace';
          report('error', 'instance references missing gauge ' + item.gauge_ref);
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
          host.resize(box.clientWidth || 1, box.clientHeight || 1, dpr());
          hosts.push({ host: host, box: box });
        } catch (e) {
          report('error', 'gauge ' + item.gauge_ref + ': ' + (e && e.message ? e.message : e));
        }
      });

      state.pages.push({ wrap: wrap, hosts: hosts });
    });

    if (pages.length === 0) report('error', 'the bundle has no pages');
  }

  function resizeAll() {
    state.pages.forEach(function (page) {
      page.hosts.forEach(function (h) {
        var w = h.box.clientWidth;
        var ht = h.box.clientHeight;
        if (w > 0 && ht > 0) h.host.resize(w, ht, dpr());
      });
    });
  }

  function frame(now) {
    if (!state.startedAt) state.startedAt = now;
    state.clock = now - state.startedAt;

    var page = state.pages[state.page];
    if (page) {
      page.hosts.forEach(function (h) {
        try { h.host.render(state.clock); } catch (e) { report('error', 'render: ' + e.message); }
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

  /**
   * Vertically centre the drawn content.
   *
   * The artwork of a cluster is often a band: the shell gauge spans the whole
   * page but draws its binnacle in the upper part, so a page can sit top-heavy
   * on a phone. The content box is the union of the items that are *not*
   * full-page backgrounds; shifting the whole page so that box is centred
   * moves the shell's artwork with it.
   */
  function centerPage(wrap, page) {
    var minY = 1;
    var maxY = 0;
    var any = false;
    (page.items || []).forEach(function (item) {
      var l = item.layout || {};
      var h = typeof l.h === 'number' ? l.h : 0;
      var w = typeof l.w === 'number' ? l.w : 0;
      if (w >= 0.99 && h >= 0.99) return; // background / shell: spans the page
      minY = Math.min(minY, typeof l.y === 'number' ? l.y : 0);
      maxY = Math.max(maxY, (typeof l.y === 'number' ? l.y : 0) + h);
      any = true;
    });
    if (!any) return;
    var height = Math.max(0, Math.min(1, maxY - minY));
    var shift = (1 - height) / 2 - minY;
    if (Math.abs(shift) > 0.005) {
      // Percentages in translateY resolve against the element's own height.
      wrap.style.transform = 'translateY(' + (shift * 100).toFixed(3) + '%)';
    }
  }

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

    window.addEventListener('resize', resizeAll);
  }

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
        resizeAll();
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
      if (state.bundle) { buildHosts(state.bundle); resizeAll(); }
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
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
