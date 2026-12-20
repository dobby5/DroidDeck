// Recomps: Android ports of PC games from the Recompa and Decomp Buddy catalogs, set up with the player's own game files.
import * as st from "./state";
import * as view from "./view";

const list: view.ListState = { query: "", filter: "all", sort: "suggested", only: null };
let shown: string | null = null;
let pending: DroidDeckAddon.Handle | null = null;

/** Redraws at most every 150 ms: download rows report many times a second. */
function draw() {
  if (pending !== null) return;
  pending = app.tasks.after(150, () => {
    pending = null;
    render();
  });
}

function render() {
  st.withJobs(() => {
    app.state.set("list", view.list(list));
    if (shown !== null) app.state.set("port", view.detail(shown));
  });
  app.navigation.badge("recomps", st.updates().length);
}

export function onLoad(): void {
  st.onChange(draw);
  view.onRedraw(draw);
  app.state.update({ query: "", filter: "all", sort: "suggested", detailsOpen: true, list: view.list(list), port: null });
  app.events.on("app.foreground", (on) => {
    if (on !== true) return;
    st.resumeWaiting();
    view.forgetDisk();
    void st.refreshInstalled();
    st.checkInBackground();
    draw();
  });
  app.events.on("downloads.changed", (s) => {
    const state = (s as { state?: string } | null)?.state;
    if (state === "installed" || state === "failed" || state === "cancelled") view.forgetDisk();
    draw();
  });
  void st.refresh(false, true).then(() => {
    st.resumeStoreJobs();
    render();
  });
}

/** The list opens: from its tab, or from a game's page with that game's ports. */
export function opened(e: ActionEvent<{ only: string[] | null; title: string | null }>): void {
  list.only = e.only && e.only.length ? { title: e.title ?? "", ids: e.only } : null;
  if (!st.S.loaded) void st.refresh();
  app.library.refresh();
  render();
}

export function changed(): void {
  list.query = app.state.get<string>("query") ?? "";
  list.sort = (app.state.get<string>("sort") ?? "suggested") as view.Sort;
  render();
}

export function filter(e: ActionEvent<{ f: view.Filter }>): void {
  if (e.f === "all") list.only = null;
  list.filter = e.f;
  app.state.set("filter", e.f);
  render();
}

export function openPort(e: ActionEvent<{ id: string }>): void {
  app.ui.open("ui/port.json", { id: e.id });
}

export function showPort(e: ActionEvent<{ id: string }>): void {
  shown = e.id;
  view.forgetDisk();
  render();
}

export function act(e: ActionEvent<{ id: string }>): void {
  view.run(e.id);
  draw();
}

export function updateAll(): void {
  void st.updateAll();
  draw();
}

export function retry(): void {
  void st.refresh(true);
}

export function gamePage(game: DroidDeckAddon.GamePage): DroidDeckAddon.GameAction[] {
  return view.gameActions(game.store ?? "", game.id ?? "", game.title ?? "", game.steamAppId);
}
