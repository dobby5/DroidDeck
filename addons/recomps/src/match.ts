// Whether the player has the PC game a port needs: installed (with its folder) or only owned in a store. A Steam app ID
// the catalog mentions is matched by ID alone; everything else by title, with Decomp Buddy's rules.
import { Port, titles } from "./catalog";
import { sortBy } from "./util";

/** A game the player owns or has installed; `folder` is set when its files are on this device. */
export interface Copy {
  store: string;
  id: string | null;
  title: string;
  folder: string | null;
}

export type How = "exact" | "title";

export interface Found {
  copy: Copy;
  how: How;
}

export const isInstalled = (f: Found) => f.copy.folder !== null;

export function copies(games: DroidDeckAddon.Game[]): Copy[] {
  const seen = new Set<string>();
  const out: Copy[] = [];
  for (const g of games) {
    if (g.installed && g.folder) {
      if (seen.has(g.folder)) continue;
      seen.add(g.folder);
      out.push({ store: g.store, id: g.id, title: g.title, folder: g.folder });
    } else if (!g.installed) {
      out.push({ store: g.store, id: g.id, title: g.title, folder: null });
    }
  }
  return out;
}

/** Each copy filed under every title a port could ask for it by, so matching is a lookup per port title. */
export class Index {
  readonly byTitle = new Map<string, Copy[]>();
  readonly bySteamId = new Map<string, Copy[]>();

  constructor(list: Copy[]) {
    for (const c of list) {
      for (const k of keys(c.title)) push(this.byTitle, k, c);
      if (c.store === "steam" && c.id !== null) push(this.bySteamId, c.id, c);
    }
  }
}

function push<K, V>(m: Map<K, V[]>, k: K, v: V) {
  const list = m.get(k);
  if (list) list.push(v);
  else m.set(k, [v]);
}

/** Best first: installed before owned, an ID match before a title match. */
export function find(port: Port, index: Index): Found[] {
  const candidates: Copy[] = [];
  for (const t of titles(port)) {
    const n = norm(t);
    candidates.push(...(index.byTitle.get(n) || []), ...(index.byTitle.get(flat(n)) || []));
  }
  for (const id of port.steamAppIds) candidates.push(...(index.bySteamId.get(id) || []));
  const found: Found[] = [];
  const seenCopies = new Set<Copy>();
  for (const c of candidates) {
    if (seenCopies.has(c)) continue;
    seenCopies.add(c);
    const h = how(port, c);
    if (h) found.push({ copy: c, how: h });
  }
  const sorted = sortBy(found, (a, b) => Number(!isInstalled(a)) - Number(!isInstalled(b)) || rank(a.how) - rank(b.how));
  const keysSeen = new Set<string>();
  return sorted.filter((f) => {
    const k = `${f.copy.store}:${f.copy.id ?? f.copy.title}:${isInstalled(f)}`;
    return keysSeen.has(k) ? false : (keysSeen.add(k), true);
  });
}

const rank = (h: How) => (h === "exact" ? 0 : 1);

export function how(port: Port, copy: Copy): How | null {
  if (copy.store === "steam" && port.steamAppIds.length > 0) return copy.id !== null && port.steamAppIds.indexOf(copy.id) >= 0 ? "exact" : null;
  // A remake Steam sells under the original's name is another game to a port of the original.
  if (copy.store === "steam" && copy.id !== null && REMAKES.indexOf(copy.id) >= 0) return null;
  const k = keys(copy.title);
  return titles(port).some((t) => { const n = norm(t); return k.has(n) || k.has(flat(n)); }) ? "title" : null;
}

// Steam apps named like the classic a port was made for: DOOM (2016), Resident Evil 2 (2019) and 3 (2020), Need for Speed
// Most Wanted (2012), Oblivion Remastered. A port made for one of them names its app ID.
const REMAKES = ["379720", "883710", "952060", "1262560", "2623190"];

// After Decomp Buddy's rules (src/stores.js): a leading possessive ("Sid Meier's") is dropped and store-edition words may
// follow the title. A subtitle after a colon or dash counts only when it names an edition ("Game of the Year Edition",
// "Director's Cut") or is a tagline ("Fallout: A Post Nuclear Role Playing Game"); another subtitle is another game
// ("Fallout: New Vegas", "Half-Life: Alyx"). "Remastered" is left out: those are often new engines.
const EDITION = / (?:goty|game of the year|gold|complete|deluxe|definitive|anniversary|enhanced|classic|steam|gog)(?: edition)?$/;
const EDITION_WORDS = new Set(["goty", "game", "of", "the", "year", "gold", "complete", "deluxe", "definitive", "anniversary", "enhanced",
  "classic", "steam", "gog", "edition", "director", "directors", "s", "cut", "ultimate", "special", "collector", "collectors", "premium",
  "platinum", "hd", "version", "original"]);
const WORD = /[^a-z0-9]+/;
const MARKS = /[™®©]/g;
const PARENS = /\([^)]*\)/g;
const POSSESSIVE = /^[\w.]+(?: [\w.]+)?'s /;
const OTHER = /[^a-z0-9:–-]+/g;
const SPACES = /\s+/g;
const SEPARATORS = [":", " -", " –", " :"];

export function norm(title: string): string {
  return title.toLowerCase().replace(MARKS, "").split("&").join(" and ")
    .replace(PARENS, " ").replace(POSSESSIVE, "").replace(OTHER, " ").replace(SPACES, " ").trim();
}

/** The titles a store title answers to: itself, what comes before each subtitle, and itself without an edition. */
export function keys(store: string): Set<string> {
  const n = norm(store);
  const out = new Set([n]);
  for (const sep of SEPARATORS) {
    let i = n.indexOf(sep);
    while (i > 0) {
      if (minor(n.substring(i + sep.length))) out.add(n.substring(0, i));
      i = n.indexOf(sep, i + 1);
    }
  }
  const e = EDITION.exec(n);
  if (e) out.add(n.substring(0, e.index));
  // The same title with or without its punctuation ("The Sims: Legacy Collection", "The Sims™ Legacy Collection").
  for (const k of Array.from(out)) out.add(flat(k));
  return new Set(Array.from(out).filter((k) => k.length >= 2));
}

// A subtitle that leaves the game the same: an edition's name, or a tagline that starts with "a" or "an".
function minor(rest: string): boolean {
  const words = rest.split(WORD).filter((w) => w !== "");
  if (words.length === 0) return false;
  return words[0] === "a" || words[0] === "an" || (words.every((w) => EDITION_WORDS.has(w)) && words.some((w) => w !== "the" && w !== "of" && w !== "s"));
}

export function flat(title: string): string {
  return title.replace(/[:–-]/g, " ").replace(SPACES, " ").trim();
}

export function sameGame(wanted: string, store: string): boolean {
  const k = keys(store);
  const n = norm(wanted);
  return k.has(n) || k.has(flat(n));
}
