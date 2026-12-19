import * as main from "../src/main";

test("add counts and keeps the count", () => {
  main.onLoad();
  main.add();
  main.add();
  assert.equal(app.state.get("count"), 2);
  assert.equal(app.storage.get("count"), 2);
});
