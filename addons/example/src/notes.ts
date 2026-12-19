// Notes kept in the add-on's own database table (storage/schema.json).
type Note = DroidDeckAddon.Row<"notes">;

export function all(): Note[] {
  return app.db.query("notes", { orderBy: "created", desc: true, limit: 200 });
}

export function get(id: number): Note | null {
  return app.db.query("notes", { where: { id }, limit: 1 })[0] ?? null;
}

export function add(text: string): number {
  return app.db.insert("notes", { text: text.slice(0, 200), created: Date.now() });
}

export function remove(id: number): number {
  return app.db.delete("notes", { id });
}
