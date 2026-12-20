import * as catalog from "../src/catalog";
import * as main from "../src/main";
import * as st from "../src/state";
import * as view from "../src/view";
import { buddyCatalog, buddyPlans, recompa } from "./fixtures";

interface Served {
  requests: { url: string; headers: { [name: string]: string } }[];
}

/** Serves the fixtures as the three feeds, through the shape each request names; a known ETag gets a 304. */
function serve(): Served {
  const served: Served = { requests: [] };
  const docs: { [url: string]: unknown } = {
    [catalog.RECOMPA.url]: recompa, [catalog.DECOMP_BUDDY.url]: buddyCatalog, [catalog.DECOMP_BUDDY_PLANS.url]: buddyPlans,
  };
  app.net.request = (r) => {
    const headers = r.headers ?? {};
    served.requests.push({ url: r.url, headers });
    const etag = `"${r.url.length}"`;
    if (headers["If-None-Match"] === etag) return Promise.resolve({ ok: false, status: 304, headers: {}, body: "", url: r.url, json: null });
    return Promise.resolve({ ok: true, status: 200, headers: { etag }, body: "", url: r.url, json: testing.shape(docs[r.url], r.json as DroidDeckAddon.JsonShape) });
  };
  return served;
}

function library() {
  app.library.games = () => Promise.resolve([
    { store: "steam", id: "200940", title: "Sonic CD", installed: true, folder: "/storage/emulated/0/Steam/Sonic CD", size: 10 },
    { store: "gog", id: "7", title: "Diablo", installed: false, size: 0 },
  ]);
  app.packages.info = () => Promise.resolve([]);
}

test("a refresh reads the feeds, matches the library and lists the ports", async () => {
  serve();
  library();
  await st.refresh(true);
  assert.deepEqual(st.S.ports.map((p) => p.id), ["sonic-cd", "balatro", "db:devx"]);
  assert.equal(st.S.found["sonic-cd"][0].how, "exact");
  assert.equal(st.S.found["db:devx"][0].copy.store, "gog");
  const l = view.list({ query: "", filter: "all", sort: "suggested", only: null });
  assert.deepEqual(l.shown.map((t) => t.id), ["sonic-cd", "db:devx", "balatro"]);
  assert.equal(l.shown[0].badge, "state_found");
  assert.equal(l.shown[0].store, "Steam");
  assert.deepEqual(l.counts, { all: 3, yours: 2, installed: 0, updates: 0 });
});

test("an unchanged catalog is revalidated with its ETag and not read again", async () => {
  const served = serve();
  library();
  await st.refresh(true);
  const written = app.files.read("ports.json");
  await st.refresh(true);
  assert.equal(served.requests.length, 6);
  assert.ok(served.requests.slice(3).every((r) => r.headers["If-None-Match"] !== undefined));
  assert.equal(app.files.read("ports.json"), written);
  assert.equal(st.S.ports.length, 3);
});

test("feeds read within six hours are not asked again", async () => {
  const served = serve();
  library();
  await st.refresh(true);
  await st.refresh(false);
  assert.equal(served.requests.length, 3);
});

test("a game's page gets a button for its port", async () => {
  serve();
  library();
  await st.refresh(true);
  assert.deepEqual(main.gamePage({ store: "steam", id: "200940", title: "Sonic CD", steamAppId: 200940 }),
    [{ label: "library_button_state(state_found)", screen: "ui/port.json", params: { id: "sonic-cd" } }]);
  assert.deepEqual(main.gamePage({ store: "steam", id: "1", title: "Something else", steamAppId: 1 }), []);
});

test("an installed port signed by its author is placed by its hash", async () => {
  serve();
  library();
  app.packages.info = (names) => Promise.resolve(names.indexOf("org.rems.soniccd") >= 0 ? [{
    name: "org.rems.soniccd", versionName: "1.3.2", versionCode: 5, updatedAt: 1, signers: ["cc"], targetSdk: 34, permissions: [], granted: [], launchable: true,
  }] : []);
  app.packages.digest = () => Promise.resolve(null);
  await st.refresh(true);
  assert.equal(st.firstInstalled("sonic-cd")?.trust, "ok");
  assert.equal(st.firstInstalled("sonic-cd")?.tag, null);
  // An install the add-on did not make is placed by its APK's hash when no version name matches.
  app.packages.digest = () => Promise.resolve("AB");
  await st.refreshInstalled();
  assert.equal(st.firstInstalled("sonic-cd")?.tag, "1.3.3");
  assert.equal(st.update(st.S.ports[0]), null);
});

test("the detail page lists what the port still needs", async () => {
  serve();
  library();
  app.library.steamPlan = () => Promise.resolve({ downloadBytes: 0, installBytes: 0, buildId: 0, branches: [], error: null });
  app.folders.size = () => Promise.resolve(2048);
  app.folders.stat = () => null;
  await st.refresh(true);
  const d = view.detail("sonic-cd");
  assert.ok(d);
  assert.deepEqual(d.steps.map((s) => s.tag), ["port-check-app", "port-check-files"]);
  assert.equal(d.steps[1].state, "warn");
  assert.equal(d.actions.install.has, true);
  assert.deepEqual(d.files[0].rows.map((r) => r.label), ["from", "how", "to"]);
});

test("a page reads every job from one list of the queue", () => {
  const running = { key: st.jobKey("apk", "sonic-cd"), state: "running" } as DroidDeckAddon.DownloadStatus;
  let lists = 0;
  app.downloads.list = () => {
    lists++;
    return [running];
  };
  app.downloads.status = () => {
    throw new Error("asked for one job");
  };
  const seen = st.withJobs(() => [st.active("apk", "sonic-cd"), st.active("data", "sonic-cd"), st.withJobs(() => st.job("apk", "sonic-cd"))]);
  assert.deepEqual(seen, [running, null, running]);
  assert.equal(lists, 1);
});
