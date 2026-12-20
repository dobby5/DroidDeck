import { Port } from "../src/catalog";
import * as data from "../src/data";
import * as match from "../src/match";
import * as view from "../src/view";
import { branchFor, plainText } from "../src/text";
import { ports } from "./fixtures";

const copy = (store: string, id: string | null, title: string, folder: string | null = null): match.Copy => ({ store, id, title, folder });

test("titles follow Decomp Buddy's rules", () => {
  assert.ok(match.sameGame("Fallout 2", "Fallout 2: A Post Nuclear Role Playing Game"));
  assert.ok(!match.sameGame("Fallout", "Fallout 2"));
  assert.ok(match.sameGame("Civilization II", "Sid Meier's Civilization II"));
  assert.ok(match.sameGame("Diablo", "Diablo"));
  assert.ok(match.sameGame("Batman: Arkham City", "Batman™: Arkham City - Game of the Year Edition"));
  assert.ok(!match.sameGame("Doom", "Doom Eternal"));
  // Another subtitle is another game; an edition's name or a tagline is not.
  assert.ok(!match.sameGame("Fallout", "Fallout: New Vegas"));
  assert.ok(!match.sameGame("Half-Life", "Half-Life: Alyx"));
  assert.ok(!match.sameGame("Deus Ex", "Deus Ex: Mankind Divided™"));
  assert.ok(!match.sameGame("Call of Duty", "Call of Duty: Infinite Warfare"));
  assert.ok(match.sameGame("Deus Ex", "Deus Ex: Game of the Year Edition"));
  assert.ok(match.sameGame("Fallout", "Fallout: A Post Nuclear Role Playing Game"));
  assert.ok(match.sameGame("Mafia II", "Mafia II: Definitive Edition"));
  assert.ok(!match.sameGame("The Elder Scrolls IV: Oblivion", "The Elder Scrolls IV: Oblivion Remastered"));
  assert.ok(match.sameGame("The Elder Scrolls IV: Oblivion", "The Elder Scrolls IV: Oblivion Game of the Year Edition (2009)"));
  // Punctuation doesn't matter.
  assert.ok(match.sameGame("The Sims: Legacy Collection", "The Sims™ Legacy Collection"));
});

test("a Steam ID in the catalog decides Steam matches", () => {
  const sonic = ports()[0];
  assert.equal(match.how(sonic, copy("steam", "200940", "Sonic CD")), "exact");
  assert.equal(match.how(sonic, copy("steam", "1", "Sonic CD")), null);
  assert.equal(match.how(sonic, copy("gog", "5", "Sonic CD")), "title");
  // Steam's DOOM (2016) shares the classic's name; a port of the classic names no ID, so the title alone can't place it.
  const doom = { ...sonic, name: "DOOM", game: "DOOM", aliases: [], steamAppIds: [] };
  assert.equal(match.how(doom, copy("steam", "379720", "DOOM")), null);
  assert.equal(match.how(doom, copy("steam", "2280", "DOOM")), "title");
});

test("installed copies rank before owned ones", () => {
  const diablo = ports()[2];
  const found = match.find(diablo, new match.Index([copy("gog", "1", "Diablo"), copy("gog", "1", "Diablo", "/sd/diablo"), copy("steam", "2", "Diablo IV")]));
  assert.equal(found.length, 2);
  assert.ok(match.isInstalled(found[0]));
  assert.ok(!match.isInstalled(found[1]));
});

test("matching thousands of owned games is quick", () => {
  const all = ports();
  const many = Array.from({ length: 3000 }, (_, i) => copy("gog", String(i), `Some Game ${i}: The Sequel`))
    .concat([copy("gog", "x", "Diablo + Hellfire"), copy("steam", "200940", "Sonic CD")]);
  const big: Port[] = Array.from({ length: 400 }, (_, i): Port => ({ ...all[i % all.length], id: `p${i}`, game: `Port ${i}`, name: `Port ${i}`, aliases: [], steamAppIds: [] })).concat(all);
  const start = Date.now();
  const index = new match.Index(many);
  const found: { [id: string]: match.Found[] } = {};
  for (const p of big) {
    const f = match.find(p, index);
    if (f.length) found[p.id] = f;
  }
  assert.ok(Date.now() - start < 5000, `took ${Date.now() - start} ms`);
  assert.deepEqual(Object.keys(found), ["sonic-cd"]);
  assert.equal(found["sonic-cd"][0].how, "exact");
});

test("the version a port names picks its Steam branch", () => {
  const br = (name: string, description = "") => ({ name, description, buildId: 0 });
  const b = [br("public"), br("1_5_12459"), br("1_5_12620"), br("2_5_old", "Patch 2.5"), br("2_51_old")];
  assert.equal(branchFor('version 1.5.12620 ("Voidheart")', b), "1_5_12620");
  // A longer version that starts the same is another build.
  assert.equal(branchFor("version 1.5.12620", [br("1_5_12620_1")].concat(b)), "1_5_12620");
  assert.equal(branchFor("version 2.5", [br("1_2_5")].concat(b)), "2_5_old");
  assert.equal(branchFor("version 2.5", [br("beta_2_5")]), "beta_2_5");
  assert.equal(branchFor("macOS game folder (version 2.5)", b), "2_5_old");
  assert.equal(branchFor("version 3.1", b), null);
  assert.equal(branchFor("Requires version 1.5.12620.", b), "1_5_12620");
  assert.equal(branchFor("Cyberpunk 2077", b), null);
});

test("Markdown becomes plain text", () => {
  assert.equal(plainText("Copy `Balatro.exe` from **Steam** (see [link](https://x))"), "Copy Balatro.exe from Steam (see link (https://x))");
  assert.equal(plainText("*one* and a*b"), "one and a*b");
});

test("other apps' private folders and media folders follow Android's rules", () => {
  assert.ok(data.isPrivateAppFolder("Android/data/org.x/files"));
  assert.ok(data.isPrivateAppFolder("/android/obb/org.x"));
  assert.ok(!data.isPrivateAppFolder("Android/media/org.x"));
  assert.ok(!data.isPrivateAppFolder("RSDK/v3"));
  assert.equal(data.safeName("Bad: Name?"), "Bad Name");
  assert.ok(!data.mayWrite("Android/data/org.x/files", 34, true));
  assert.ok(!data.mayWrite("Android/data/org.x/files", 29, false));
  assert.ok(data.mayWrite("Android/data/org.x/files", 29, true));
  assert.ok(data.mayWrite("Android/media/org.x/mw2", 34, false));
  assert.equal(data.kindOf("Android/media/dev.iw4j.iw4l/mw2/"), "app_media");
  assert.equal(data.kindOf("Android/obb/com.x/base"), "app_private");
  assert.equal(data.kindOf("RSDK/v3"), "public");
  assert.equal(data.packageOfFolder("Android/media/dev.iw4j.iw4l/mw2"), "dev.iw4j.iw4l");
  assert.equal(data.packageOfFolder("Games/Android/x"), null);
});

test("a catalog folder outside the storage root falls back to the staging folder", () => {
  const port = ports()[0];
  assert.equal(data.defaultTarget(port, { ...port.needs[0], path: "../escape" }, "/sd"), "/sd/Download/DroidDeckPorts/Sonic CD");
  assert.equal(data.defaultTarget(port, port.needs[0], "/sd"), "/sd/RSDK/v3");
});

test("another build reads its own private folder", () => {
  const diablo = ports()[2];
  const n = data.forBuild(diablo.needs[0], ["org.diasurgical.devilutionx", "org.other"], "org.other");
  assert.equal(n.path, "Android/data/org.other/files");
});

test("OpenSA2 imports only a ZIP of the whole game", () => {
  assert.ok(data.openSa2UsesZip({ ...ports()[0].apks[0], repo: "kittycache9/OpenSA2", pkg: "com.sa2recomp.app" }));
  assert.ok(!data.openSa2UsesZip(ports()[0].apks[0]));
  assert.ok(!data.openSa2UsesZip(null));
  assert.ok(data.openSa2Zip([{ name: "sonic2app.exe", size: 3 }, { name: "resource/gd_PC/x", size: 4 }]));
  assert.ok(!data.openSa2Zip([{ name: "sonic2app.exe", size: 3 }, { name: "resource/empty", size: 0 }]));
  assert.ok(!data.openSa2Zip([{ name: "game/sonic2app.exe", size: 3 }, { name: "resource/x", size: 1 }]));
});

test("a ZIP holds a game when it has what the need names", () => {
  const n = ports()[0].needs[0];
  assert.ok(data.zipHoldsGame([{ name: "RSDK/v3/Data.rsdk", size: 1 }], n));
  assert.ok(!data.zipHoldsGame([{ name: "RSDK/v3/Other.rsdk", size: 1 }], n));
  assert.ok(data.zipHoldsGame([{ name: "x/main.pak", size: 1 }, { name: "x/properties/a.xml", size: 1 }], { ...n, fileName: null, names: ["main.pak", "properties"] }));
  assert.ok(!data.zipHoldsGame([], null));
});

test("a whole-folder ZIP waits for unfinished folders inside it", () => {
  const root = "/sd/staged";
  const resource = root + "/resource";
  const pending = data.begin([], resource);
  assert.ok(!data.isPartial(pending, root));
  assert.ok(data.isTreePartial(pending, root));
  assert.ok(!data.isTreePartial(pending, "/sd/staged-other"));
  assert.ok(!data.isTreePartial(pending, root + ".zip"));
  assert.ok(!data.isTreePartial(data.finish(pending, resource, true), root));
  assert.ok(data.isTreePartial(data.begin([], root), resource));
});

test("a finished nested folder is ready until an overlapping write", () => {
  const root = "/sd/paused-parent";
  const nested = `${root}/export`;
  const incoming = `${nested}/sub`;
  const sibling = `${root}/unrelated`;
  const child = `${nested}/Data.rsdk`;
  const paused = data.begin([], root);
  const fileReady = data.finish(paused, child, false);
  assert.ok(data.isPartial(fileReady, `${child}/descendant`));
  const writing = data.begin(fileReady, nested);
  assert.ok(data.isPartial(writing, child));
  const done = data.finish(writing, nested, true);
  assert.ok(!data.isPartial(done, nested));
  assert.ok(!data.isPartial(done, child));
  assert.ok(!data.isPartial(data.prune(done, () => true), child));
  const pendingNested = data.begin(paused, incoming);
  const completeParent = data.finish(data.begin(pendingNested, nested), nested, true);
  assert.ok(data.isPartial(completeParent, `${incoming}/incomplete.bin`));
  assert.ok(!data.isPartial(completeParent, child));
  assert.ok(data.isPartial(done, root));
  assert.ok(data.isPartial(done, sibling));
  assert.ok(data.isPartial(data.begin(done, incoming), nested));
  assert.ok(data.isPartial(data.begin(done, root), nested));
  assert.ok(!data.isPartial(data.begin(done, sibling), nested));
});

test("a finished single file does not make its unfinished folder ready", () => {
  const folder = "/sd/paused-export";
  const marks = data.finish(data.begin([], folder), `${folder}/Data.rsdk`, false);
  assert.ok(data.isPartial(marks, folder));
  assert.ok(data.isPartial(marks, `${folder}/half.bin`));
  assert.ok(!data.isPartial(marks, `${folder}/Data.rsdk`));
  assert.ok(data.isPartial(data.begin(marks, folder), `${folder}/Data.rsdk`));
});

test("pruning drops marks of what is gone", () => {
  const marks = data.begin(data.begin([], "/sd/gone"), "/sd/half");
  assert.deepEqual(data.prune(marks, (p) => p !== "/sd/gone"), ["/sd/half"]);
});

const owned = (title: string, folder: string | null = null) => [{ copy: copy("steam", "1", title, folder), how: "title" as const }];

test("your games come first", () => {
  const all = ports();
  const rows: view.Row[] = [
    { port: all[0], found: [], installed: null },
    { port: all[1], found: owned("Balatro"), installed: null },
    { port: all[2], found: owned("Diablo", "/sd/g"), installed: null },
  ];
  assert.deepEqual(view.visible(rows, "", "all", "suggested").map((r) => r.port.id), ["db:devx", "balatro", "sonic-cd"]);
  assert.deepEqual(view.visible(rows, "", "yours", "suggested").map((r) => r.port.id), ["db:devx", "balatro"]);
  assert.deepEqual(view.visible(rows, "sonic", "all", "suggested").map((r) => r.port.id), ["sonic-cd"]);
  const byName = view.visible(rows, "", "all", "title_asc").map((r) => r.port.name.toLowerCase());
  assert.deepEqual(byName, byName.slice().sort());
  assert.deepEqual(view.visible(rows, "", "all", "title_desc").map((r) => r.port.name.toLowerCase()), byName.slice().reverse());
  const popular = view.visible(rows, "", "all", "popular").map((r) => r.port.downloads);
  assert.deepEqual(popular, popular.slice().sort((a, b) => b - a));
});

test("your games are the ones still to set up", () => {
  const all = ports();
  const rows: view.Row[] = [
    { port: all[1], found: owned("Balatro"), installed: { pkg: "com.example.balatro", version: "1.0", tag: null, repo: null, trust: "ok" } },
    { port: all[2], found: owned("Balatro"), installed: null },
  ];
  assert.deepEqual(view.visible(rows, "", "yours", "suggested").map((r) => r.port.id), [all[2].id]);
  assert.deepEqual(view.visible(rows, "", "installed", "suggested").map((r) => r.port.id), [all[1].id]);
});
