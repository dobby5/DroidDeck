// Text the page shows: the catalogs' Markdown as plain text, sizes, times, and the host's error messages in the
// user's language.

/** Recompa writes its notes in Markdown; the page shows them as plain text. */
export function plainText(md: string): string {
  return md.replace(/\*\*([^*]+)\*\*/g, "$1").replace(/(^|[^\w*])\*([^*\n]+)\*/g, "$1$2")
    .replace(/`([^`]+)`/g, "$1").replace(/\[([^\]]+)]\(([^)]+)\)/g, "$1 ($2)").trim();
}

export function formatBytes(bytes: number): string {
  if (bytes >= 1073741824) return app.locale.number(bytes / 1073741824, 1) + " GB";
  if (bytes >= 1048576) return app.locale.number(bytes / 1048576, 1) + " MB";
  if (bytes >= 1024) return Math.round(bytes / 1024) + " KB";
  return bytes >= 0 ? bytes + " B" : "";
}

export const formatSpeed = (bps: number) => (bps <= 0 ? "" : formatBytes(bps) + "/s");

export function formatEta(seconds: number): string {
  const s = Math.max(0, Math.round(seconds));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const pad = (n: number) => (n < 10 ? "0" : "") + n;
  return h > 0 ? `${h}:${pad(m)}:${pad(s % 60)}` : `${m}:${pad(s % 60)}`;
}

const VERSION = /(^|[^\d.])(\d+(?:\.\d+)+)(?!\d|\.\d)/g;

/**
 * The Steam branch a port was made for, when its text names a version a branch is named or described by. Every part
 * must match: "1.5.12620" picks 1_5_12620, never 1_5_12459; "2.5" picks 2_5_old.
 */
export function branchFor(text: string, branches: DroidDeckAddon.SteamBranch[]): string | null {
  const versions: string[][] = [];
  VERSION.lastIndex = 0;
  let m: RegExpExecArray | null;
  while ((m = VERSION.exec(text)) !== null) versions.push(m[2].split("."));
  const ordered = versions.map((v, i) => ({ v, i })).sort((a, b) => b.v.length - a.v.length || a.i - b.i).map((e) => e.v);
  for (const parts of ordered) {
    const pattern = new RegExp(`(?:^|[^0-9._]|(?:^|[^0-9])[._])${parts.join("[._]")}(?![._]?[0-9])`);
    const hit = branches.find((b) => b.name !== "public" && (pattern.test(b.name) || pattern.test(b.description)));
    if (hit) return hit.name;
  }
  return null;
}

/** The host's English error for a failed install, in the user's language where the page knows it. */
export function installError(message: string): string {
  const wrong = /^the app is (\S+), not (\S+)$/.exec(message);
  if (wrong) return app.locale.get("apk_mismatch", wrong[1]);
  if (message.indexOf("not signed by a listed key") >= 0) return app.locale.get("apk_signer");
  const cpu = /no code for this device \(([^)]*)\)/.exec(message);
  if (cpu) return app.locale.get("apk_wrong_cpu", cpu[1], app.packages.abis().join(", "));
  if (message.indexOf("not an app Android can read") >= 0) return app.locale.get("apk_unreadable");
  if (message === "the download failed") return app.locale.get("download_failed");
  if (message === "Android did not answer the install") return app.locale.get("no_answer");
  return message;
}

export const cpuError = (message: string) => /no code for this device/.test(message);
