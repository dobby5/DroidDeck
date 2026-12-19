-- Hello DroidDeck: a page that greets you, counts presses and keeps notes.
local notes = require("notes")

function onInstall()
  app.log.info("installed")
end

function onUpdate(previous)
  app.log.info("updated from " .. tostring(previous))
end

function onLoad()
  app.state.update({ count = app.storage.get("count") or 0, notes = notes.all(), draft = "" })
end

function onEnable()
  app.log.info("greeting " .. tostring(app.settings.get("name")))
end

function onDisable()
  app.log.info("turned off")
end

function onUninstall()
  app.log.info("uninstalling")
end

function opened()
  app.state.set("notes", notes.all())
end

function press()
  local count = (app.storage.get("count") or 0) + 1
  app.storage.set("count", count)
  app.state.set("count", count)
  if count % 10 == 0 and app.permissions.has("notifications") then
    app.notify.show({ id = "milestone", title = app.locale.get("title"), text = app.locale.get("count", count) })
  end
end

function reset()
  app.storage.set("count", 0)
  app.state.set("count", 0)
end

function addNote()
  local text = app.state.get("draft")
  if type(text) ~= "string" or text:match("^%s*$") then return end
  notes.add(text)
  app.state.update({ draft = "", notes = notes.all() })
end

function openNote(e)
  app.state.set("note", notes.get(e.id))
end

function deleteNote(e)
  notes.remove(e.id)
  app.state.set("notes", notes.all())
end
