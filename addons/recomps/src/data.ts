// Where a port's game files go, and how the page tells that they are there. Paths are absolute, below `root`, shared
// storage's top folder.
import { Apk, DataNeed, Port, safePath } from "./catalog";

export const STAGING = "Download/DroidDeckPorts";

export function join(...parts: string[]): string {
  return parts.filter((p) => p !== "").map((p, i) => (i === 0 ? p.replace(/\/+$/, "") : p.replace(/^\/+|\/+$/g, ""))).join("/");
}

export function parent(path: string): string {
  const i = path.replace(/\/+$/, "").lastIndexOf("/");
  return i > 0 ? path.substring(0, i) : path;
}

export function baseName(path: string): string {
  const p = path.replace(/\/+$/, "");
  return p.substring(p.lastIndexOf("/") + 1);
}

/** Whether `path` is `folder` or lies inside it. */
export function within(path: string, folder: string): boolean {
  const f = folder.replace(/\/+$/, "");
  return path === f || path.startsWith(f + "/");
}

const UNSAFE = /[\\/:*?"<>|\u0000-\u001f]/g;

export function safeName(name: string): string {
  const s = name.replace(UNSAFE, " ").replace(/\s+/g, " ").trim();
  return s !== "" && /[^.]/.test(s) ? s : "Game";
}

/** Download/DroidDeckPorts/<game>: a folder of the add-on's own that a port's file picker can open. */
export function staging(port: Port, root: string): string {
  return join(root, STAGING, safeName(port.game.trim() || port.name));
}

/** The folder the catalog names for `need`, else the staging folder. */
export function defaultTarget(port: Port, need: DataNeed | null, root: string): string {
  const p = need && need.path !== null ? safePath(need.path) : null;
  return p !== null ? join(root, p) : staging(port, root);
}

/**
 * public: anywhere else on shared storage; written with all-files access, kept if the port is uninstalled.
 * app_media: Android/media/<package>; also written with all-files access, and Android hands files there to the package.
 * app_private: Android/data or Android/obb/<package>; from Android 11 only the package itself may write there.
 */
export type Kind = "public" | "app_media" | "app_private";

export function isPrivateAppFolder(path: string | null): boolean {
  if (path === null) return false;
  const p = path.replace(/^\/+|\/+$/g, "").toLowerCase();
  return p.startsWith("android/data/") || p.startsWith("android/obb/") || p === "android/data" || p === "android/obb";
}

export function kindOf(path: string | null): Kind {
  if (path === null) return "public";
  const p = path.replace(/^\/+|\/+$/g, "").toLowerCase();
  if (isPrivateAppFolder(p)) return "app_private";
  return p.startsWith("android/media/") ? "app_media" : "public";
}

export function packageOfFolder(path: string | null): string | null {
  if (path === null) return null;
  const parts = path.replace(/^\/+|\/+$/g, "").split("/");
  return parts.length >= 3 && parts[0].toLowerCase() === "android" && kindOf(path) !== "public" ? parts[2] : null;
}

/** Whether DroidDeck may make and fill `rel`, a folder below the storage root, as far as Android's rules go. */
export function mayWrite(rel: string | null, sdk: number, ownerInstalled: boolean): boolean {
  return !(kindOf(rel) === "app_private" && (sdk >= 30 || !ownerInstalled));
}

/** The need's folder with the package of the build it names swapped for `pkg`: another build reads its own folder. */
export function forBuild(need: DataNeed, packages: string[], pkg: string | null): DataNeed {
  if (pkg === null || need.path === null) return need;
  const parts = need.path.split("/");
  const other = packages.find((p) => p !== pkg && parts.indexOf(p) >= 0);
  return other ? { ...need, path: parts.map((x) => (x === other ? pkg : x)).join("/") } : need;
}

// OpenSA2 imports a ZIP of the whole Sonic Adventure 2 folder through its own picker, whatever the catalog says.
export const openSa2UsesZip = (apk: Apk | null) => apk !== null && apk.pkg === "com.sa2recomp.app" && apk.repo.toLowerCase() === "kittycache9/opensa2";

export interface Entry {
  name: string;
  size: number;
}

/** A ZIP OpenSA2 takes: the game's executable at its root and something under resource/. */
export function openSa2Zip(entries: Entry[]): boolean {
  return entries.some((e) => e.name === "sonic2app.exe" && e.size > 0) && entries.some((e) => e.size > 0 && e.name.startsWith("resource/"));
}

/** Whether a ZIP DroidDeck made holds what `need` asks for; its entries are matched by their last path parts. */
export function zipHoldsGame(entries: Entry[], need: DataNeed | null): boolean {
  const files = entries.map((e) => "/" + e.name.toLowerCase());
  const norm = (name: string) => "/" + name.replace(/\\/g, "/").replace(/^\/+|\/+$/g, "").toLowerCase();
  const hasFile = (name: string) => files.some((f) => f.endsWith(norm(name)));
  const has = (name: string) => files.some((f) => f.endsWith(norm(name)) || f.indexOf(norm(name) + "/") >= 0);
  if (need && need.fileName !== null) return hasFile(need.fileName);
  if (need && need.names.length) return need.names.every(has);
  return files.length > 0;
}

// Copies that started and have not finished, so a folder half written never reads as set up. A finished copy inside or
// around an unfinished one is marked ready on its own, without declaring the rest ready.
const FILE_READY = "file-ready:";
const FOLDER_READY = "folder-ready:";

function readyPath(mark: string): string | null {
  if (mark.startsWith(FILE_READY)) return mark.substring(FILE_READY.length);
  if (mark.startsWith(FOLDER_READY)) return mark.substring(FOLDER_READY.length);
  return null;
}

function ancestors(path: string): string[] {
  const out: string[] = [];
  let p = path.replace(/\/+$/, "");
  while (p !== "") {
    out.push(p);
    const i = p.lastIndexOf("/");
    if (i <= 0) break;
    p = p.substring(0, i);
  }
  return out;
}

export function isPartial(marks: string[], path: string): boolean {
  const set = new Set(marks);
  const chain = ancestors(path);
  for (let i = 0; i < chain.length; i++) {
    const a = chain[i];
    if (set.has(a)) return true;
    if (set.has(FOLDER_READY + a) || (i === 0 && set.has(FILE_READY + a))) return false;
  }
  return false;
}

/** For a ZIP of a whole folder: nothing below it may be unfinished, even when the folder itself is ready. */
export function isTreePartial(marks: string[], path: string): boolean {
  return isPartial(marks, path) || marks.some((m) => readyPath(m) === null && within(m, path));
}

export function begin(marks: string[], path: string): string[] {
  const kept = marks.filter((m) => {
    const ready = readyPath(m);
    return ready === null || !(within(ready, path) || within(path, ready));
  });
  return kept.indexOf(path) >= 0 ? kept : kept.concat([path]);
}

export function finish(marks: string[], path: string, folder: boolean): string[] {
  const cleared = marks.filter((m) => m !== path && m !== FILE_READY + path && m !== FOLDER_READY + path);
  return isPartial(cleared, path) ? cleared.concat([(folder ? FOLDER_READY : FILE_READY) + path]) : cleared;
}

/** Drops marks of what is gone, unless `keep` says otherwise, and ready marks that no longer sit under an unfinished one. */
export function prune(marks: string[], keep: (path: string) => boolean): string[] {
  const pending = marks.filter((m) => readyPath(m) === null && keep(m));
  return pending.concat(marks.filter((m) => {
    const ready = readyPath(m);
    return ready !== null && keep(ready) && isPartial(pending, ready);
  }));
}
