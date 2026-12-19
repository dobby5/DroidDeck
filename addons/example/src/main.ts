// Hello DroidDeck: a page that greets you, counts presses and keeps notes.
import * as notes from "./notes";

export function onInstall(): void {
  app.log.info("installed");
}

export function onUpdate(previous: string): void {
  app.log.info(`updated from ${previous}`);
}

export function onLoad(): void {
  app.state.update({ count: count(), notes: notes.all(), draft: "" });
}

export function onEnable(): void {
  app.log.info(`greeting ${app.settings.get("name")}`);
}

export function onDisable(): void {
  app.log.info("turned off");
}

export function onUninstall(): void {
  app.log.info("uninstalling");
}

export function opened(): void {
  app.state.set("notes", notes.all());
}

export function press(): void {
  const next = count() + 1;
  app.storage.set("count", next);
  app.state.set("count", next);
  if (next % 10 === 0 && app.permissions.has("notifications")) {
    app.notify.show({ id: "milestone", title: app.locale.get("title"), text: app.locale.get("count", next) });
  }
}

export function reset(): void {
  app.storage.set("count", 0);
  app.state.set("count", 0);
}

export function addNote(): void {
  const text = app.state.get<string>("draft");
  if (typeof text !== "string" || text.trim() === "") return;
  notes.add(text);
  app.state.update({ draft: "", notes: notes.all() });
}

export function openNote(e: ActionEvent<{ id: number }>): void {
  app.state.set("note", notes.get(e.id));
}

export function deleteNote(e: ActionEvent<{ id: number }>): void {
  notes.remove(e.id);
  app.state.set("notes", notes.all());
}

function count(): number {
  return app.storage.get<number>("count") ?? 0;
}
