// Android ports of PC games, read from the catalogs Recompa and Decomp Buddy publish for their own apps. The add-on keeps
// no list of its own: entries are merged by GitHub repo with Recompa first, since it names the package, signer and data
// folder of each APK.

export type Json = DroidDeckAddon.Json;
type Obj = { [key: string]: Json };

export interface Feed {
  id: string;
  name: string;
  url: string;
  site: string;
}

export const RECOMPA: Feed = { id: "recompa", name: "Recompa", url: "https://recompa.app/index.json", site: "https://recompa.app" };
export const DECOMP_BUDDY: Feed = {
  id: "decomp-buddy", name: "Decomp Buddy", url: "https://tanookistudios.com/decomp-buddy/catalog.json", site: "https://decompbuddy.com",
};
export const DECOMP_BUDDY_PLANS: Feed = {
  id: "decomp-buddy-plans", name: "Decomp Buddy", url: "https://tanookistudios.com/decomp-buddy/plans.json", site: "https://decompbuddy.com",
};
export const FEEDS = [RECOMPA, DECOMP_BUDDY];

/** A package and signer a fork published under before its author changed keys. */
export interface FormerLine {
  pkg: string | null;
  signer: string | null;
}

/**
 * An APK one fork of a port published, picked for this device's CPU when the release has several. `knownTags` maps the
 * sha256 of every APK or zip the fork ever released to its tag, so an install the add-on did not make can be placed.
 */
export interface Apk {
  repo: string;
  label: string | null;
  url: string;
  fileName: string;
  size: number;
  sha256: string | null;
  tag: string;
  published: string;
  pkg: string | null;
  signers: string[];
  /** A Java regular expression the host matches APK names in a release ZIP against. */
  zipEntry: string | null;
  beta: boolean;
  dualScreen: boolean;
  downloads: number;
  rating: number;
  entryPath: string | null;
  entrySha256: string | null;
  knownTags: { [sha256: string]: string };
  tags: string[];
  formerLines: FormerLine[];
}

export type Delivery = "shared_folder" | "in_app_picker";

/** Where a need's path came from: the catalog's own field, a path in its instructions, or Decomp Buddy's plan. */
export type PathSource = "catalog" | "instructions" | "decomp_buddy";

/**
 * What a port needs from the PC game and where it reads it: a folder on shared storage (`path`, relative to the storage
 * root), or anywhere the player points the port's own file picker at. `fileName` is the one file it asks for, when it
 * needs only that; `names` are the files and folders its instructions mention; `hint` is another catalog's words for it.
 */
export interface DataNeed {
  id: string;
  label: string;
  instructions: string;
  delivery: Delivery;
  path: string | null;
  fileName: string | null;
  zipOk: boolean;
  pathSource: PathSource;
  wantsZip: boolean;
  names: string[];
  os: string | null;
  hint: string;
}

export interface Port {
  id: string;
  name: string;
  game: string;
  aliases: string[];
  origin: string;
  type: string;
  description: string;
  cover: string | null;
  screenshots: string[];
  apks: Apk[];
  needs: DataNeed[];
  abis: string[];
  minSdk: number;
  vulkan: boolean;
  steamAppIds: string[];
  sources: string[];
  downloads: number;
  added: string;
  homepage: string;
}

export const repos = (p: Port) => unique(p.apks.map((a) => a.repo));
export const packages = (p: Port) => unique(p.apks.map((a) => a.pkg).filter((x): x is string => !!x));
export const titles = (p: Port) => unique([p.game, p.name, ...p.aliases].filter((t) => t.trim() !== ""));
export const updated = (p: Port) => p.apks.reduce((m, a) => (a.published > m ? a.published : m), "");
export const needText = (n: DataNeed) => [n.label, n.instructions, n.hint].join("\n");

export function unique<T>(list: T[]): T[] {
  const seen = new Set<T>();
  return list.filter((x) => (seen.has(x) ? false : (seen.add(x), true)));
}

// What each feed is read for, so the host keeps only these parts of documents of 10 MB and more.
const T = true as const;
const ASSET = { url: T, name: T, size: T, sha256: T, abis: T, entry: { path: T, sha256: T } };
const HISTORY = { tag: T, asset: { sha256: T, entry: { sha256: T } }, variants: [{ sha256: T, entry: { sha256: T } }] };
const RELEASE = { tag: T, published_at: T, prerelease: T, asset: ASSET, variants: [ASSET] };
export const RECOMPA_SHAPE: DroidDeckAddon.JsonShape = {
  ports: [{
    $if: { original_platform: ["pc", "dos", "mac"] },
    id: T, name: T, game: T, aliases: T, original_platform: T, type: T, description: T,
    art: { cover: T, screenshots: T },
    assets: [{ id: T, label: T, instructions_md: T, delivery: { mode: T, path: T, filename: T }, zip_ok: T }],
    requirements: { abi: T, min_sdk: T, vulkan: T }, downloads: T, added_at: T, upstream: T,
    forks: [{
      repo: T, name: T, package: T, signer_sha256: T, signers: [{ decision: T, sha256: T }], zip_entry: T, asset_pattern: T,
      channel: T, dual_screen: T, downloads: T, rating: { avg: T }, release: RELEASE, history: [HISTORY],
      former_lines: [{ package: T, signer_sha256: T, release: HISTORY, history: [HISTORY] }],
    }],
  }],
};
const DB_PC = ["PC (Windows)", "IBM PC (MS-DOS)", "Mac"];
export const DECOMP_BUDDY_SHAPE: DroidDeckAddon.JsonShape = {
  games: [{
    $if: { console: DB_PC, removedByRequest: [false, null] },
    id: T, slug: T, console: T, removedByRequest: T, repo: T, latestVersion: T, updatedAt: T, downloads: T, title: T, aka: T,
    description: T, boxartUrl: T, iconUrl: T, listedAt: T, repoUrl: T,
  }],
};
export const PLANS_SHAPE: DroidDeckAddon.JsonShape = {
  plans: {
    "*": {
      targets: {
        android: {
          games: [{
            game_title: T,
            build: { method: T, release_asset: T, release_tag: T, package_id: T, scanned: { sha256: T } },
            game_files: [{ label: T, description: T, expected_filename: T, how_provided: T, push_to: T }],
          }],
        },
      },
    },
  },
};

function obj(v: Json | undefined): Obj | null {
  return v && typeof v === "object" && !Array.isArray(v) ? (v as Obj) : null;
}

function objects(v: Json | undefined): Obj[] {
  return Array.isArray(v) ? v.map(obj).filter((o): o is Obj => o !== null) : [];
}

function str(o: Obj | null, key: string): string | null {
  const v = o ? o[key] : null;
  return typeof v === "string" && v.trim() !== "" && v !== "null" ? v : null;
}

function text(o: Obj | null, key: string): string {
  const v = o ? o[key] : null;
  return typeof v === "string" ? v : v === null || v === undefined ? "" : String(v);
}

function num(o: Obj | null, key: string): number {
  const v = o ? o[key] : null;
  return typeof v === "number" ? v : typeof v === "string" && v.trim() !== "" && !isNaN(Number(v)) ? Number(v) : 0;
}

function bool(o: Obj | null, key: string, otherwise = false): boolean {
  const v = o ? o[key] : null;
  return typeof v === "boolean" ? v : otherwise;
}

function strings(v: Json | undefined): string[] {
  return Array.isArray(v) ? v.filter((s): s is string => typeof s === "string" && s.trim() !== "") : [];
}

const PC_ORIGINS = ["pc", "dos", "mac"];
const STEAM_APP = /store\.steampowered\.com\/app\/(\d{2,8})|\bsteam\b[^.\n]{0,40}?\bapp(?:id)?[ :#]*(\d{2,8})/gi;

export function steamIdsIn(s: string): string[] {
  const out: string[] = [];
  STEAM_APP.lastIndex = 0;
  let m: RegExpExecArray | null;
  while ((m = STEAM_APP.exec(s)) !== null) {
    const id = m[1] || m[2];
    if (id && out.indexOf(id) < 0) out.push(id);
  }
  return out;
}

function releaseAssets(release: Obj): Obj[] {
  const asset = obj(release.asset);
  return (asset ? [asset] : []).concat(objects(release.variants));
}

/** The release's APK for this device: the one whose CPUs come first in `device`, else one with no native code, else the first. */
export function pickAsset(release: Obj, device: string[]): Obj | null {
  const all = releaseAssets(release);
  const rank = (a: Obj): number => {
    if (!Array.isArray(a.abis)) return device.length;
    const abis = strings(a.abis);
    if (abis.length === 0) return device.length;
    const found = abis.map((abi) => device.indexOf(abi)).filter((i) => i >= 0);
    return found.length ? Math.min(...found) : Number.MAX_SAFE_INTEGER;
  };
  let best: Obj | null = null;
  let bestRank = Number.MAX_SAFE_INTEGER;
  for (const a of all) {
    const r = rank(a);
    if (best === null || r < bestRank) { best = a; bestRank = r; }
  }
  return best && bestRank !== Number.MAX_SAFE_INTEGER ? best : all[0] || null;
}

const PATH_IN_TEXT = /((?:\/sdcard|\/storage\/emulated\/0)\/[^`\s,;)*]+|\bAndroid\/(?:data|media|obb)\/[a-z]\w*(?:\.\w+)+(?:\/[^`\s,;)*]*)?)/gi;
const WANTS_ZIP = /make a `?\.?zip|compress (?:it |them |the [\w ]+ )?(?:in)?to an? [`\s]*\.?zip|zipped|as an? [`\s]*\.?zip|a `?\.?zip`? with|zip (?:it|the folder)/i;
const NAMED = /`([^`/\\]{2,48})`/g;
const FILE_LIKE = /^[\w .'&+-]+$/;

/** A catalog folder as a plain relative path under the storage root: no "..", "." or empty parts, nothing absolute. */
export function safePath(path: string | null | undefined): string | null {
  if (path === null || path === undefined) return null;
  const t = path.trim();
  if (t.startsWith("/")) return null;
  const p = trimChars(t, "/");
  if (p === "") return null;
  return p.split("/").every((part) => part !== "" && part !== "." && part !== ".." && part.indexOf("\\") < 0) ? p : null;
}

export function trimChars(s: string, chars: string): string {
  let a = 0;
  let b = s.length;
  while (a < b && chars.indexOf(s[a]) >= 0) a++;
  while (b > a && chars.indexOf(s[b - 1]) >= 0) b--;
  return s.substring(a, b);
}

/** A folder written in the instructions, as a path under the storage root, when there is exactly one. */
export function pathInText(s: string): string | null {
  const found: string[] = [];
  PATH_IN_TEXT.lastIndex = 0;
  let m: RegExpExecArray | null;
  while ((m = PATH_IN_TEXT.exec(s)) !== null) {
    const p = safePath(trimChars(m[0].replace(/^(?:\/sdcard|\/storage\/emulated\/0)\//, ""), "/."));
    if (p !== null && found.indexOf(p) < 0) found.push(p);
  }
  return found.length === 1 ? found[0] : null;
}

export const wantsZip = (s: string) => WANTS_ZIP.test(s);

const WINDOWS_NEEDED = /\b(?:for|the|your)\s+(?:\*\*)?windows\b|\bwindows\s+(?:version|build|copy)\b/i;
const OS_NEEDED = /\b(?:for|the|your)\s+(?:\*\*)?(macos|mac|linux)\b|\b(macos|linux)\s+(?:version|build|copy)\b/i;

/** The build of the PC game a port needs when it is not the Windows one: "macos" or "linux". */
export function osIn(s: string): string | null {
  const m = OS_NEEDED.exec(s);
  if (!m) return null;
  const os = (m[1] || m[2]).toLowerCase();
  return os === "mac" ? "macos" : os;
}

/** The files and folders the instructions name in code spans; the page keeps only the ones a copy really has. */
export function namesIn(s: string): string[] {
  const out: string[] = [];
  NAMED.lastIndex = 0;
  let m: RegExpExecArray | null;
  while ((m = NAMED.exec(s)) !== null) {
    const name = m[1].trim();
    if (FILE_LIKE.test(name) && name.indexOf("  ") < 0 && name.split(" ").length <= 3 && !name.startsWith(".") && out.indexOf(name) < 0) out.push(name);
  }
  return out;
}

export function withPath(n: DataNeed, path: string, source: PathSource, hint: string = n.hint): DataNeed {
  return { ...n, path, pathSource: source, hint, os: osWith(n, hint) };
}

export function withHint(n: DataNeed, hint: string): DataNeed {
  return { ...n, hint, os: osWith(n, hint) };
}

// A build this catalog names, Windows included, outranks the other catalog's.
function osWith(n: DataNeed, hint: string): string | null {
  return n.os ?? (WINDOWS_NEEDED.test(n.label + "\n" + n.instructions) ? null : osIn(hint));
}

// TEMPORARY: CyPort upstream (K1rAQu/CyPort-Android) runs only the GOG release of Cyberpunk 2077 for Mac. This fork adds
// the Steam release (upstream PR K1rAQu/CyPort-Android#29). Remove the override and its test once upstream publishes a
// release with that change. The fork has its own key, so an install of upstream's CyPort must be uninstalled first.
const CYPORT_STEAM_FORK: Apk = {
  repo: "xXJSONDeruloXx/cyport-android", label: "CyPort-Android (GOG and Steam)",
  url: "https://github.com/xXJSONDeruloXx/cyport-android/releases/download/v0.1.299-steam/CyPort-Android-0.1.299.apk",
  fileName: "CyPort-Android-0.1.299.apk", size: 4641237,
  sha256: "9ed6317feb58c684ff33b417852186f0445e60ab574f446cae8e05031cfe23c0",
  tag: "v0.1.299-steam", published: "2026-12-09T16:14:42Z", pkg: "com.cyport.android",
  signers: ["70af0bac9fc325d88d3f7021b4c2722d08c520a0e5383b5994a481314f6b3ea9"],
  zipEntry: null, beta: false, dualScreen: false, downloads: 0, rating: 0, entryPath: null, entrySha256: null, knownTags: {}, tags: [],
  formerLines: [{ pkg: "com.cyport.android", signer: "e78570dbbb2ea64edaf784d258ea8ae52072dbe53e64f53d13229b7df271f3bd" }],
};

export function withForkOverrides(ports: Port[]): Port[] {
  return ports.map((p) => (p.id === "cyport" ? { ...p, apks: [CYPORT_STEAM_FORK] } : p));
}

// The one store whose build a port accepts, when its instructions say so ("the GOG release", "Steam version only").
const STORE_ONLY = /\b(gog|steam)\s+(?:(?:mac|macos|linux|windows|pc)\s+)?(?:release|version|build|copy)\b|\((gog|steam)\)/gi;
// Ports whose fork override runs every store's build, whatever the catalog text says about upstream's.
const ANY_STORE = ["cyport"];
const EITHER_STORE = /\b(?:steam(?:\s+(?:version|release|build|copy))?\s*(?:or|\/|and)\s*(?:the\s+)?gog|gog(?:\s+(?:version|release|build|copy))?\s*(?:or|\/|and)\s*(?:the\s+)?steam)\b/i;

export function storeOnly(port: Port, need: DataNeed | null): "gog" | "steam" | null {
  if (ANY_STORE.indexOf(port.id) >= 0 || !need) return null;
  const s = needText(need);
  const names: string[] = [];
  STORE_ONLY.lastIndex = 0;
  let m: RegExpExecArray | null;
  while ((m = STORE_ONLY.exec(s)) !== null) {
    const name = (m[1] || m[2]).toLowerCase();
    if (names.indexOf(name) < 0) names.push(name);
  }
  if (EITHER_STORE.test(s)) return null;
  return names.length === 1 ? (names[0] === "gog" ? "gog" : "steam") : null;
}

function allReleases(fork: Obj): Obj[] {
  const out: Obj[] = [];
  const release = obj(fork.release);
  if (release) out.push(release);
  out.push(...objects(fork.history));
  for (const line of objects(fork.former_lines)) {
    const r = obj(line.release);
    if (r) out.push(r);
    out.push(...objects(line.history));
  }
  return out;
}

function knownTags(fork: Obj): { [sha: string]: string } {
  const out: { [sha: string]: string } = {};
  for (const release of allReleases(fork)) {
    const tag = text(release, "tag");
    if (tag.trim() === "") continue;
    for (const a of releaseAssets(release)) {
      const sha = str(a, "sha256");
      if (sha && !(sha.toLowerCase() in out)) out[sha.toLowerCase()] = tag;
      const entry = str(obj(a.entry), "sha256");
      if (entry && !(entry.toLowerCase() in out)) out[entry.toLowerCase()] = tag;
    }
  }
  return out;
}

export function fromRecompa(root: Json, device: string[]): Port[] {
  const out: Port[] = [];
  for (const p of objects(obj(root)?.ports)) {
    const origin = text(p, "original_platform");
    if (PC_ORIGINS.indexOf(origin) < 0) continue;
    const apks: Apk[] = [];
    for (const f of objects(p.forks)) {
      const release = obj(f.release);
      if (!release) continue;
      const asset = pickAsset(release, device);
      const url = str(asset, "url");
      const repo = str(f, "repo");
      if (!asset || !url || !repo) continue;
      const signers = unique([str(f, "signer_sha256"), ...objects(f.signers).filter((s) => (str(s, "decision") ?? "accept") === "accept").map((s) => str(s, "sha256"))]
        .filter((s): s is string => !!s).map((s) => s.toLowerCase()));
      const entry = obj(asset.entry);
      apks.push({
        repo, label: str(f, "name"), url, fileName: str(asset, "name") ?? url.substring(url.lastIndexOf("/") + 1), size: num(asset, "size"),
        sha256: str(asset, "sha256")?.toLowerCase() ?? null, tag: text(release, "tag"), published: text(release, "published_at"),
        pkg: str(f, "package"), signers,
        zipEntry: str(f, "zip_entry") ?? (url.toLowerCase().endsWith(".zip") ? str(f, "asset_pattern") : null),
        beta: text(f, "channel") === "beta" || bool(release, "prerelease"), dualScreen: bool(f, "dual_screen"),
        downloads: num(f, "downloads"), rating: num(obj(f.rating), "avg"),
        entryPath: str(entry, "path"), entrySha256: str(entry, "sha256")?.toLowerCase() ?? null,
        knownTags: knownTags(f), tags: unique(allReleases(f).map((r) => text(r, "tag")).filter((t) => t.trim() !== "")),
        formerLines: objects(f.former_lines).map((l) => ({ pkg: str(l, "package"), signer: str(l, "signer_sha256")?.toLowerCase() ?? null })),
      });
    }
    if (apks.length === 0) continue;
    const needs = objects(p.assets).map((a): DataNeed => {
      const d = obj(a.delivery);
      const instructions = text(a, "instructions_md").trim();
      const all = text(a, "label") + "\n" + instructions;
      const catalogPath = safePath(str(d, "path"));
      const textPath = catalogPath === null ? pathInText(all) : null;
      return {
        id: text(a, "id"), label: text(a, "label"), instructions,
        delivery: text(d, "mode") === "shared_folder" ? "shared_folder" : "in_app_picker",
        path: catalogPath ?? textPath, fileName: safePath(str(d, "filename")),
        // Recompa reads a missing zip_ok as true.
        zipOk: bool(a, "zip_ok", true),
        pathSource: catalogPath === null && textPath !== null ? "instructions" : "catalog",
        wantsZip: wantsZip(all), names: namesIn(all), os: osIn(all), hint: "",
      };
    });
    const req = obj(p.requirements);
    const art = obj(p.art);
    out.push({
      id: text(p, "id"), name: text(p, "name"), game: text(p, "game"), aliases: strings(p.aliases), origin, type: text(p, "type"),
      description: text(p, "description"), cover: str(art, "cover"), screenshots: strings(art ? art.screenshots : null), apks, needs,
      abis: strings(req ? req.abi : null), minSdk: num(req, "min_sdk"), vulkan: bool(req, "vulkan"),
      steamAppIds: steamIdsIn(needs.map((n) => n.label + "\n" + n.instructions).join("\n")), sources: [RECOMPA.id],
      downloads: num(p, "downloads"), added: text(p, "added_at"), homepage: str(p, "upstream") ?? "https://github.com/" + apks[0].repo,
    });
  }
  return out;
}

export interface PlanFile {
  label: string;
  description: string;
  fileName: string | null;
  how: string | null;
  pushTo: string | null;
}

export interface AndroidPlan {
  title: string | null;
  asset: string;
  tag: string | null;
  sha256: string | null;
  pkg: string | null;
  files: PlanFile[];
}

/** Each repo's ready-made Android release from Decomp Buddy's plans, keyed by its ID in lower case. */
export function androidPlans(root: Json): { [id: string]: AndroidPlan } {
  const out: { [id: string]: AndroidPlan } = {};
  const plans = obj(obj(root)?.plans);
  if (!plans) return out;
  for (const key of Object.keys(plans)) {
    const games = objects(obj(obj(obj(plans[key])?.targets)?.android)?.games);
    for (const g of games) {
      const build = obj(g.build);
      const asset = str(build, "release_asset");
      if (str(build, "method") !== "release" || !asset || !asset.toLowerCase().endsWith(".apk")) continue;
      out[key.toLowerCase()] = {
        title: str(g, "game_title"), asset, tag: str(build, "release_tag"), sha256: str(obj(build ? build.scanned : null), "sha256")?.toLowerCase() ?? null,
        pkg: str(build, "package_id"),
        files: objects(g.game_files).map((f) => ({
          label: str(f, "label") ?? "", description: str(f, "description") ?? "", fileName: str(f, "expected_filename"),
          how: str(f, "how_provided"), pushTo: str(f, "push_to"),
        })),
      };
      break;
    }
  }
  return out;
}

export function fromDecompBuddy(root: Json, plans: { [id: string]: AndroidPlan }): Port[] {
  const out: Port[] = [];
  for (const g of objects(obj(root)?.games)) {
    const console = text(g, "console");
    if (DB_PC.indexOf(console) < 0 || bool(g, "removedByRequest")) continue;
    const id = text(g, "id");
    const plan = plans[id.toLowerCase()];
    const repo = str(g, "repo");
    if (!plan || !repo) continue;
    const tag = plan.tag ?? str(g, "latestVersion");
    const release = tag !== null ? "download/" + encodeURIComponent(tag) : "latest/download";
    const apk: Apk = {
      repo, label: null, url: `https://github.com/${repo}/releases/${release}/${encodeURIComponent(plan.asset)}`, fileName: plan.asset, size: 0,
      sha256: plan.sha256, tag: tag ?? "", published: text(g, "updatedAt"), pkg: plan.pkg, signers: [], zipEntry: null, beta: false,
      dualScreen: false, downloads: num(g, "downloads"), rating: 0, entryPath: null, entrySha256: null, knownTags: {}, tags: [], formerLines: [],
    };
    const needs = plan.files.map((f, i): DataNeed => {
      const pushed = f.pushTo !== null && !f.pushTo.startsWith("/") ? safePath(f.pushTo) : null;
      const path = pushed !== null && pushed.toLowerCase() !== "download" ? pushed : null;
      const file = safePath(f.fileName);
      return {
        id: "db" + i, label: f.label, instructions: f.description,
        delivery: f.how === "folder" || (path !== null && f.how !== "in_app_picker") ? "shared_folder" : "in_app_picker",
        path: path ?? pathInText(f.label + "\n" + f.description), fileName: file !== null && file.indexOf(".") >= 0 ? file : null, zipOk: true,
        pathSource: path !== null ? "decomp_buddy" : "instructions",
        wantsZip: wantsZip(f.description), names: namesIn(f.description), os: osIn(f.label + "\n" + f.description), hint: "",
      };
    });
    const title = text(g, "title");
    const cut = title.indexOf(" (");
    const game = plan.title ?? (cut >= 0 ? title.substring(0, cut) : title).trim();
    out.push({
      id: "db:" + (str(g, "slug") ?? id), name: title, game, aliases: strings(g.aka),
      origin: console.indexOf("DOS") >= 0 ? "dos" : console === "Mac" ? "mac" : "pc", type: "port", description: text(g, "description"),
      cover: str(g, "boxartUrl") ?? str(g, "iconUrl"), screenshots: [], apks: [apk], needs, abis: [], minSdk: 0, vulkan: false,
      steamAppIds: steamIdsIn(needs.map((n) => n.label + "\n" + n.instructions).join("\n")), sources: [DECOMP_BUDDY.id],
      downloads: num(g, "downloads"), added: text(g, "listedAt"), homepage: str(g, "repoUrl") ?? "https://github.com/" + repo,
    });
  }
  return out;
}

/**
 * Recompa wins every field it sets. A Decomp Buddy entry for a repo Recompa already lists only adds its titles, its name
 * as a source and a folder for a need that names none; one Recompa lacks is listed as it is.
 */
export function merge(recompa: Port[], buddy: Port[]): Port[] {
  const byRepo: { [repo: string]: number } = {};
  const out: Port[] = [];
  for (const p of recompa) {
    for (const r of repos(p)) if (!(r.toLowerCase() in byRepo)) byRepo[r.toLowerCase()] = out.length;
    out.push(p);
  }
  for (const p of buddy) {
    const hit = repos(p).map((r) => byRepo[r.toLowerCase()]).find((i) => i !== undefined);
    if (hit === undefined) {
      for (const r of repos(p)) byRepo[r.toLowerCase()] = out.length;
      out.push(p);
      continue;
    }
    const have = out[hit];
    if (have.sources.indexOf(DECOMP_BUDDY.id) >= 0) continue;
    // Decomp Buddy's titles are English; Recompa's are sometimes not ("Diablo y Hellfire"), so both are matched.
    const theirPaths = unique(p.needs.filter((n) => n.path !== null && n.pathSource === "decomp_buddy").map((n) => n.path as string));
    const open = have.needs.filter((n) => n.path === null);
    const hint = p.needs.length === 1 ? p.needs[0].label + "\n" + p.needs[0].instructions : "";
    const needs = have.needs.map((n) => {
      const pairPath = open.length === 1 && theirPaths.length === 1 && n === open[0];
      const pairHint = hint !== "" && have.needs.length === 1;
      if (pairPath) return withPath(n, theirPaths[0], "decomp_buddy", pairHint ? hint : n.hint);
      if (pairHint) return withHint(n, hint);
      return n;
    });
    const cut = p.name.indexOf(" (");
    out[hit] = {
      ...have, sources: [...have.sources, DECOMP_BUDDY.id], downloads: Math.max(have.downloads, p.downloads),
      aliases: unique([...have.aliases, p.game, (cut >= 0 ? p.name.substring(0, cut) : p.name).trim()].filter((t) => t.trim() !== "")),
      needs, steamAppIds: have.steamAppIds.length ? have.steamAppIds : p.steamAppIds,
    };
  }
  return out;
}
