// {{name}}: the add-on's entry module. The app calls the lifecycle hooks it exports; screens call the other exports.

export function onLoad(): void {
  app.state.update({ count: app.storage.get<number>("count") ?? 0 });
}

export function onEnable(): void {
  app.log.info("{{name}} is on");
}

export function onDisable(): void {
  app.log.info("{{name}} is off");
}

export function add(): void {
  const count = (app.state.get<number>("count") ?? 0) + 1;
  app.storage.set("count", count);
  app.state.set("count", count);
}
