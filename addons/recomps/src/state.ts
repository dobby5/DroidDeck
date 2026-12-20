// What the add-on knows: the merged catalog, the games the player has, the ports installed, and the jobs it runs in
// the Downloads queue. Pages are drawn from this through view.ts.
import * as catalog from "./catalog";
import { Apk, DataNeed, Json, Port } from "./catalog";
import * as match from "./match";
import * as apks from "./apk";
import * as data from "./data";
import { installError, cpuError } from "./text";
import { pause } from "./util";

const CHECK_EVERY_MS = 6 * 60 * 60 * 1000;
const CACHE_VERSION = 1;

export type JobKind = "apk" | "data" | "store";

export interface StoreJob {
  port: string;
  need: string | null;
  store: "steam" | "gog";
  id: string;
  os: "windows" | "linux" | "macos";
  branch: string;
  target: string;
  bytes: number;
  label: string;
}

export const S = {
  ports: [] as Port[],
  loading: false,
  loaded: false,
  found: {} as { [port: string]: match.Found[] },
  /** Every installed build of each port, the one the add-on last installed first. */
  installed: {} as { [port: string]: apks.Installed[] },
  conflicts: {} as { [port: string]: string[] },
  errors: {} as { [port: string]: string },
  info: new Map<string, DroidDeckAddon.PackageInfo>(),
  checkedAt: 0,
};

/** Called whenever something a page shows changed. */
let changed: () => void = () => {};

export function onChange(fn: () => void) {
  changed = fn;
}

function stored<T>(key: string, otherwise: T): T {
  return app.storage.get<T>(key) ?? otherwise;
}

export const delivered = () => stored<{ [key: string]: string }>("delivered", {});
export const partial = () => stored<string[]>("partial", []);
export const incompatible = () => stored<string[]>("incompatible", []);

export const deliveryKey = (portId: string, need: DataNeed | null) => `${portId}|${need ? need.id : ""}`;

export function deliveredAny(portId: string): boolean {
  const marks = partial();
  const d = delivered();
  return Object.keys(d).some((k) => k.startsWith(portId + "|") && !data.isPartial(marks, d[k]));
}

function markPartial(path: string) {
  app.storage.set("partial", data.begin(partial(), path));
}

function markDelivered(key: string, path: string, folder: boolean) {
  app.storage.set("partial", data.finish(partial(), path, folder));
  app.storage.set("delivered", { ...delivered(), [key]: path });
}

export function setError(portId: string, message: string | null) {
  if (message === null) delete S.errors[portId];
  else S.errors[portId] = message;
  changed();
}

export function jobKey(kind: JobKind, portId: string): string {
  return `${kind}.${portId.replace(/[^A-Za-z0-9_.-]/g, "_")}`.substring(0, 64);
}

let jobs: { [key: string]: DroidDeckAddon.DownloadStatus } | null = null;

/** Runs `fn` with every job read from one list of the queue, as a page of several hundred rows asks for each. */
export function withJobs<T>(fn: () => T): T {
  if (jobs !== null) return fn();
  jobs = {};
  for (const s of app.downloads.list()) jobs[s.key] = s;
  try {
    return fn();
  } finally {
    jobs = null;
  }
}

export function job(kind: JobKind, portId: string): DroidDeckAddon.DownloadStatus | null {
  const key = jobKey(kind, portId);
  return jobs !== null ? jobs[key] ?? null : app.downloads.status(key);
}

export const isActive = (s: DroidDeckAddon.DownloadStatus | null) => s !== null && (s.state === "queued" || s.state === "running" || s.state === "paused");

export function active(kind: JobKind, portId: string): DroidDeckAddon.DownloadStatus | null {
  const s = job(kind, portId);
  return isActive(s) ? s : null;
}

export function failed(kind: JobKind, portId: string): string | null {
  const s = job(kind, portId);
  return s && s.state === "failed" ? s.error : null;
}

// An action held while the player grants something in Android's settings. It runs when they come back with it granted;
// coming back without it drops the action, and with it the rest of an "Update all".
let waiting: { granted: () => boolean; action: () => void } | null = null;

export function whenAllowed(granted: () => boolean, ask: () => void, action: () => void) {
  if (granted()) {
    waiting = null;
    action();
    return;
  }
  waiting = { granted, action };
  ask();
}

export function resumeWaiting() {
  const w = waiting;
  waiting = null;
  if (!w) return;
  if (w.granted()) w.action();
  else queue.length = 0;
}

const read = (path: string): Json | null => (app.files.exists(path) ? (JSON.parse(app.files.read(path)) as Json) : null);

interface FeedMeta {
  etag: string | null;
  at: number;
}

/** A feed's shaped JSON, revalidated with its ETag; `changed` when the answer is new. */
async function feed(f: catalog.Feed, shape: DroidDeckAddon.JsonShape, force: boolean, offline: boolean): Promise<{ json: Json | null; changed: boolean }> {
  const file = `feeds/${f.id}.json`;
  const metas = stored<{ [id: string]: FeedMeta }>("feeds", {});
  const meta = metas[f.id];
  const cached = app.files.exists(file);
  if (offline || (cached && meta && !force && Date.now() - meta.at < CHECK_EVERY_MS)) return { json: read(file), changed: false };
  try {
    const headers: { [name: string]: string } = cached && meta && meta.etag ? { "If-None-Match": meta.etag } : {};
    const r = await app.net.request({ url: f.url, headers, timeout: 60000, json: shape });
    if (r.status === 304 && cached) {
      app.storage.set("feeds", { ...metas, [f.id]: { etag: meta ? meta.etag : null, at: Date.now() } });
      return { json: read(file), changed: false };
    }
    if (!r.ok || r.json === undefined || r.json === null) throw new Error(`HTTP ${r.status}`);
    app.files.write(file, JSON.stringify(r.json));
    app.storage.set("feeds", { ...metas, [f.id]: { etag: r.headers["etag"] ?? null, at: Date.now() } });
    return { json: r.json, changed: true };
  } catch (e) {
    app.log.warn(`${f.id}: ${e}`);
    return { json: read(file), changed: false };
  }
}

function list(v: Json | null | undefined, key: string): Json[] {
  const o = v && typeof v === "object" && !Array.isArray(v) ? (v as { [k: string]: Json })[key] : null;
  return Array.isArray(o) ? o : [];
}

/** The merged catalog, read in slices so no callback outlasts the engine's budget. */
async function build(recompa: Json | null, buddy: Json | null, plans: Json | null, abis: string[]): Promise<Port[]> {
  const ours: Port[] = [];
  const ports = list(recompa, "ports");
  for (let i = 0; i < ports.length; i += 40) {
    ours.push(...catalog.fromRecompa({ ports: ports.slice(i, i + 40) }, abis));
    await pause();
  }
  const android = plans ? catalog.androidPlans(plans) : {};
  await pause();
  const theirs: Port[] = [];
  const games = list(buddy, "games");
  for (let i = 0; i < games.length; i += 200) {
    theirs.push(...catalog.fromDecompBuddy({ games: games.slice(i, i + 200) }, android));
    await pause();
  }
  return catalog.withForkOverrides(catalog.merge(ours, theirs));
}

async function load(force: boolean, offline: boolean): Promise<Port[]> {
  const abis = app.packages.abis();
  const [a, b, c] = [
    await feed(catalog.RECOMPA, catalog.RECOMPA_SHAPE, force, offline),
    await feed(catalog.DECOMP_BUDDY, catalog.DECOMP_BUDDY_SHAPE, force, offline),
    await feed(catalog.DECOMP_BUDDY_PLANS, catalog.PLANS_SHAPE, force, offline),
  ];
  const cache = read("ports.json") as { version: number; abis: string[]; ports: Port[] } | null;
  if (cache && cache.version === CACHE_VERSION && cache.abis.join() === abis.join() && !a.changed && !b.changed && !c.changed) return cache.ports;
  const ports = await build(a.json, b.json, c.json, abis);
  if (ports.length) app.files.write("ports.json", JSON.stringify({ version: CACHE_VERSION, abis, ports }));
  return ports;
}

async function matches(ports: Port[]): Promise<{ [port: string]: match.Found[] }> {
  let games: DroidDeckAddon.Game[] = [];
  try {
    games = await app.library.games();
  } catch (e) {
    app.log.warn(`library: ${e}`);
  }
  const index = new match.Index(match.copies(games));
  const out: { [port: string]: match.Found[] } = {};
  for (let i = 0; i < ports.length; i++) {
    const f = match.find(ports[i], index);
    if (f.length) out[ports[i].id] = f;
    if (i % 150 === 149) await pause();
  }
  return out;
}

async function scanInstalled(ports: Port[]) {
  const portPackages = stored<{ [port: string]: string }>("portPackages", {});
  const names = catalog.unique(ports.flatMap(catalog.packages).concat(Object.keys(portPackages).map((k) => portPackages[k])))
    .filter(apks.validPackage);
  const info = new Map<string, DroidDeckAddon.PackageInfo>();
  for (let i = 0; i < names.length; i += 500) {
    for (const p of await app.packages.info(names.slice(i, i + 500))) info.set(p.name, p);
  }
  const facts: apks.Facts = {
    info, records: stored<{ [pkg: string]: apks.Record }>("records", {}), portPackages, digest: (pkg) => app.packages.digest(pkg).catch(() => null),
  };
  const installed: { [port: string]: apks.Installed[] } = {};
  const conflicts: { [port: string]: string[] } = {};
  for (const port of ports) {
    const mine = portPackages[port.id];
    if (!(mine && info.has(mine)) && !catalog.packages(port).some((p) => info.has(p))) continue;
    const r = await apks.scan(port, facts);
    if (r.installed.length) installed[port.id] = r.installed;
    if (r.conflicts.length) conflicts[port.id] = r.conflicts;
  }
  S.info = info;
  S.installed = installed;
  S.conflicts = conflicts;
}

let again = false;

/** Reads the catalogs (from the network when `force` or they are old), the library and the installed ports. */
export async function refresh(force = false, offline = false): Promise<void> {
  if (S.loading) {
    if (!offline) again = true;
    return;
  }
  S.loading = true;
  changed();
  try {
    const ports = await load(force, offline);
    const found = await matches(ports);
    S.ports = ports;
    S.found = found;
    await scanInstalled(ports);
    const sees = app.folders.access();
    app.storage.set("partial", data.prune(partial(), (p) => !sees || exists(p) || busyPath(p)));
    if (!offline) S.loaded = true;
    S.checkedAt = Date.now();
  } catch (e) {
    app.log.error(`refresh: ${e}`);
  } finally {
    S.loading = false;
    changed();
    if (again) {
      again = false;
      void refresh();
    }
  }
}

export async function refreshInstalled(): Promise<void> {
  if (!S.ports.length) return;
  await scanInstalled(S.ports);
  changed();
}

/** At most every 6 hours, once the catalogs were read before: an unchanged catalog costs three small requests. */
export function checkInBackground() {
  if (S.loading || Date.now() - S.checkedAt < CHECK_EVERY_MS || !app.files.exists("ports.json")) return;
  void refresh(S.loaded);
}

function exists(path: string): boolean {
  try {
    return app.folders.stat(path) !== null;
  } catch (e) {
    return true;
  }
}

function busyPath(path: string): boolean {
  return app.downloads.list().some((s) => isActive(s) && (s.key.startsWith("data.") || s.key.startsWith("store.")) && activeTargets[s.key] !== undefined && data.within(activeTargets[s.key], path));
}

const activeTargets: { [key: string]: string } = {};

export const installedOf = (portId: string) => S.installed[portId] ?? [];

export const firstInstalled = (portId: string): apks.Installed | null => installedOf(portId)[0] ?? null;

export function preferredApk(port: Port): Apk | null {
  return apks.preferredApk(port, firstInstalled(port.id), incompatible());
}

export function update(port: Port): Apk | null {
  const i = firstInstalled(port.id);
  return i ? apks.updateFor(port, i) : null;
}

export const updates = () => S.ports.filter((p) => update(p) !== null);

const queue: string[] = [];

/** One at a time: each update is a download and then Android's own install, which may ask to confirm. */
export async function updateAll(): Promise<void> {
  queue.length = 0;
  queue.push(...updates().map((p) => p.id));
  while (queue.length) {
    const id = queue.shift() as string;
    const port = S.ports.find((p) => p.id === id);
    const a = port ? update(port) : null;
    if (!port || !a) continue;
    const ok = await installApk(port, a);
    if (!ok) break;
  }
}

export const queued = () => queue.length;

function message(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}

/** Resolves false when the install did not finish, or waits on a permission first. */
export async function installApk(port: Port, a: Apk): Promise<boolean> {
  if (!app.packages.canInstall()) {
    whenAllowed(() => app.packages.canInstall(), () => app.packages.allowInstalls(), () => void installApk(port, a).then((ok) => { if (ok && queue.length) void updateAll(); }));
    return false;
  }
  setError(port.id, null);
  const zip = a.url.toLowerCase().endsWith(".zip") || a.fileName.toLowerCase().endsWith(".zip");
  try {
    const r = await app.downloads.installApk({
      key: jobKey("apk", port.id), label: app.locale.get("job_apk", port.name), size: a.size, cover: port.cover ?? undefined,
      url: a.url, sha256: a.sha256 ?? undefined,
      expect: { package: a.pkg ?? undefined, signers: a.signers.length ? a.signers : undefined },
      zip: zip ? { path: a.entryPath ?? undefined, entry: a.zipEntry ?? undefined, sha256: a.entrySha256 ?? undefined } : undefined,
    });
    const [info] = await app.packages.info([r.package]);
    if (info) {
      app.storage.set("records", { ...stored<{ [pkg: string]: apks.Record }>("records", {}), [r.package]: { tag: a.tag, repo: a.repo, versionCode: info.versionCode, updatedAt: info.updatedAt } });
    }
    app.storage.set("portPackages", { ...stored<{ [port: string]: string }>("portPackages", {}), [port.id]: r.package });
    return true;
  } catch (e) {
    const m = message(e);
    if (m !== "cancelled") setError(port.id, installError(m));
    if (cpuError(m) && a.pkg && incompatible().indexOf(a.pkg) < 0) app.storage.set("incompatible", incompatible().concat([a.pkg]));
    return false;
  } finally {
    await refreshInstalled();
  }
}

export interface CopyPlan {
  port: Port;
  need: DataNeed | null;
  source: string;
  /** A folder, or with `zip` the archive's path. */
  target: string;
  zip: boolean;
  only: string[];
  move: boolean;
  keepExisting: boolean;
}

function copyError(m: string, move: boolean): string {
  const missing = /^(.+) is not in (.+)$/.exec(m);
  if (missing) return app.locale.get("missing_file", missing[1]);
  if (m.indexOf("the target is inside the source") >= 0) return app.locale.get("overlap");
  if (m === "cancelled") return "";
  return app.locale.get(move ? "move_failed" : "copy_failed", m);
}

export async function copyData(c: CopyPlan): Promise<void> {
  const key = jobKey("data", c.port.id);
  const oneFile = c.need !== null && c.need.fileName !== null;
  const only = oneFile && c.need ? [c.need.fileName as string] : c.only;
  const result = c.zip ? c.target : oneFile ? data.join(c.target, data.baseName(only[0])) : c.target;
  if (c.keepExisting && data.isTreePartial(partial(), c.source)) {
    setError(c.port.id, app.locale.get("zip_source_incomplete"));
    return;
  }
  setError(c.port.id, null);
  // A ZIP and a single file are written beside their place and renamed into it, so only a folder can be left half done.
  if (!c.zip && !oneFile) markPartial(result);
  activeTargets[key] = result;
  const name = c.port.game.trim() || c.port.name;
  try {
    const r = await app.folders.copy({
      key, label: app.locale.get(c.move ? "job_move" : "job_copy", name), cover: c.port.cover ?? undefined,
      source: c.source, target: c.target, only, zip: c.zip, move: c.move, keepExisting: c.keepExisting, oneFile,
    });
    markDelivered(deliveryKey(c.port.id, c.need), r.path, !c.zip && !oneFile);
    if (r.origin && r.origin.whole) {
      app.log.info(`moved ${r.origin.store}:${r.origin.id} into ${r.path}; uninstalling what is left of it`);
      await app.library.uninstall(r.origin.store, r.origin.id).catch((e) => app.log.warn(`uninstall after move: ${e}`));
      void refresh(false, true);
    }
  } catch (e) {
    const m = copyError(message(e), c.move);
    if (m !== "") setError(c.port.id, m);
  } finally {
    delete activeTargets[key];
    changed();
  }
}

/** The game's files straight from Steam or GOG into `target`, without installing it; resumed after a restart. */
export async function fromStore(j: StoreJob): Promise<void> {
  const key = jobKey("store", j.port);
  const port = S.ports.find((p) => p.id === j.port);
  setError(j.port, null);
  markPartial(j.target);
  activeTargets[key] = j.target;
  app.storage.set("jobs", { ...stored<{ [key: string]: StoreJob }>("jobs", {}), [key]: j });
  try {
    const r = await app.library.export({
      key, label: j.label, size: j.bytes, cover: port && port.cover ? port.cover : undefined, store: j.store, id: j.id, target: j.target, os: j.os, branch: j.branch,
    });
    markDelivered(`${j.port}|${j.need ?? ""}`, r.path, true);
  } catch (e) {
    const m = message(e);
    if (m !== "cancelled") setError(j.port, m);
  } finally {
    delete activeTargets[key];
    const jobs = stored<{ [key: string]: StoreJob }>("jobs", {});
    delete jobs[key];
    app.storage.set("jobs", jobs);
    changed();
  }
}

export function resumeStoreJobs() {
  const jobs = stored<{ [key: string]: StoreJob }>("jobs", {});
  for (const key of Object.keys(jobs)) {
    if (!isActive(app.downloads.status(key))) void fromStore(jobs[key]);
  }
}

export function cancel(kind: JobKind, portId: string) {
  app.downloads.cancel(jobKey(kind, portId));
}

/** Ports of a game a Library page shows: by Steam app ID when the catalog names one, else by title. */
export function portsFor(store: string, id: string, title: string, steamAppId: number | null): Port[] {
  if (title.trim() === "" && steamAppId === null) return [];
  const copy: match.Copy = { store: steamAppId !== null ? "steam" : store, id: steamAppId !== null ? String(steamAppId) : id, title, folder: null };
  const index = new match.Index([copy]);
  return S.ports.filter((p) => match.find(p, index).length > 0);
}
