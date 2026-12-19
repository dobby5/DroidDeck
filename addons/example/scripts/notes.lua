-- Notes kept in the add-on's own database table (storage/schema.json).
local M = {}

function M.all()
  return app.db.query("notes", { orderBy = "created", desc = true, limit = 200 })
end

function M.get(id)
  return app.db.query("notes", { where = { id = id }, limit = 1 })[1]
end

function M.add(text)
  return app.db.insert("notes", { text = text:sub(1, 200), created = app.now() })
end

function M.remove(id)
  return app.db.delete("notes", { id = id })
end

return M
