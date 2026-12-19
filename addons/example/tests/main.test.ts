import * as main from "../src/main";

test("presses count and survive a reload", () => {
  main.onLoad();
  main.press();
  main.press();
  assert.equal(app.state.get("count"), 2);
  main.onLoad();
  assert.equal(app.state.get("count"), 2);
  main.reset();
  assert.equal(app.storage.get("count"), 0);
});

test("the tenth press notifies when allowed", () => {
  const shown: string[] = [];
  app.notify.show = (n) => { shown.push(n.text ?? ""); return true; };
  for (let i = 0; i < 10; i++) main.press();
  assert.deepEqual(shown, ["count(10)"]);
});

test("notes are added, opened and deleted", () => {
  main.onLoad();
  main.addNote();
  assert.equal(app.db.count("notes"), 0);
  app.state.set("draft", "Buy milk");
  main.addNote();
  const list = app.state.get<{ id: number; text: string }[]>("notes") ?? [];
  assert.deepEqual(list.map((n) => n.text), ["Buy milk"]);
  assert.equal(app.state.get("draft"), "");
  main.openNote({ id: list[0].id });
  assert.equal(app.state.get<{ text: string }>("note")?.text, "Buy milk");
  main.deleteNote({ id: list[0].id });
  assert.deepEqual(app.state.get("notes"), []);
});

test("enabling greets by the name setting", () => {
  main.onEnable();
  assert.deepEqual(testing.log(), ["I greeting DroidDeck"]);
});
