// What the pages show, built from state.ts: plain values for the screens, and the actions their buttons name.
import * as catalog from "./catalog";
import { Apk, DataNeed, Port } from "./catalog";
import { Found, isInstalled } from "./match";
import * as apks from "./apk";
import * as data from "./data";
import * as st from "./state";
import { S } from "./state";
import { branchFor, formatBytes, formatEta, formatSpeed, plainText } from "./text";
import { sortBy } from "./util";

const t = (key: DroidDeckAddon.LocaleKey, ...args: unknown[]) => app.locale.get(key, ...args);

export type Filter = "all" | "yours" | "installed" | "updates";
export type Sort = "suggested" | "popular" | "updated" | "added" | "title_asc" | "title_desc";
export const SORTS: Sort[] = ["suggested", "popular", "updated", "added", "title_asc", "title_desc"];

const STORES: { [id: string]: string } = {
  steam: "Steam", gog: "GOG", epic: "Epic", amazon: "Amazon", itch: "itch.io", humble: "Humble", ea: "EA", ubisoft: "Ubisoft", battlenet: "Battle.net",
};

export const storeLabel = (id: string) => STORES[id] ?? id.charAt(0).toUpperCase() + id.substring(1);

const originLabel = (origin: string) => (origin === "dos" ? "DOS" : origin === "mac" ? "Mac" : "PC");

export interface Row {
  port: Port;
  found: Found[];
  installed: apks.Installed | null;
}

export const rows = (): Row[] => S.ports.map((p) => ({ port: p, found: S.found[p.id] ?? [], installed: st.firstInstalled(p.id) }));

const local = (r: Row) => r.found.find(isInstalled) ?? null;

export function matchesQuery(r: Row, query: string): boolean {
  const words = query.trim().split(/\s+/).filter((w) => w !== "").map((w) => w.toLowerCase());
  if (words.length === 0) return true;
  const hay = catalog.titles(r.port).concat(catalog.repos(r.port)).map((s) => s.toLowerCase());
  return words.every((w) => hay.some((h) => h.indexOf(w) >= 0));
}

/** "Your games" are the ones still to set up: an installed port is under "Installed" instead. */
export function matchesFilter(r: Row, f: Filter): boolean {
  switch (f) {
    case "all": return true;
    case "yours": return r.found.length > 0 && r.installed === null;
    case "installed": return r.installed !== null;
    case "updates": return st.update(r.port) !== null;
  }
}

/** Installed ports first, then games whose files are on this device, then games the player owns. */
export function rank(r: Row): number {
  if (r.installed) return 0;
  if (local(r)) return 1;
  return r.found.length ? 2 : 3;
}

export type Status = "update" | "ready" | "installed" | "found" | "owned";

export function status(r: Row): Status | null {
  if (r.installed && st.update(r.port)) return "update";
  if (r.installed && st.deliveredAny(r.port.id)) return "ready";
  if (r.installed) return "installed";
  if (local(r)) return "found";
  return r.found.length ? "owned" : null;
}

const STATUS_TEXT: { [s in Status]: DroidDeckAddon.LocaleKey } = {
  update: "state_update", ready: "state_ready", installed: "filter_installed", found: "state_found", owned: "state_owned",
};
const STATUS_TONE: { [s in Status]: string } = { update: "warn", ready: "ok", installed: "ok", found: "busy", owned: "plain" };

interface Keyed {
  row: Row;
  name: string;
  rank: number;
  updated: string;
}

export function visible(list: Row[], query: string, filter: Filter, sort: Sort): Row[] {
  const byName = (a: Keyed, b: Keyed) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0);
  const desc = (f: (k: Keyed) => number | string) => (a: Keyed, b: Keyed) => (f(a) < f(b) ? 1 : f(a) > f(b) ? -1 : 0);
  const order: (a: Keyed, b: Keyed) => number = {
    suggested: (a: Keyed, b: Keyed) => a.rank - b.rank || b.row.port.downloads - a.row.port.downloads || byName(a, b),
    popular: (a: Keyed, b: Keyed) => b.row.port.downloads - a.row.port.downloads || byName(a, b),
    updated: (a: Keyed, b: Keyed) => desc((k) => k.updated)(a, b) || byName(a, b),
    added: (a: Keyed, b: Keyed) => desc((k) => k.row.port.added)(a, b) || byName(a, b),
    title_asc: byName,
    title_desc: (a: Keyed, b: Keyed) => byName(b, a),
  }[sort];
  // Each row's keys are worked out once: a sort of 500 rows compares several thousand pairs.
  const keyed = list.filter((r) => matchesQuery(r, query) && matchesFilter(r, filter))
    .map((r): Keyed => ({ row: r, name: r.port.name.toLowerCase(), rank: rank(r), updated: catalog.updated(r.port) }));
  return sortBy(keyed, order).map((k) => k.row);
}

const working = (id: string) => (["apk", "data", "store"] as st.JobKind[]).some((k) => st.active(k, id) !== null);

export interface Tile {
  id: string;
  name: string;
  cover: string;
  shot: string;
  badge: string;
  tone: string;
  store: string;
  line: string;
}

export function tile(r: Row): Tile {
  const p = r.port;
  const s = status(r);
  const u = st.update(p);
  const busy = working(p.id);
  const line = u && r.installed ? `${r.installed.tag ?? r.installed.version ?? ""} → ${u.tag}`
    : p.game.toLowerCase() !== p.name.toLowerCase() && p.game.trim() !== "" ? p.game : originLabel(p.origin);
  return {
    id: p.id, name: p.name, cover: p.cover ?? "", shot: p.screenshots[0] ?? "",
    badge: busy ? t("working") : s ? t(STATUS_TEXT[s]) : "", tone: busy ? "busy" : s ? STATUS_TONE[s] : "plain",
    store: r.found.length ? storeLabel(r.found[0].copy.store) : "", line,
  };
}

export interface ListState {
  query: string;
  filter: Filter;
  sort: Sort;
  /** The Library's button for a game with several ports shows just those, under the game's name. */
  only: { title: string; ids: string[] } | null;
}

export function list(v: ListState) {
  const all = rows();
  const searched = all.filter((r) => matchesQuery(r, v.query) && (v.only === null || v.only.ids.indexOf(r.port.id) >= 0));
  const shown = visible(searched, "", v.filter, v.sort);
  const count = (f: Filter) => searched.filter((r) => matchesFilter(r, f)).length;
  const counts = { all: count("all"), yours: count("yours"), installed: count("installed"), updates: count("updates") };
  const pending = st.updates().length;
  const note = all.length === 0 ? (S.loading ? "" : t("empty"))
    : shown.length === 0 ? t(v.filter === "yours" && v.query.trim() === "" ? "none_yours" : "none_here") : "";
  return {
    shown: shown.map(tile), count: shown.length, counts, loading: S.loading && all.length === 0, note,
    allLabel: v.only ? `${v.only.title} · ${counts.all}  ✕` : `${t("filter_all")} · ${counts.all}`,
    updates: pending, updateAll: t("update_all", pending), updating: S.ports.some((p) => st.active("apk", p.id) !== null),
    sorts: SORTS.map((s) => ({ value: s, label: t(`sort_${s}` as DroidDeckAddon.LocaleKey) })),
  };
}

/** What a job is doing, as the Downloads queue sees it: bytes, speed and time left. */
export function jobText(d: DroidDeckAddon.DownloadStatus, kind: st.JobKind): string {
  const out: string[] = [];
  if (d.state === "queued") out.push(t("job_queued", Math.max(d.position, 1)));
  else if (d.state === "paused") out.push(t("job_paused"));
  else if (d.stage === "install" && kind === "apk") out.push(t("waiting_android"));
  else if (d.total > 0) out.push(`${formatBytes(d.done)} / ${formatBytes(d.total)}`);
  else out.push(t(kind === "apk" ? "downloading_apk" : "copying_start"));
  if (d.speed > 0) out.push(formatSpeed(d.speed));
  if (d.eta >= 0 && d.state === "running") out.push(t("left", formatEta(d.eta)));
  return out.join(" · ");
}

// The detail page keeps the player's choices per need, and the answers of slow questions it asked the host.
interface Choices {
  source: string | null;
  sourcePicked: boolean;
  customSource: string | null;
  remote: "steam" | "gog" | null | undefined;
  dest: Dest | undefined;
  customDest: string | null;
  onlyNamed: boolean;
  move: boolean;
  branch: string | null;
  open: { [row: string]: boolean };
}

type Dest = "port" | "new" | "zip" | "custom";

const choices: { [key: string]: Choices } = {};
const picked: { [port: string]: { repo: string; pkg: string | null } } = {};
const answers: { [key: string]: unknown } = {};
const asking: { [key: string]: boolean } = {};
let redraw: () => void = () => {};

export function onRedraw(fn: () => void) {
  redraw = fn;
}

/** The host's answer to `key`, asked once with `ask`; undefined until it comes, and the page is drawn again then. */
function answer<T>(key: string, ask: () => Promise<T>): T | undefined {
  if (key in answers) return answers[key] as T;
  if (!asking[key]) {
    asking[key] = true;
    ask().then((v) => { answers[key] = v; }, (e) => { app.log.debug(`${key}: ${e}`); answers[key] = null; })
      .then(() => { delete asking[key]; redraw(); });
  }
  return undefined;
}

/** Forgets what the host said about files and folders, after a job ended or the player came back to DroidDeck. */
export function forgetDisk() {
  for (const k of Object.keys(answers)) if (!k.startsWith("plan:")) delete answers[k];
}

const actions = new Map<string, () => void>();

export function run(id: string) {
  const a = actions.get(id);
  if (a) a();
}

function action(id: string, fn: () => void): string {
  actions.set(id, fn);
  return id;
}

interface Button {
  has: boolean;
  text: string;
  id: string;
  enabled: boolean;
  link: boolean;
}

const noButton: Button = { has: false, text: "", id: "", enabled: false, link: false };

const button = (text: string, id: string, fn: () => void, enabled = true): Button => ({ has: true, text, id: action(id, fn), enabled, link: false });

interface Step {
  state: "ok" | "warn" | "busy";
  title: string;
  detail: string;
  tag: string;
  button: Button;
  second: Button;
  last: boolean;
}

const step = (state: Step["state"], title: string, detail: string | null, tag: string, b: Button = noButton, second: Button = noButton): Step =>
  ({ state, title, detail: detail ?? "", tag, button: b, second, last: false });

const downloadsLink = (portId: string): Button => ({ has: true, text: t("see_downloads"), id: action(`downloads:${portId}`, () => app.navigation.open("downloads")), enabled: true, link: true });

interface Option {
  kind: "choice" | "note";
  label: string;
  status: string;
  selected: boolean;
  enabled: boolean;
  copy: string;
  id: string;
}

const option = (label: string, status: string | null, selected: boolean, id: string, fn: () => void, enabled = true, copy: string | null = null): Option =>
  ({ kind: "choice", label, status: status ?? "", selected, enabled, copy: copy ?? "", id: action(id, fn) });

const note = (text: string): Option => ({ kind: "note", label: text, status: "", selected: false, enabled: false, copy: "", id: "" });

interface EditRow {
  label: string;
  value: string;
  open: boolean;
  toggle: string;
  toggleText: string;
  options: Option[];
}

interface Files {
  steps: Step[];
  done: boolean;
  zipToImport: boolean;
  group: { title: string; aboutTitle: string; about: string; rows: EditRow[] };
}

function root(): string {
  return app.folders.storageRoot();
}

function message(e: unknown) {
  return e instanceof Error ? e.message : String(e);
}

/** Asks for all-files access first; the action runs when the player comes back with it. */
function withAccess(fn: () => void) {
  st.whenAllowed(() => app.folders.access(), () => { app.folders.askAccess(); }, fn);
}

/** `path` itself when a granted folder holds it, else the folder the player confirms for it (null when they cancel). */
async function granted(path: string, title: string): Promise<string | null> {
  if (app.folders.granted().some((g) => data.within(path, g))) return path;
  return app.folders.pick({ title, suggested: path });
}

const stagingRoot = () => data.join(root(), data.STAGING);

/** A target under DroidDeck's staging folder: one confirmation covers every port's. */
async function grantedTarget(target: string, title: string): Promise<string | null> {
  const base = stagingRoot();
  if (data.within(target, base) && !app.folders.granted().some((g) => data.within(target, g))) {
    const got = await app.folders.pick({ title, suggested: base });
    if (got === null) return null;
    return got === base ? target : data.join(got, target.substring(base.length + 1));
  }
  return granted(target, title);
}

async function holdsGame(dir: string, need: DataNeed | null, marks: string[]): Promise<boolean> {
  const s = app.folders.stat(dir);
  if (!s || s.kind !== "folder") return false;
  if (need && need.fileName !== null) {
    const f = await app.folders.locate(dir, need.fileName);
    return f !== null && app.folders.stat(f)?.kind === "file" && !data.isPartial(marks, f);
  }
  if (data.isPartial(marks, dir)) return false;
  if (need && need.names.length) {
    for (const n of need.names) {
      const f = await app.folders.locate(dir, n);
      if (f === null || data.isPartial(marks, f)) return false;
    }
    return true;
  }
  return (await app.folders.size(dir)) > 0;
}

async function safely<T>(fn: () => Promise<T>, otherwise: T): Promise<T> {
  try {
    return await fn();
  } catch (e) {
    return otherwise;
  }
}

interface ZipInput {
  file: string;
  isZip: boolean;
}

async function openSa2Input(files: string[]): Promise<ZipInput | null> {
  for (const f of files) {
    if (!f.toLowerCase().endsWith(".zip") || app.folders.stat(f)?.kind !== "file") continue;
    if (data.openSa2Zip(await app.folders.zipEntries(f))) return { file: f, isZip: true };
  }
  for (const f of files) {
    if (app.folders.stat(f)?.kind !== "folder") continue;
    const exe = await app.folders.locate(f, "sonic2app.exe");
    const resource = data.join(f, "resource");
    if (exe !== null && (app.folders.stat(exe)?.size ?? 0) > 0 && app.folders.stat(resource)?.kind === "folder" && (await app.folders.size(resource)) > 0) {
      return { file: f, isZip: false };
    }
  }
  return null;
}

// A build's own folder under Android/data, media or obb.
const APP_FOLDER = /\/Android\/(data|media|obb)\//;

function files(r: Row, need0: DataNeed | null, a: Apk | null, inst: apks.Installed | null, several: boolean): Files {
  const p = r.port;
  const need = need0 ? data.forBuild(need0, catalog.packages(p), a ? a.pkg : null) : null;
  const key = `${p.id}/${need ? need.id : ""}`;
  const u = (choices[key] = choices[key] ?? {
    source: null, sourcePicked: false, customSource: null, remote: undefined, dest: undefined, customDest: null, onlyNamed: false, move: false, branch: null, open: {},
  });
  const rootPath = root();
  const zipImport = (need === null || need.fileName === null) && data.openSa2UsesZip(a);
  // DroidDeck's store installs are Windows builds, so a port that needs the macOS or Linux build is not offered them.
  // A port that runs only one store's build is never offered another store's copy, download or install.
  const onlyStore = catalog.storeOnly(p, need);
  const usable = r.found.filter((f) => onlyStore === null || f.copy.store === onlyStore);
  const localCopies = need && need.os !== null ? [] : usable.filter(isInstalled);
  const ownedOnly = usable.filter((f) => !isInstalled(f));
  const folders = localCopies.map((f) => f.copy.folder as string);
  const source = u.sourcePicked ? u.customSource : u.source !== null && folders.indexOf(u.source) >= 0 ? u.source : folders[0] ?? null;
  const steamCopy = usable.find((f) => f.copy.store === "steam" && f.copy.id !== null);
  const steamAppId = steamCopy ? steamCopy.copy.id : null;
  const os = need && need.os !== null ? (need.os as "linux" | "macos") : "windows";
  const osName = os === "macos" ? "macOS" : os === "linux" ? "Linux" : "Windows";
  // GOG installs the Windows build, so it can download straight into the folder only for ports that use that build.
  const gog = os === "windows" ? usable.find((f) => f.copy.store === "gog" && f.copy.id !== null) ?? null : null;
  const remote = u.remote !== undefined ? u.remote : u.sourcePicked || localCopies.length ? null : steamAppId !== null ? "steam" : gog ? "gog" : null;
  const fromSteam = remote === "steam" && steamAppId !== null;
  const publicPlan = steamAppId !== null ? answer(`plan:${steamAppId}|${os}|public`, () => app.library.steamPlan(steamAppId, os, "public")) : undefined;
  const branches = publicPlan ? publicPlan.branches : [];
  const suggested = branches.length ? branchFor((need ? catalog.needText(need) : "") + "\n" + p.description, branches) : null;
  const branch = u.branch ?? suggested ?? "public";
  const plan = steamAppId === null ? undefined : branch === "public" ? publicPlan
    : answer(`plan:${steamAppId}|${os}|${branch}`, () => app.library.steamPlan(steamAppId, os, branch));
  const sourceSize = source !== null ? answer<number>(`size:${source}`, () => app.folders.size(source)) ?? 0 : 0;
  const portFolder = need ? need.path : null;
  const kind = data.kindOf(portFolder);
  const ownerPkg = data.packageOfFolder(portFolder);
  const ownerInstalled = ownerPkg !== null && S.info.has(ownerPkg);
  const portTarget = portFolder !== null ? data.defaultTarget(p, need, rootPath) : null;
  const sdk = app.packages.sdk();
  const portWritable = portTarget !== null && data.mayWrite(portFolder, sdk, ownerInstalled);
  const zipFits = need === null || need.zipOk || need.delivery === "in_app_picker";
  let dest: Dest = u.dest ?? (zipImport && remote === null ? "zip" : portTarget !== null && portWritable ? "port" : need && need.wantsZip && zipFits ? "zip" : "new");
  // A store download is written as a folder: a ZIP chosen before it gives way to a new folder.
  if (remote !== null && dest === "zip") dest = "new";
  if (dest === "port" && !portWritable) dest = "new";
  const present = source !== null && need && need.fileName === null && need.names.length
    ? answer<string[]>(`holds:${source}|${need.names.join("|")}`, () => app.folders.holds(source, need.names)) ?? [] : [];
  const sourceStore = localCopies.find((f) => f.copy.folder === source)?.copy.store ?? null;
  const stagingPath = data.staging(p, rootPath);
  const target = dest === "port" ? portTarget : dest === "custom" ? u.customDest : stagingPath;
  const zip = dest === "zip" && remote === null;
  const preserveZip = zipImport && zip;
  const moveFiles = u.move && !preserveZip;
  const running: st.JobKind | null = st.active("data", p.id) ? "data" : st.active("store", p.id) ? "store" : null;
  const mayWrite = app.folders.access();
  const name = p.game.trim() || p.name;
  const zipTarget = (to: string) => (to.toLowerCase().endsWith(".zip") ? to : to + ".zip");

  let goLabel: string;
  let goEnabled: boolean;
  let go: () => void;
  if (fromSteam) {
    const bytes = plan ? (plan.downloadBytes > 0 ? plan.downloadBytes : plan.installBytes) : 0;
    goLabel = bytes > 0 ? t("steam_go", formatBytes(bytes)) : t("steam_go_unknown");
    goEnabled = !!plan && plan.error === null && target !== null;
    go = () => withAccess(() => void grantedTarget(target as string, t("to")).then((to) => { if (to) void st.fromStore({
      port: p.id, need: need ? need.id : null, store: "steam", id: steamAppId as string, os, branch, target: to, bytes,
      label: t("job_store", name, os === "windows" ? "Steam" : osName),
    }); }));
  } else if (remote === "gog" && gog) {
    goLabel = t("store_go", "GOG");
    goEnabled = target !== null;
    go = () => withAccess(() => void grantedTarget(target as string, t("to")).then((to) => { if (to) void st.fromStore({
      port: p.id, need: need ? need.id : null, store: "gog", id: gog.copy.id as string, os: "windows", branch: "public", target: to, bytes: 0,
      label: t("job_store", name, "GOG"),
    }); }));
  } else {
    goLabel = moveFiles && sourceSize > 0 ? t("move_size", formatBytes(sourceSize)) : moveFiles ? t("move")
      : sourceSize > 0 ? t("copy_size", formatBytes(sourceSize)) : t("copy");
    goEnabled = source !== null && target !== null;
    go = () => {
      const from = source as string;
      const names = u.onlyNamed ? present : [];
      const move = moveFiles;
      withAccess(() => void grantedTarget(target as string, t("to")).then((to) => {
        if (to) void st.copyData({ port: p, need, source: from, target: zip ? zipTarget(to) : to, zip, only: names, move, keepExisting: preserveZip });
      }));
    };
  }
  const goButton = (label: string) => button(label, `go:${key}`, go, goEnabled);
  const sourceLine: string | null = fromSteam ? t(need && need.os !== null ? "from_steam_os" : "from_steam", osName)
    : remote === "gog" ? t("from_store", "GOG")
    : source !== null ? (() => { const f = localCopies.find((c) => c.copy.folder === source); return f ? `${storeLabel(f.copy.store)} · ${f.copy.title}` : source; })() : null;
  const portLabel = (): DroidDeckAddon.LocaleKey => (need && need.pathSource === "instructions" ? "to_text_folder" : need && need.pathSource === "decomp_buddy" ? "to_buddy_folder" : "to_port_folder");
  const destLabel = t(dest === "port" ? portLabel() : dest === "new" ? "to_new_folder" : dest === "zip" ? (zipImport ? "to_zip_in_folder" : "to_zip") : "to_choose");
  const zipPath = zipImport ? data.parent(stagingPath) : stagingPath + ".zip";
  const destPath = dest === "zip" ? zipPath : target;

  // Files copied before, or by hand, count when the port's folder or the staging one has them.
  const marks = st.partial();
  const recorded0 = st.delivered()[st.deliveryKey(p.id, need)] ?? null;
  // A copy into another build's private folder doesn't serve this one.
  const recorded = recorded0 !== null && APP_FOLDER.test(recorded0) && (portTarget === null || !data.within(recorded0, portTarget)) ? null : recorded0;
  const diskKey = `disk:${key}|${portTarget}|${recorded}|${marks.join("|")}|${zipImport}`;
  let zipInput: ZipInput | null = null;
  let out: string | null = null;
  if (running === null) {
    if (zipImport) {
      zipInput = answer(diskKey, () => openSa2Input([recorded, stagingPath + ".zip", stagingPath].filter((f): f is string => f !== null)
        .filter((f, i, all) => all.indexOf(f) === i && !data.isTreePartial(marks, f)))) ?? null;
      out = zipInput ? zipInput.file : null;
    } else {
      out = answer(diskKey, async () => {
        if (recorded !== null) {
          const s = app.folders.stat(recorded);
          if (s && (s.kind === "folder" ? await safely(() => holdsGame(recorded, need, marks), false) : !data.isPartial(marks, recorded))) return recorded;
        }
        for (const dir of [portTarget, stagingPath]) {
          if (dir !== null && await safely(() => holdsGame(dir, need, marks), false)) return dir;
        }
        const z = stagingPath + ".zip";
        if (!data.isPartial(marks, z) && zipFits && app.folders.stat(z)?.kind === "file" && data.zipHoldsGame(await app.folders.zipEntries(z), need)) return z;
        return null;
      }) ?? null;
    }
  }
  const stepTitle = (k: DroidDeckAddon.LocaleKey) => (several && need ? `${t(k)}: ${need.label}` : t(k));
  const error = st.failed("data", p.id) ?? st.failed("store", p.id) ?? (S.errors[p.id] ?? null);
  const steps: Step[] = [];
  if (out === null && running === null && !mayWrite) {
    steps.push(step("warn", t("check_files_access"), t("check_files_access_detail"), "port-check-files-access",
      button(t("allow"), `access:${key}`, () => { app.folders.askAccess(); })));
  }
  const owned = localCopies.length === 0 && !(need && need.os !== null)
    ? ownedOnly.find((f) => (steamAppId === null || f.copy.store !== "steam") && (gog === null || f.copy.store !== "gog")) ?? null : null;
  const tag = "port-check-files";
  const runningJob = running ? st.job(running, p.id) : null;
  if (running !== null && runningJob) {
    const moving = st.active("data", p.id) && u.move;
    steps.push(step("busy", stepTitle(moving ? "check_files_busy_move" : "check_files_busy"), jobText(runningJob, running), tag,
      downloadsLink(p.id), button(t("cancel"), `cancel-files:${key}`, () => st.cancel(running, p.id))));
  } else if (zipInput && !zipInput.isZip) {
    const folder = zipInput.file;
    const sameZip = zip && source === folder && target === folder;
    steps.push(step("warn", t("zip_needed"), error ?? t("zip_needed_detail"), tag,
      button(t("make_zip"), `make-zip:${key}`, () => withAccess(() => void st.copyData({
        port: p, need, source: folder, target: zipTarget(folder), zip: true, only: [], move: false, keepExisting: true,
      }))),
      !sameZip && goEnabled ? goButton(goLabel) : noButton));
  } else if (zipInput && zipInput.isZip) {
    steps.push(step("ok", t("zip_import"), [error, t("zip_import_detail", zipInput.file)].filter((x) => x).join("\n"), tag,
      goEnabled ? goButton(t(moveFiles ? "move_again" : "copy_again")) : noButton));
  } else if (out !== null) {
    const picker = (need !== null && need.delivery === "in_app_picker") || data.within(out, data.parent(stagingPath));
    steps.push(step("ok", stepTitle("check_files_ok"), [t("copied", out), picker ? t("copied_pick", p.name) : null].filter((x) => x).join("\n"), tag,
      goButton(t(moveFiles ? "move_again" : "copy_again"))));
  } else if (sourceLine !== null) {
    steps.push(step("warn", stepTitle("check_files"), error ?? [sourceLine, destPath].filter((x) => x).join(" → "), tag, goButton(goLabel)));
  } else if (owned) {
    steps.push(step("warn", stepTitle("check_files_get"), t("owned_install_first", storeLabel(owned.copy.store)), tag,
      button(t("install_game", storeLabel(owned.copy.store)), `install-game:${key}`, () => {
        try { app.library.install(owned.copy.store, owned.copy.id as string); } catch (e) { app.ui.toast(message(e)); }
      })));
  } else {
    steps.push(step("warn", stepTitle("check_files_find"), t("no_copy"), tag, button(t("to_choose"), `pick-source:${key}`, () => pickSource(u))));
  }
  // Files outside Download reach the port by path, which takes its own file access; Download is for its picker.
  const pkg = inst ? inst.pkg : null;
  if (!zipImport && out !== null && pkg !== null && !data.within(out, data.parent(stagingPath))) {
    const access = apks.storageAccess(S.info.get(pkg), sdk);
    if (access !== null) {
      steps.push(step(access === "all_files" ? "ok" : "warn", t("access_open", p.name), t(access === "all_files" ? "access_all_files" : "access_storage", p.name), "port-check-access",
        button(t("allow"), `file-access:${key}`, () => { app.packages.openSettings(pkg, access === "all_files" ? "allFiles" : "details"); })));
    }
  }

  const about: string[] = [];
  if (need) {
    if (zipImport) about.push(t("opensa2_instructions"));
    else if (need.instructions.trim() !== "") about.push(plainText(need.instructions));
    if (need.fileName !== null) about.push(t("needs_file", need.fileName));
  } else about.push(t("needs_unknown"));
  if (need && need.os !== null) about.push(t("needs_os", need.os === "macos" ? "macOS" : "Linux", name));
  if (onlyStore !== null) about.push(t("needs_store", p.name, storeLabel(onlyStore)));

  const rowsOut: EditRow[] = [];
  const edit = (id: string, label: string, value: string, options: Option[]) => {
    const open = !!u.open[id];
    rowsOut.push({ label, value, open, toggle: action(`toggle:${key}:${id}`, () => { u.open[id] = !open; redraw(); }), toggleText: t(open ? "hide" : "change"), options });
  };
  const set = (fn: () => void) => () => { fn(); redraw(); };
  const fromOptions: Option[] = localCopies.map((f, i) => {
    const folder = f.copy.folder as string;
    const how = t(f.how === "exact" ? "match_exact" : "match_title");
    const where = source === folder && sourceSize > 0 ? t("source_size", folder, formatBytes(sourceSize)) : folder;
    return option(`${storeLabel(f.copy.store)} · ${f.copy.title}`, `${how} · ${where}`, remote === null && source === folder, `src:${key}:${i}`,
      set(() => { u.source = folder; u.sourcePicked = false; u.remote = null; }), true, folder);
  });
  if (steamAppId !== null) {
    const status = plan === undefined ? t("steam_checking") : plan === null ? "" : plan.error !== null ? plan.error
      : plan.downloadBytes <= 0 ? t("steam_disk", formatBytes(plan.installBytes)) : t("steam_size", formatBytes(plan.downloadBytes), formatBytes(plan.installBytes));
    fromOptions.push(option(need && need.os !== null ? t("from_steam_os", osName) : t("from_steam"), status, fromSteam, `src-steam:${key}`, set(() => { u.remote = "steam"; })));
    if (fromSteam && branches.length > 1) {
      fromOptions.push(note(t("steam_version")));
      sortBy(branches, (a, b) => order(a.name) - order(b.name)).forEach((b) => {
        const label = b.name === "public" ? t("steam_latest") : b.description.trim() || b.name;
        fromOptions.push(option(label, b.name === suggested ? t("suggested") : null, branch === b.name, `branch:${key}:${b.name}`, set(() => { u.branch = b.name; })));
      });
    }
  }
  function order(name: string) {
    return name === "public" ? 0 : name === suggested ? 1 : 2;
  }
  if (gog) fromOptions.push(option(t("from_store", "GOG"), null, remote === "gog", `src-gog:${key}`, set(() => { u.remote = "gog"; })));
  if (u.customSource !== null) {
    const c = u.customSource;
    fromOptions.push(option(t("from_folder"), c, remote === null && source === c, `src-custom:${key}`, set(() => { u.source = c; u.sourcePicked = true; u.remote = null; }), true, c));
  }
  fromOptions.push(option(t("from_choose"), null, false, `src-pick:${key}`, () => pickSource(u)));
  edit("from", t("from"), sourceLine ?? t("no_copy"), fromOptions);
  if (present.length && remote === null) {
    edit("what", t("what"), u.onlyNamed ? present.join(", ") : t("what_all"), [
      option(t("what_all"), null, !u.onlyNamed, `what-all:${key}`, set(() => { u.onlyNamed = false; })),
      option(t("what_named"), present.join(", "), u.onlyNamed, `what-named:${key}`, set(() => { u.onlyNamed = true; })),
    ]);
  }
  if (remote === null && source !== null) {
    const how: Option[] = [option(t("how_copy"), t("how_copy_detail"), !moveFiles, `how-copy:${key}`, set(() => { u.move = false; }))];
    if (!preserveZip) {
      how.push(option(t("how_move"), sourceStore !== null ? t("how_move_store", storeLabel(sourceStore)) : t("how_move_folder"), moveFiles, `how-move:${key}`,
        set(() => { u.move = true; })));
    }
    edit("how", t("how"), t(moveFiles ? "how_move" : "how_copy"), how);
  }
  const privateNote = portTarget !== null && kind === "app_private" && sdk >= 30 ? t("private_folder", portFolder ?? "", stagingPath) : null;
  const toOptions: Option[] = [];
  if (portTarget !== null) {
    const hint = need && (need.pathSource === "instructions" || need.pathSource === "decomp_buddy") ? t("suggested") : null;
    toOptions.push(option(t(portLabel()), [portTarget, hint].filter((x) => x).join(" · "), dest === "port", `dest-port:${key}`, set(() => { u.dest = "port"; }), portWritable, portTarget));
    if (privateNote !== null) toOptions.push(note(privateNote));
    else if (kind === "app_private" && !ownerInstalled) toOptions.push(note(t("private_install_first", p.name)));
    else if (kind === "app_private") toOptions.push(note(t("private_removed")));
    else if (dest === "port") toOptions.push(note(t("public_folder")));
  }
  toOptions.push(option(t("to_new_folder"), stagingPath, dest === "new", `dest-new:${key}`, set(() => { u.dest = "new"; }), true, stagingPath));
  if (zipFits && remote === null) toOptions.push(option(t(zipImport ? "to_zip_in_folder" : "to_zip"), zipPath, dest === "zip", `dest-zip:${key}`, set(() => { u.dest = "zip"; }), true, zipPath));
  toOptions.push(option(t("to_choose"), u.customDest, dest === "custom", `dest-pick:${key}`, () => {
    void app.folders.pick({ title: t("to_choose") }).then((d) => { if (d !== null) { u.customDest = d; u.dest = "custom"; redraw(); } });
  }, true, u.customDest));
  edit("to", t("to"), [destLabel, destPath].filter((x) => x).join(" · ") + (privateNote !== null ? "\n" + privateNote : ""), toOptions);

  return {
    steps, done: out !== null && (!zipImport || (zipInput !== null && zipInput.isZip)), zipToImport: zipInput !== null && zipInput.isZip,
    group: {
      title: several && need ? need.label : t("section_files"), aboutTitle: need ? need.label : t("section_files"), about: about.join("\n"), rows: rowsOut,
    },
  };
}

function pickSource(u: Choices) {
  void app.folders.pick({ title: t("from_choose") }).then((d) => {
    if (d === null) return;
    u.customSource = d;
    u.source = d;
    u.sourcePicked = true;
    u.remote = null;
    redraw();
  });
}

function appSteps(r: Row, a: Apk | null, inst: apks.Installed | null, switching: boolean, upd: Apk | null): Step[] {
  const p = r.port;
  const j = st.active("apk", p.id);
  const filesError = st.failed("data", p.id) ?? st.failed("store", p.id);
  const err = st.failed("apk", p.id) ?? (S.errors[p.id] !== undefined && S.errors[p.id] !== filesError ? S.errors[p.id] : null);
  const conflict = a !== null && a.pkg !== null && (S.conflicts[p.id] ?? []).indexOf(a.pkg) >= 0;
  // An update asks for the permission when it is pressed; listed here it would hold a playable port below "ready".
  const wantsInstall = inst === null || switching;
  const out: Step[] = [];
  if (wantsInstall && !app.packages.canInstall() && j === null) {
    out.push(step("warn", t("check_installs"), t("check_installs_detail"), "port-check-installs",
      button(t("allow"), `allow-installs:${p.id}`, () => { app.packages.allowInstalls(); })));
  }
  const size = a && a.size > 0 ? formatBytes(a.size) : null;
  if (j !== null) out.push(step("busy", t("check_app_busy"), jobText(j, "apk"), "port-check-app", downloadsLink(p.id)));
  else if (inst === null) {
    out.push(step("warn", t("check_app"), err ?? (conflict ? t("package_conflict") : [size, t("check_app_detail")].filter((x) => x).join(" · ")), "port-check-app"));
  } else if (inst.trust === "unverified" && a !== null && !switching) {
    out.push(step("warn", t("check_app_ok"), err ?? t("unverified"), "port-check-app", button(t("reinstall"), `reinstall:${p.id}`, () => void st.installApk(p, a))));
  } else if (inst.trust === "old_key") out.push(step("warn", t("check_app_ok"), t("old_key"), "port-check-app"));
  else if (inst.trust === "unknown_signer") out.push(step("warn", t("check_app_ok"), t("unknown_signer"), "port-check-app"));
  else if (err !== null) out.push(step("warn", t("check_app_ok"), err, "port-check-app"));
  else {
    out.push(step("ok", t("check_app_ok"), [inst.tag ?? inst.version, upd ? t("update", upd.tag) : null].filter((x) => x).join(" · "), "port-check-app"));
  }
  return out;
}

const readinessOpen: { [port: string]: { open: boolean; ready: boolean; warning: string | null } } = {};

/** The port page: header, readiness card, a group per need, builds and about. */
export function detail(portId: string) {
  actions.clear();
  const r = rows().find((x) => x.port.id === portId);
  if (!r) return null;
  const p = r.port;
  const choice = picked[p.id];
  // The catalog is rebuilt on refresh, so a picked build is found again by its repo and package.
  const a = (choice ? p.apks.find((x) => x.repo === choice.repo && x.pkg === choice.pkg) : undefined) ?? st.preferredApk(p);
  const all = st.installedOf(p.id);
  const installedOf = (b: Apk) => all.find((i) => (b.pkg ?? i.pkg) === i.pkg && (i.repo === null || i.repo === b.repo)) ?? null;
  // What the page acts on: the chosen build when it is installed; nothing when it has a package of its own that isn't;
  // otherwise the installed build it would replace.
  const inst = a ? installedOf(a) ?? (a.pkg !== null ? all.find((i) => i.pkg === a.pkg) ?? null : r.installed) : r.installed;
  const isPicked = choice !== undefined;
  // Another build than the one installed: a different package, or another fork publishing the same package. An
  // installed copy of unknown origin counts as another build once the player picks one.
  const switching = inst !== null && a !== null && ((a.pkg !== null && a.pkg !== inst.pkg) || (inst.repo !== null ? a.repo !== inst.repo : isPicked));
  const upd = inst ? apks.updateFor(p, inst) : null;
  const needs: (DataNeed | null)[] = p.needs.length ? p.needs : [null];
  const fs = needs.map((n) => files(r, n, a, inst, p.needs.length > 1));
  const steps = appSteps(r, a, inst, switching, upd).concat(...fs.map((f) => f.steps));
  steps.forEach((s, i) => { s.last = i === steps.length - 1; });
  const ready = inst !== null && fs.every((f) => f.done) && !steps.some((s) => s.state === "warn" && s.tag === "port-check-access");
  const passing = steps.filter((s) => s.state === "ok").length;
  const zipToImport = fs.some((f) => f.zipToImport);
  // A failed update leaves the port playable; its error opens the card rather than hide behind Details.
  const warning = steps.find((s) => s.state === "warn")?.tag ?? null;
  const ro = readinessOpen[p.id];
  if (!ro || ro.ready !== ready || (warning !== null && ro.warning !== warning)) {
    readinessOpen[p.id] = { open: !ready || zipToImport || warning !== null, ready, warning };
    app.state.set("detailsOpen", readinessOpen[p.id].open);
  }
  const pending = steps.find((s) => s.state !== "ok")?.title ?? null;
  const line = ready ? pending ?? (upd ? t("update", upd.tag) : "") : pending ?? "";

  const best = r.found[0] ?? null;
  const ownership = !best ? { text: t("data_none"), ok: false }
    : isInstalled(best) && best.how === "exact" ? { text: t("data_installed", storeLabel(best.copy.store)), ok: true }
    : isInstalled(best) ? { text: t("data_installed_by_name", storeLabel(best.copy.store)), ok: true }
    : { text: t("data_owned", storeLabel(best.copy.store)), ok: false };
  const j = st.active("apk", p.id);
  const size = a && a.size > 0 ? " · " + formatBytes(a.size) : "";
  const launch = (pkg: string) => () => { if (!app.packages.launch(pkg)) app.ui.toast(t("cannot_open")); };
  const bad = st.incompatible();
  const repos = catalog.repos(p);
  const via = p.sources.map((id) => catalog.FEEDS.find((f) => f.id === id)).filter((f): f is catalog.Feed => !!f).map((f) => t("via", f.name)).join(" · ");
  return {
    id: p.id, name: p.name, cover: p.cover ?? "", kind: t("kind", p.game.trim() || p.name, originLabel(p.origin)),
    chips: {
      version: inst ? t("app_version", inst.tag ?? inst.version ?? "") : "", ownership: ownership.text, owned: ownership.ok, vulkan: p.vulkan ? t("needs_vulkan") : "",
      dual: a && a.dualScreen ? t("dual_screen") : "",
    },
    actions: {
      cancel: j !== null ? button(t("cancel"), "cancel-apk", () => st.cancel("apk", p.id), j.stoppable) : noButton,
      install: j === null && (inst === null || switching) ? button(t(switching ? "install_this" : "install") + size, "install", () => { if (a) void st.installApk(p, a); }, a !== null) : noButton,
      play: j === null && inst !== null && !switching ? button(t("play"), "play", launch(inst.pkg)) : noButton,
      openInstalled: switching && j === null && inst ? button(t("play"), "open-installed", launch(inst.pkg)) : noButton,
      update: inst !== null && upd !== null && j === null && !switching
        ? button(t("update", upd.tag) + (upd.size > 0 ? " · " + formatBytes(upd.size) : ""), "update", () => void st.installApk(p, upd)) : noButton,
    },
    readiness: { passing, total: steps.length, line, ready, title: ready && zipToImport ? t("zip_ready") : "" },
    steps,
    files: fs.map((f) => f.group),
    builds: p.apks.length > 1 ? p.apks.map((b, i) => option(b.label ?? b.repo, [
      b.tag.trim() || null, b.beta ? t("beta") : null, b.dualScreen ? t("dual_screen") : null,
      b.pkg !== null && bad.indexOf(b.pkg) >= 0 ? t("not_for_device") : null,
      (() => { const x = installedOf(b); return x ? t("installed_version", x.tag ?? x.version ?? "") : null; })(),
    ].filter((x) => x).join(" · "), a !== null && a.repo === b.repo && a.pkg === b.pkg, `build:${i}`, () => { picked[p.id] = { repo: b.repo, pkg: b.pkg }; redraw(); })) : [],
    about: {
      title: p.game.trim() || p.name, description: p.description, repos: repos.join(", "), via,
      project: button(t("project"), "project", () => app.ui.browse(p.homepage)),
      uninstall: inst ? button(t("uninstall"), "uninstall", () => { app.packages.uninstall(inst.pkg); }, j === null) : noButton,
    },
  };
}

/** The Library's way in: a single port's button says what it needs next. */
export function gameActions(store: string, id: string, title: string, steamAppId: number | null): DroidDeckAddon.GameAction[] {
  const ports = st.portsFor(store, id, title, steamAppId);
  if (!ports.length) return [];
  if (ports.length > 1) return [{ label: t("library_button_many", ports.length), screen: "ui/main.json", params: { only: ports.map((p) => p.id), title } }];
  const r = rows().find((x) => x.port.id === ports[0].id);
  const s = r ? status(r) : null;
  return [{ label: s ? t("library_button_state", t(STATUS_TEXT[s])) : t("library_button"), screen: "ui/port.json", params: { id: ports[0].id } }];
}
