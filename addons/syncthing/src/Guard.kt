/**
 * Which folders Syncthing may sync: those in the launcher's storage [roots], never in or around the add-ons' own
 * folder that holds Syncthing's config and database. `~` is Syncthing's home, [home].
 */
class Guard(private val home: String, roots: List<String>, forbidden: List<String>, private val canonical: (String) -> String?) {
    private val roots = roots.mapNotNull(canonical)
    private val forbidden = forbidden.mapNotNull(canonical)

    fun allows(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return false
        val expanded = when {
            trimmed == "~" -> home
            trimmed.startsWith("~/") -> home.trimEnd('/') + "/" + trimmed.removePrefix("~/")
            else -> trimmed
        }
        if (!expanded.startsWith("/")) return false
        val target = canonical(expanded) ?: return false
        return roots.any { within(target, it) } && forbidden.none { within(target, it) || within(it, target) }
    }

    private fun within(target: String, root: String) = target == root || target.startsWith(root.trimEnd('/') + "/")
}
