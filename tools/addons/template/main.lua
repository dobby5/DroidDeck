-- {{name}}: the scripts of the add-on. The app calls the lifecycle hooks below; screens call the other functions.

function onLoad()
  app.state.update({ count = app.storage.get("count") or 0 })
end

function onEnable()
  app.log.info("{{name}} is on")
end

function onDisable()
  app.log.info("{{name}} is off")
end

function add()
  local count = (app.state.get("count") or 0) + 1
  app.storage.set("count", count)
  app.state.set("count", count)
end
