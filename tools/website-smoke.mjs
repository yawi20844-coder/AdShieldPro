#!/usr/bin/env node
/**
 * Website loading/content smoke tests. Runs without a browser or external network.
 * Usage: node tools/website-smoke.mjs [--url https://deployed.example/]
 */
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { JSDOM, VirtualConsole } from 'jsdom';

const urlIndex = process.argv.indexOf('--url');
const html = urlIndex >= 0
  ? await (await fetch(process.argv[urlIndex + 1], { signal: AbortSignal.timeout(20_000) })).text()
  : await readFile(new URL('../docs/index.html', import.meta.url), 'utf8');

assert.ok(html.length > 10_000, 'Website returned an unexpectedly small document');
assert.match(html, /AdShield Pro/, 'Missing page title/content');
assert.ok(!html.includes('hillman3948-cyber'), 'Stale repository URL in website');
const scriptedHtml = html.replace(/<noscript>[\s\S]*?<\/noscript>/gi, '');
const fontLinks = [...new JSDOM(scriptedHtml).window.document
  .querySelectorAll('link[rel="stylesheet"][href*="fonts.googleapis.com"]')];
assert.ok(fontLinks.length > 0 && fontLinks.every((link) => link.media === 'print'),
  'Google Fonts must not be a parser-blocking stylesheet');
assert.match(html, /\.is-recovered \.hero-logo \.char/, 'Missing script-failure content recovery');

function boot({ reduced = false, beforeParse } = {}) {
  const errors = [];
  const virtualConsole = new VirtualConsole();
  virtualConsole.on('jsdomError', (error) => errors.push(error.message));
  const dom = new JSDOM(html, {
    runScripts: 'dangerously',
    pretendToBeVisual: true,
    url: 'https://adshieldpro.test/',
    virtualConsole,
    beforeParse(window) {
      window.matchMedia = () => ({
        matches: reduced,
        addEventListener() {},
        addListener() {},
      });
      window.IntersectionObserver = class {
        constructor(callback) { this.callback = callback; }
        observe(target) { this.callback([{ target, isIntersecting: true }]); }
        unobserve() {}
        disconnect() {}
      };
      window.ResizeObserver = class { observe() {} disconnect() {} };
      // jsdom has no canvas implementation. Decorative drawing must not be the load gate.
      window.HTMLCanvasElement.prototype.getContext = function () {
        const noop = () => {};
        return new Proxy({
          canvas: this,
          measureText: () => ({ width: 10 }),
          createLinearGradient: () => ({ addColorStop: noop }),
          createRadialGradient: () => ({ addColorStop: noop }),
        }, {
          get: (object, key) => key in object ? object[key] : noop,
          set: (object, key, value) => { object[key] = value; return true; },
        });
      };
      beforeParse?.(window);
    },
  });
  return { dom, errors };
}

// Parse structure, unique IDs, and local fragment targets.
const structure = new JSDOM(html);
const { document } = structure.window;
const ids = [...document.querySelectorAll('[id]')].map((element) => element.id);
assert.equal(new Set(ids).size, ids.length, 'Duplicate HTML IDs');
for (const anchor of document.querySelectorAll('a[href^="#"]')) {
  const id = anchor.getAttribute('href').slice(1);
  assert.ok(ids.includes(id), `Broken fragment link: #${id}`);
}
for (const element of document.querySelectorAll('script[src], img[src], link[href]')) {
  const source = element.getAttribute('src') || element.getAttribute('href');
  if (/^(https?:|data:|#)/.test(source)) continue;
  assert.ok(source.startsWith('/'), `Unexpected relative asset path: ${source}`);
}

// Simulates font/CDN resources being unavailable: jsdom does not fetch external resources.
const normal = boot();
await new Promise((resolve) => setTimeout(resolve, 900));
assert.deepEqual(normal.errors, [], `Website runtime errors: ${normal.errors.join('; ')}`);
assert.ok(normal.dom.window.document.body.classList.contains('is-loaded'));
assert.equal(normal.dom.window.document.title, 'AdShield Pro — Private DNS protection for Android');
assert.equal(normal.dom.window.document.getElementById('year').textContent,
  String(new Date().getFullYear()));

const scenarios = [...normal.dom.window.document.querySelectorAll('[data-scenario]')];
assert.ok(scenarios.length > 0, 'Missing interactive demo scenarios');
scenarios.at(-1).click();
assert.equal(scenarios.at(-1).getAttribute('aria-pressed'), 'true');
assert.ok(scenarios.filter((button) => button.getAttribute('aria-pressed') === 'true').length === 1);
normal.dom.window.close();

const reduced = boot({ reduced: true });
assert.ok(reduced.dom.window.document.body.classList.contains('is-loaded'),
  'Reduced-motion users must not wait for the animated loader');
assert.deepEqual(reduced.errors, []);
reduced.dom.window.close();

// No-script documents keep the recovery class instead of hiding their content.
const noScript = new JSDOM(html);
assert.ok(noScript.window.document.documentElement.classList.contains('no-js'));
noScript.window.close();

// Exercise the actual watchdog when the decorative UI script never finishes.
let recover;
const recovered = boot({ beforeParse(window) {
  const schedule = window.setTimeout.bind(window);
  window.setTimeout = (callback, delay, ...args) => {
    if (delay === 2500) { recover = callback; return 0; }
    return schedule(callback, delay, ...args);
  };
} });
assert.equal(typeof recover, 'function', 'Missing independent loading watchdog');
recover();
assert.ok(recovered.dom.window.document.body.classList.contains('is-recovered'));
assert.match(html, /\.is-recovered \[data-reveal\][^{]*\{[^}]*opacity: 1/);
recovered.dom.window.close();
structure.window.close();

console.log(`PASS website smoke: ${html.length} bytes, unique IDs, anchors, runtime, demo, reduced motion, recovery`);
