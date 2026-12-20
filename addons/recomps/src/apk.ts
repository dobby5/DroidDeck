// Which installed app is which port, and whether the add-on may update it. Android checks the package and signer again
// when the host installs a release.
import { Apk, Port, packages } from "./catalog";

/**
 * ok: signed by a key a fork lists, or, for forks that list none, installed by this add-on (Recompa's rule); only these
 * are updated. unverified: a fork with no listed key, installed elsewhere. old_key: a key the fork used before, so its new
 * release needs an uninstall first. unknown_signer: someone else's build.
 */
export type Trust = "ok" | "unverified" | "old_key" | "unknown_signer";

export interface Installed {
  pkg: string;
  version: string | null;
  tag: string | null;
  repo: string | null;
  trust: Trust;
}

/** What the add-on noted when it installed a package; it holds only while the app's version and update time match. */
export interface Record {
  tag: string;
  repo: string;
  versionCode: number;
  updatedAt: number;
}

const PACKAGE = /^[A-Za-z]\w*(?:\.[A-Za-z]\w*)+$/;

export const validPackage = (pkg: string) => PACKAGE.test(pkg);

export function normalize(version: string): string {
  let v = version.trim().toLowerCase();
  if (v.startsWith("version")) v = v.substring("version".length);
  v = v.trim();
  if (v.startsWith("v")) v = v.substring(1);
  return v.trim();
}

export function tagFor(apk: Apk, sha256: string | null, versionName: string | null): string | null {
  if (sha256 !== null) {
    const known = apk.knownTags[sha256.toLowerCase()];
    if (known) return known;
  }
  const version = versionName !== null ? normalize(versionName) : "";
  if (version === "") return null;
  return (apk.tags.length ? apk.tags : [apk.tag]).find((t) => normalize(t) === version) ?? null;
}

/**
 * The fork an install belongs to: one whose listed key signed it (the recorded repo first, as forks can share a key),
 * else, for forks that list no key, the one the add-on recorded installing.
 */
export function owner(forks: Apk[], signers: string[], recordedRepo: string | null, recorded: boolean): Apk | null {
  const signed = forks.filter((f) => f.signers.length > 0 && signers.some((s) => f.signers.indexOf(s) >= 0));
  const mine = signed.find((f) => f.repo === recordedRepo);
  if (mine) return mine;
  if (signed.length) return signed[0];
  return recorded ? forks.find((f) => f.repo === recordedRepo && f.signers.length === 0) ?? null : null;
}

export function trust(own: Apk | null, forks: Apk[], pkg: string, signers: string[]): Trust {
  if (own) return "ok";
  if (forks.some((f) => f.formerLines.some((l) => (l.pkg === null || l.pkg === pkg) && l.signer !== null && signers.indexOf(l.signer) >= 0))) return "old_key";
  if (forks.every((f) => f.signers.length === 0)) return "unverified";
  return "unknown_signer";
}

/** Unrelated ports can share Unity's placeholder package name. */
export const isPackageConflict = (pkg: string, t: Trust) => pkg === "com.company.game" && t === "unknown_signer";

export interface Scan {
  installed: Installed[];
  conflicts: string[];
}

export interface Facts {
  /** Installed apps by package. */
  info: Map<string, DroidDeckAddon.PackageInfo>;
  records: { [pkg: string]: Record };
  /** The package the add-on last installed for each port. */
  portPackages: { [portId: string]: string };
  /** The SHA-256 of an installed package's APK, asked only when a fork's known hashes could place it. */
  digest: (pkg: string) => Promise<string | null>;
}

/**
 * Every build of `port` on the device, the one the add-on last installed first: forks with their own package can sit
 * side by side. Its release is the one recorded, else the one whose sha256 matches the APK, else the one whose tag
 * reads as its version name, as Recompa places installs it has no record of.
 */
export async function scan(port: Port, facts: Facts): Promise<Scan> {
  const out: Installed[] = [];
  const conflicts: string[] = [];
  const known = facts.portPackages[port.id];
  const names = [known, ...packages(port)].filter((p, i, all): p is string => !!p && all.indexOf(p) === i && validPackage(p));
  for (const pkg of names) {
    const info = facts.info.get(pkg);
    if (!info) continue;
    const record = facts.records[pkg];
    const current = record && record.versionCode === info.versionCode && record.updatedAt === info.updatedAt ? record : null;
    const forks = port.apks.filter((a) => a.pkg === null || a.pkg === pkg);
    const choices = forks.length ? forks : port.apks;
    const own = owner(choices, info.signers, current?.repo ?? null, current !== null);
    const t = trust(own, choices, pkg, info.signers);
    if (isPackageConflict(pkg, t)) {
      conflicts.push(pkg);
      continue;
    }
    const apk = own ?? choices.find((a) => a.repo === current?.repo) ?? choices[0];
    let tag = current && current.tag && apk.repo === current.repo ? current.tag : null;
    if (tag === null) {
      const sha = Object.keys(apk.knownTags).length ? await facts.digest(pkg) : null;
      tag = tagFor(apk, sha, info.versionName);
    }
    out.push({ pkg, version: info.versionName, tag, repo: own?.repo ?? current?.repo ?? null, trust: t });
  }
  return { installed: out, conflicts };
}

/** A fork that installs over what is there, else the first one with code for this device. */
export function preferredApk(port: Port, inst: Installed | null, incompatible: string[]): Apk | null {
  if (inst) {
    const same = port.apks.find((a) => (a.pkg ?? inst.pkg) === inst.pkg && (inst.repo === null || a.repo === inst.repo))
      ?? port.apks.find((a) => a.pkg === inst.pkg);
    if (same) return same;
  }
  const usable = port.apks.filter((a) => !(a.pkg !== null && incompatible.indexOf(a.pkg) >= 0));
  const ranked = usable.map((a, i) => ({ a, i })).sort((x, y) => Number(x.a.beta) - Number(y.a.beta) || y.a.downloads - x.a.downloads || x.i - y.i);
  return ranked.length ? ranked[0].a : port.apks[0] ?? null;
}

/** A newer release of the fork `inst` came from, signed so that it installs over it. */
export function updateFor(port: Port, inst: Installed): Apk | null {
  if (inst.trust !== "ok" || inst.tag === null) return null;
  const apk = port.apks.find((a) => (a.pkg ?? inst.pkg) === inst.pkg && (inst.repo === null || a.repo === inst.repo));
  if (!apk) return null;
  return apk.tag !== "" && normalize(apk.tag) !== normalize(inst.tag) ? apk : null;
}

/** How a port reads files left on shared storage, when it needs something from the player to do so. */
export type StorageAccess = "all_files" | "storage_missing";

export function storageAccess(info: DroidDeckAddon.PackageInfo | undefined, sdk: number): StorageAccess | null {
  if (!info) return null;
  const asked = info.permissions;
  if (asked.indexOf("android.permission.MANAGE_EXTERNAL_STORAGE") >= 0 && sdk >= 30) return "all_files";
  const legacy = info.targetSdk < 30;
  if (legacy && asked.indexOf("android.permission.READ_EXTERNAL_STORAGE") >= 0 && (info.granted ?? []).indexOf("android.permission.READ_EXTERNAL_STORAGE") < 0) {
    return "storage_missing";
  }
  return null;
}
