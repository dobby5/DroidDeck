"use strict";
// Runs an add-on's compiled Kotlin tests in Node: node runner.js <test module> <manifest.json>
// kotlin.test hands its tests to describe/it; each test then gets a fresh in-memory `app`. Regular expressions follow the
// rules of DroidDeck's engine (addon-engine script/ScriptSandbox.kt, Patterns), so a test fails where the device would.

const fs = require("fs");
const path = require("path");

const [modulePath, manifestPath] = process.argv.slice(2);
const manifest = JSON.parse(fs.readFileSync(manifestPath, "utf8"));
const tests = [];
const skipped = [];

const NativeRegExp = RegExp;

function patternProblem(pattern, unicode) {
  let inClass = false;
  for (let i = 0; i < pattern.length; i++) {
    const c = pattern[i];
    if (c === "\\" && i + 1 < pattern.length) {
      const next = pattern[i + 1];
      const braced = pattern[i + 2] === "{";
      if (unicode && braced && (next === "p" || next === "P")) return "Unicode property escapes (\\p{…})";
      if (unicode && braced && next === "u") return "code point escapes (\\u{…})";
      if (next === "k" && pattern[i + 2] === "<") return "named groups";
      i++;
      continue;
    }
    const high = c >= "\uD800" && c <= "\uDBFF";
    if (inClass) {
      if (c === "]") inClass = false;
      if (unicode && high) return "characters outside the Basic Multilingual Plane, such as emoji, in a character class";
    } else {
      if (c === "[") inClass = true;
      if (pattern.startsWith("(?<=", i) || pattern.startsWith("(?<!", i)) return "lookbehind";
      if (pattern.startsWith("(?<", i)) return "named groups";
      if (unicode && high && "*+?{".includes(pattern[i + 2] || "")) return "quantifiers on characters outside the Basic Multilingual Plane, such as emoji";
    }
  }
  return null;
}

function EngineRegExp(pattern, flags) {
  if (pattern === undefined) return new NativeRegExp(pattern, flags);
  const source = pattern instanceof NativeRegExp ? pattern.source : String(pattern);
  const f = flags === undefined ? "" : String(flags);
  const problem = patternProblem(source, f.includes("u"));
  if (problem) throw new SyntaxError("/" + source + "/: DroidDeck's script engine has no " + problem);
  return new NativeRegExp(pattern, flags === undefined ? undefined : f.replace("u", ""));
}
EngineRegExp.prototype = NativeRegExp.prototype;
global.RegExp = EngineRegExp;
if (!globalThis.crypto) globalThis.crypto = require("crypto").webcrypto;
for (const name of ["Proxy", "Reflect", "WeakRef"]) delete global[name];

const DROP = Symbol("drop");

// The host's JsonShape (addon-engine runtime/JsonShape.kt): what app.net.request's `json` option keeps of a document.
function shape(value, spec) {
  const out = shaped(value, spec);
  return out === DROP ? null : out;
}

function shaped(value, spec) {
  if (spec === true) return value === undefined ? DROP : value;
  if (Array.isArray(spec)) {
    if (!Array.isArray(value)) return DROP;
    return value.map((v) => shaped(v, spec[0])).filter((v) => v !== DROP);
  }
  if (spec && typeof spec === "object") {
    if (!value || typeof value !== "object" || Array.isArray(value)) return DROP;
    const out = {};
    for (const [k, v] of Object.entries(value)) {
      const sub = k !== "$if" && spec[k] !== undefined ? spec[k] : spec["*"];
      if (sub === undefined) continue;
      const kept = shaped(v, sub);
      if (kept !== DROP) out[k] = kept;
    }
    const rules = spec["$if"];
    if (rules && Object.entries(rules).some(([k, allowed]) => !allowed.some((a) => a === (out[k] === undefined ? null : out[k])))) return DROP;
    return out;
  }
  throw new Error("a json shape is true, an object, or an array of one shape");
}

function notMocked(name) {
  return function () { throw new Error(name + " is not stubbed in this test; call testing.stub(\"" + name + "\") { … } first"); };
}

// Host functions that answer with a Promise: a stub's plain result fulfills it and a throw rejects it.
const ASYNC = new Set([
  "ui.dialog", "net.request", "addons.call", "packages.info", "packages.digest", "downloads.installApk", "downloads.fetch",
  "folders.pick", "folders.locate", "folders.holds", "folders.list", "folders.zipEntries", "folders.size", "folders.remove",
  "folders.copy", "folders.bytes", "folders.extract", "folders.walk", "packages.libraries", "desktop.install", "desktop.remove", "emulators.install", "emulators.remove", "library.games", "library.steamPlan", "library.export", "library.uninstall",
  "process.start", "process.run", "process.wait", "process.stop", "process.request", "process.freePort", "process.remove",
]);

function makeApp() {
  let state = {};
  const store = new Map();
  const files = new Map();
  const listeners = new Map();
  const logged = [];
  let handles = 0;
  const settings = {};
  for (const s of manifest.settings || []) if (s && typeof s.key === "string") settings[s.key] = s.default === undefined ? null : s.default;
  const clone = (v) => (v === undefined ? null : JSON.parse(JSON.stringify(v)));
  const walk = (p) => (p ? p.split(".") : []);
  const log = (level) => (...values) => { logged.push(level + " " + values.map(String).join(" ")); };
  const events = {
    on(name, fn) { const h = ++handles; listeners.set(h, { name, fn }); return h; },
    off(h) { listeners.delete(h); },
    emit(name, payload) { deliver(manifest.id + ":" + name, payload); },
  };
  const tables = new Map();
  let lastId = 0;
  const like = (pattern) => new RegExp("^" + pattern.replace(/\\(.)|([%_])|([^\\%_]+)/g, (m, esc, wild, text) =>
    esc ? esc.replace(/[.*+?^${}()|[\]\\]/g, "\\$&") : wild ? (wild === "%" ? "[\\s\\S]*" : "[\\s\\S]") : text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")) + "$");
  const holds = (v, c) => {
    if (c === null || typeof c !== "object" || Array.isArray(c)) return v === (c === undefined ? null : c);
    return Object.keys(c).every((op) => {
      const x = c[op];
      switch (op) {
        case "=": return v === x;
        case "!=": return v !== x;
        case "<": return v !== null && v < x;
        case "<=": return v !== null && v <= x;
        case ">": return v !== null && v > x;
        case ">=": return v !== null && v >= x;
        case "like": return typeof v === "string" && like(x).test(v);
        case "in": return x.includes(v);
        default: throw new Error("unknown comparison " + op);
      }
    });
  };
  const rows = (t) => { if (!tables.has(t)) tables.set(t, []); return tables.get(t); };
  const matching = (t, where) => rows(t).filter((r) => !where || Object.keys(where).every((k) => holds(r[k] === undefined ? null : r[k], where[k])));
  const db = {
    insert(t, row) { const r = Object.assign({}, clone(row), { id: ++lastId }); rows(t).push(r); deliver("storage.changed", { table: t }); return r.id; },
    query(t, q) {
      q = q || {};
      let list = matching(t, q.where);
      if (q.orderBy) list = list.slice().sort((a, b) => (a[q.orderBy] < b[q.orderBy] ? -1 : a[q.orderBy] > b[q.orderBy] ? 1 : 0) * (q.desc ? -1 : 1));
      const from = q.offset || 0;
      return clone(list.slice(from, from + (q.limit === undefined ? 100 : q.limit)));
    },
    update(t, where, values) { const m = matching(t, where); m.forEach((r) => Object.assign(r, clone(values))); if (m.length) deliver("storage.changed", { table: t }); return m.length; },
    delete(t, where) { const m = new Set(matching(t, where)); tables.set(t, rows(t).filter((r) => !m.has(r))); if (m.size) deliver("storage.changed", { table: t }); return m.size; },
    count: (t, where) => matching(t, where).length,
  };
  function deliver(name, payload) { for (const l of [...listeners.values()]) if (l.name === name) l.fn(clone(payload), name, null); }
  function stub(name, fn) {
    const [object, member] = name.split(".");
    if (!app[object] || typeof app[object][member] !== "function") throw new Error("app has no function " + name);
    app[object][member] = ASYNC.has(name)
      ? (...args) => { try { return Promise.resolve(fn(args)); } catch (e) { return Promise.reject(e); } }
      : (...args) => fn(args);
  }
  const helpers = { deliver, log: () => [...logged], shape, stub, entries: { library: [], desktop: [], tab: null } };
  const app = {
    addon: { id: manifest.id, version: manifest.version, apiVersion: manifest.apiVersion },
    log: { debug: log("D"), info: log("I"), warn: log("W"), error: log("E") },
    locale: { get: (key, ...args) => (args.length ? key + "(" + args.join(", ") + ")" : key), language: () => "en", number: (v, d) => Number(v).toFixed(d || 0) },
    state: {
      get(p) { let v = state; for (const k of walk(p)) { if (v == null) return null; v = v[k]; } return v === undefined ? null : clone(v); },
      set(p, value) {
        const keys = walk(p); let o = state;
        keys.slice(0, -1).forEach((k) => { if (typeof o[k] !== "object" || o[k] === null) o[k] = {}; o = o[k]; });
        if (keys.length === 0) state = clone(value) || {}; else o[keys[keys.length - 1]] = clone(value);
      },
      update(values) { for (const k of Object.keys(values)) state[k] = clone(values[k]); },
    },
    settings: {
      get: (k) => (k in settings ? clone(settings[k]) : null),
      set(k, v) { settings[k] = clone(v); deliver("settings.changed", { key: k, value: v }); },
      all: () => clone(settings),
    },
    storage: {
      get: (k) => (store.has(k) ? clone(store.get(k)) : null),
      set: (k, v) => { store.set(k, clone(v)); },
      remove: (k) => store.delete(k),
      keys: () => [...store.keys()],
    },
    db,
    files: {
      read(p) { if (!files.has(p)) throw new Error("'" + p + "' does not exist"); return files.get(p); },
      write(p, text) { files.set(p, String(text)); },
      append(p, text) { files.set(p, (files.get(p) || "") + String(text)); },
      list: (folder) => [...files.keys()].filter((p) => !folder || p.startsWith(folder + "/")).map((p) => ({ name: p, size: files.get(p).length, folder: false })),
      exists: (p) => files.has(p),
      delete(p) {
        let found = files.delete(p);
        for (const k of [...files.keys()]) if (k.startsWith(p + "/")) found = files.delete(k) || found;
        return found;
      },
      size: (p) => (files.has(p) ? Buffer.byteLength(files.get(p)) : 0),
      asset: (p) => {
        const root = path.dirname(path.resolve(manifestPath));
        const file = path.resolve(root, String(p));
        if (!file.startsWith(root + path.sep) || !fs.existsSync(file) || !fs.statSync(file).isFile()) return null;
        return fs.readFileSync(file, "utf8");
      },
    },
    events,
    tasks: {
      after(ms, fn) { return setTimeout(fn, ms); },
      every(ms, fn) { return setInterval(fn, Math.max(100, ms)); },
      cancel(h) { clearTimeout(h); clearInterval(h); },
    },
    ui: {
      open: notMocked("ui.open"), back: notMocked("ui.back"), toast: () => {}, dialog: notMocked("ui.dialog"), copy: () => {},
      browse: notMocked("ui.browse"), share: notMocked("ui.share"), showing: () => true,
    },
    navigation: { open: notMocked("navigation.open"), badge: () => {} },
    permissions: { has: (p) => (manifest.permissions || []).includes(p), list: () => [...(manifest.permissions || [])] },
    addons: { installed: () => null, call: notMocked("addons.call") },
    notify: { show: () => true, cancel: () => {} },
    net: { request: notMocked("net.request") },
    packages: {
      info: notMocked("packages.info"), digest: notMocked("packages.digest"), abis: () => ["arm64-v8a"], sdk: () => 34,
      launch: notMocked("packages.launch"), openSettings: notMocked("packages.openSettings"), canInstall: () => true,
      allowInstalls: notMocked("packages.allowInstalls"), uninstall: notMocked("packages.uninstall"),
      start: notMocked("packages.start"), libraries: notMocked("packages.libraries"), openStore: notMocked("packages.openStore"),
    },
    downloads: {
      installApk: notMocked("downloads.installApk"), fetch: notMocked("downloads.fetch"),
      status: () => null, list: () => [], cancel: () => false,
    },
    folders: {
      granted: () => [], storageRoot: () => "/storage/emulated/0", pick: notMocked("folders.pick"), release: () => false,
      stat: notMocked("folders.stat"), writable: notMocked("folders.writable"), locate: notMocked("folders.locate"),
      holds: notMocked("folders.holds"), list: notMocked("folders.list"), walk: notMocked("folders.walk"), size: notMocked("folders.size"), zipEntries: notMocked("folders.zipEntries"),
      remove: notMocked("folders.remove"), copy: notMocked("folders.copy"), access: () => true, askAccess: () => false,
      bytes: notMocked("folders.bytes"), extract: notMocked("folders.extract"), share: () => {}, unshare: () => false,
      shared: () => [], uri: (p, kind) => "content://launcher.addon" + (kind === "file" ? "files" : "documents") + p,
    },
    library: {
      games: notMocked("library.games"), refresh: () => {}, steamPlan: notMocked("library.steamPlan"),
      export: notMocked("library.export"), install: notMocked("library.install"), uninstall: notMocked("library.uninstall"),
    },
    launcher: { foreground: () => true, session: () => false, runtime: () => true, wifi: () => true },
    process: {
      paths: () => ({
        files: "/data/launcher/files/addons/data/addon/files", home: "/data/launcher/files/addons/data/addon/process",
        cache: "/data/launcher/cache/addons/addon", external: "/storage/emulated/0/Android/data/launcher/files",
        storage: ["/data/launcher", "/storage/emulated/0/Android/data/launcher"], addons: "/data/launcher/files/addons",
      }),
      canonical: (p) => p.replace(/\/+$/, "") || "/", has: () => true,
      start: notMocked("process.start"), run: notMocked("process.run"), wait: notMocked("process.wait"), stop: notMocked("process.stop"),
      kill: () => {}, running: () => [], request: notMocked("process.request"), freePort: notMocked("process.freePort"),
      remove: notMocked("process.remove"),
    },
    service: { start: () => true, update: () => true, stop: () => {}, running: () => false },
    web: { open: notMocked("web.open"), close: () => {} },
    session: {
      run: notMocked("session.run"), running: () => false, mount: (p, g) => g, unmount: () => false, mounts: () => [],
      guestPath: notMocked("session.guestPath"),
    },
    emulators: {
      list: () => [], start: notMocked("emulators.start"), romsFolder: () => null,
      install: notMocked("emulators.install"), remove: notMocked("emulators.remove"),
    },
    desktop: { installed: () => [], busy: () => false, install: notMocked("desktop.install"), remove: notMocked("desktop.remove") },
    entries: {
      set: (shelf, list, options) => { helpers.entries[shelf] = clone(list); if (shelf === "library") helpers.entries.tab = (options || {}).label || null; },
      clear: () => { helpers.entries.library = []; helpers.entries.desktop = []; },
    },
  };
  return { app, helpers };
}

function fresh() {
  const made = makeApp();
  global.app = made.app;
  global.testing = made.helpers;
  for (const level of ["log", "info", "debug", "warn", "error"]) {
    console[level] = (...values) => made.app.log[level === "log" ? "info" : level](...values);
  }
}

const print = console.log.bind(console);

const suites = [];
global.describe = (name, fn) => { suites.push(name); try { fn(); } finally { suites.pop(); } };
global.xdescribe = (name) => { skipped.push([...suites, name].filter(Boolean).join(" > ")); };
global.it = (name, fn) => { tests.push({ name: [...suites, name].filter(Boolean).join(" > "), fn }); };
global.xit = (name) => { skipped.push([...suites, name].filter(Boolean).join(" > ")); };

fresh();
require(path.resolve(modulePath));

(async function () {
  let failed = 0;
  for (const t of tests) {
    fresh();
    try {
      await t.fn();
      print("ok   " + t.name);
    } catch (e) {
      failed++;
      print("FAIL " + t.name);
      print("     " + String((e && e.stack) || e).split("\n").filter((l) => !l.includes("runner.js")).slice(0, 8).join("\n     "));
      const lines = global.testing.log();
      if (lines.length) print("     log: " + lines.slice(-10).join("\n          "));
    }
  }
  for (const name of skipped) print("skip " + name);
  print(tests.length + " tests, " + failed + " failed" + (skipped.length ? ", " + skipped.length + " skipped" : ""));
  process.exit(failed || tests.length === 0 ? 1 : 0);
})();
