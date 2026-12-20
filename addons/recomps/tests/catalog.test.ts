import * as catalog from "../src/catalog";
import * as apk from "../src/apk";
import { need, ports, shaped } from "./fixtures";

test("Recompa keeps only PC ports with a released APK", () => {
  const list = catalog.fromRecompa(shaped.recompa(), ["arm64-v8a"]);
  assert.deepEqual(list.map((p) => p.id), ["sonic-cd", "balatro"]);
  const sonic = list[0];
  const a = sonic.apks[0];
  assert.equal(sonic.apks.length, 1);
  assert.equal(a.pkg, "org.rems.soniccd");
  assert.deepEqual(a.signers, ["cc", "dd"]);
  assert.equal(a.sha256, "ab");
  const n = sonic.needs[0];
  assert.equal(n.delivery, "shared_folder");
  assert.equal(n.path, "RSDK/v3");
  assert.equal(n.fileName, "Data.rsdk");
  assert.deepEqual(sonic.steamAppIds, ["200940"]);
  const balatro = list[1];
  assert.equal(balatro.apks.length, 1);
  assert.ok(new RegExp(balatro.apks[0].zipEntry as string).test("balatro-1.apk"));
  assert.ok(balatro.vulkan);
  assert.equal(balatro.needs[0].delivery, "in_app_picker");
  assert.ok(balatro.needs[0].zipOk);
});

test("Decomp Buddy adds the Android releases Recompa lacks", () => {
  const all = ports();
  assert.deepEqual(all.map((p) => p.id), ["sonic-cd", "balatro", "db:devx"]);
  const sonic = all[0];
  assert.deepEqual(sonic.sources, ["recompa", "decomp-buddy"]);
  assert.equal(sonic.downloads, 2000);
  const diablo = all[2];
  const a = diablo.apks[0];
  assert.equal(a.url, "https://github.com/x/devilutionX/releases/download/1.5.0/devilutionx.apk");
  assert.equal(a.pkg, "org.diasurgical.devilutionx");
  assert.equal(a.sha256, "beef");
  assert.equal(diablo.game, "Diablo");
  const n = diablo.needs[0];
  assert.equal(n.delivery, "shared_folder");
  assert.equal(n.path, "Android/data/org.diasurgical.devilutionx/files");
  assert.equal(n.fileName, "DIABDAT.MPQ");
});

test("the APK for this CPU is picked, and every release's hash is known", () => {
  const port = catalog.fromRecompa(shaped.updates(), ["arm64-v8a", "armeabi-v7a"])[0];
  const a = port.apks[0];
  assert.equal(a.url, "https://e.invalid/arm.apk");
  assert.equal(a.sha256, "armsha");
  assert.deepEqual(a.knownTags, { x86sha: "v0.7.0", armsha: "v0.7.0", oldsha: "v0.6.0", formersha: "v0.1.8" });
  assert.equal(apk.tagFor(a, "OLDSHA", null), "v0.6.0");
  assert.equal(apk.tagFor(a, null, "0.6.0"), "v0.6.0");
  assert.equal(apk.tagFor(a, "nope", "9.9"), null);
  const zipped = port.apks[1];
  assert.equal(zipped.entryPath, "inner/j.apk");
  assert.equal(zipped.entrySha256, "entrysha");
});

test("signers decide whether an install is updated", () => {
  const port = catalog.fromRecompa(shaped.updates(), ["arm64-v8a"])[0];
  const a = port.apks[0];
  assert.equal(apk.trust(a, port.apks, "ch.plum.ac2", ["new"]), "ok");
  assert.equal(apk.trust(null, port.apks, "ch.plum.ac2", ["oldkey"]), "old_key");
  assert.equal(apk.trust(null, port.apks, "ch.plum.ac2", ["someone"]), "unknown_signer");
  const copyAs = (repo: string, signers: string[]) => ({ ...a, repo, signers });
  const unsigned = [copyAs("a/one", []), copyAs("b/two", [])];
  assert.equal(apk.trust(apk.owner(unsigned, ["x"], null, false), unsigned, "ch.plum.ac2", ["x"]), "unverified");
  assert.equal(apk.owner(unsigned, ["x"], "b/two", true)?.repo, "b/two");
  const shared = [copyAs("a/one", ["k"]), copyAs("b/two", ["k"])];
  assert.equal(apk.owner(shared, ["k"], "b/two", true)?.repo, "b/two");
  assert.equal(apk.owner(shared, ["k"], null, false)?.repo, "a/one");
});

test("catalog paths cannot leave the storage root", () => {
  assert.equal(catalog.safePath("../../data/data/com.droiddeck.launcher"), null);
  assert.equal(catalog.safePath("a/./b"), null);
  assert.equal(catalog.safePath("RSDK/v3/"), "RSDK/v3");
  assert.equal(catalog.safePath("/RSDK/v3/"), null);
});

test("folders, ZIPs and file names come from the instructions", () => {
  const port = catalog.fromRecompa(shaped.updates(), ["arm64-v8a"])[0];
  const [a, b] = port.needs;
  assert.equal(a.path, "Android/data/io.x.pvz/files");
  assert.equal(a.pathSource, "instructions");
  assert.deepEqual(a.names, ["main.pak", "properties"]);
  assert.equal(a.wantsZip, false);
  assert.equal(b.path, null);
  assert.ok(b.wantsZip);
  assert.ok(b.zipOk);
  assert.equal(catalog.pathInText("Copy it to `/sdcard/thor/x` and `/sdcard/thor/x/`."), "thor/x");
  assert.equal(catalog.pathInText("Copy it to `/sdcard/a` or `/sdcard/b`."), null);
});

test("Decomp Buddy's folder fills a Recompa need without one", () => {
  const recompa = catalog.fromRecompa(shaped.recompa(), ["arm64-v8a"]);
  const balatro = recompa[1];
  const buddy = {
    ...balatro, id: "db:bal", sources: ["decomp-buddy"],
    needs: [need("", { id: "db0", label: "x", path: "Balatro/game", pathSource: "decomp_buddy" as const })],
  };
  const merged = catalog.merge(recompa, [buddy]).find((p) => p.id === "balatro")!;
  assert.equal(merged.needs[0].path, "Balatro/game");
  assert.equal(merged.needs[0].pathSource, "decomp_buddy");
  // Buddy's Steam app ID fills in when Recompa names none; Recompa's own stays when it does.
  const withId = catalog.merge(recompa.map((p) => (p.id === "balatro" ? { ...p, steamAppIds: [] } : p)), [{ ...buddy, steamAppIds: ["2379780"] }])
    .find((p) => p.id === "balatro")!;
  assert.deepEqual(withId.steamAppIds, ["2379780"]);
  const own = catalog.merge(recompa.map((p) => (p.id === "balatro" ? { ...p, steamAppIds: ["1"] } : p)), [{ ...buddy, steamAppIds: ["2379780"] }])
    .find((p) => p.id === "balatro")!;
  assert.deepEqual(own.steamAppIds, ["1"]);
});

test("the build a port needs comes from its instructions", () => {
  assert.equal(catalog.osIn("You need the files from your own copy of Cyberpunk 2077 **for macOS**."), "macos");
  assert.equal(catalog.osIn("Hollow Knight: Silksong from Steam (Linux version)"), "linux");
  assert.equal(catalog.osIn("RimWorld for Linux (Steam or GOG)"), "linux");
  assert.equal(catalog.osIn("Copy your PC installation to the nfsu1 folder."), null);
  // This catalog's own "Windows version" stands; the other catalog's "macOS version" fills in only when it's silent.
  assert.equal(catalog.withHint(need("Use the Windows version of the game."), "macOS version (2.5)").os, null);
  assert.equal(catalog.withHint(need("Copy the game folder."), "macOS version (2.5)").os, "macos");
});

test("Steam IDs come from store links and app numbers", () => {
  assert.deepEqual(catalog.steamIdsIn("You need PC Prototype (Steam, app 10150, build 19788432)."), ["10150"]);
  assert.deepEqual(catalog.steamIdsIn("FINAL FANTASY VI (PC, Steam 2015, app 382900)"), ["382900"]);
  assert.deepEqual(catalog.steamIdsIn("see https://store.steampowered.com/app/517790/Caesar_3/"), ["517790"]);
  assert.deepEqual(catalog.steamIdsIn("Copy the app folder 1234 times"), []);
});

test("a port that runs one store's build says which", () => {
  const sonic = ports()[0];
  // CyPort's fork build runs both stores, so its page offers either.
  assert.equal(catalog.storeOnly({ ...sonic, id: "cyport" }, null), null);
  assert.equal(catalog.storeOnly({ ...sonic, id: "cyport" }, need("Cyberpunk 2077 for Mac, GOG version 2.3.1.")), null);
  const cyport = catalog.withForkOverrides([{ ...sonic, id: "cyport" }, sonic])[0];
  assert.deepEqual(cyport.apks.map((a) => a.repo), ["xXJSONDeruloXx/cyport-android"]);
  assert.equal(cyport.apks[0].pkg, "com.cyport.android");
  // Upstream's CyPort on the same package reads as the old key: uninstall first.
  assert.equal(apk.trust(null, cyport.apks, "com.cyport.android", ["e78570dbbb2ea64edaf784d258ea8ae52072dbe53e64f53d13229b7df271f3bd"]), "old_key");
  assert.deepEqual(catalog.withForkOverrides([sonic])[0].apks, sonic.apks);
  assert.equal(catalog.storeOnly(sonic, need("Cyberpunk 2077 for macOS, version 2.5 (GOG).")), "gog");
  assert.equal(catalog.storeOnly(sonic, need("Use the Steam version of the game.")), "steam");
  assert.equal(catalog.storeOnly(sonic, need("Your copy from GOG or Steam works.")), null);
  assert.equal(catalog.storeOnly(sonic, need("Use the Steam or GOG version of the game.")), null);
  assert.equal(catalog.storeOnly(sonic, need("Use the GOG version, not Steam.")), "gog");
  assert.equal(catalog.storeOnly(sonic, need("Use the Steam version or GOG.")), null);
  assert.equal(catalog.storeOnly(sonic, need("Use the GOG release or the Steam one.")), null);
  assert.equal(catalog.storeOnly(sonic, need("Copy the game folder.")), null);
  assert.equal(catalog.storeOnly(sonic, need("GOG version 2.3.1; the Steam Mac version 2.5.0 also works.")), null);
  assert.equal(catalog.storeOnly(sonic, need("Use the Steam Linux build.")), "steam");
});

test("the shapes keep what the catalogs are read for", () => {
  const r = shaped.recompa() as { ports: { id: string; assets: { accepted?: unknown }[] }[] };
  assert.deepEqual(r.ports.map((p) => p.id), ["sonic-cd", "balatro"]);
  assert.equal(r.ports[0].assets[0].accepted, undefined);
  const b = shaped.buddy() as { games: { id: string }[] };
  assert.deepEqual(b.games.map((g) => g.id), ["github:x/devilutionx", "github:rubberduckycooly/sonic-cd-11-decompilation"]);
});
