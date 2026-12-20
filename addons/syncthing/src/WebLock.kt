/**
 * Runs in Syncthing's web UI after each page loads: a new folder's path cannot be typed there, so every folder added
 * in the web UI lands in the Sync folder, and [note] says how to sync another one.
 */
object WebLock {
    fun script(note: String) = """
        (function (note) {
          if (window.droiddeckPathLock) return;
          window.droiddeckPathLock = true;
          function lock() {
            var input = document.getElementById('folderPath');
            if (!input) return;
            if (!input.readOnly) input.readOnly = true;
            if (input.hasAttribute('list')) input.removeAttribute('list');
            if (!document.getElementById('droiddeck-path-note')) {
              var p = document.createElement('p');
              p.id = 'droiddeck-path-note';
              p.className = 'help-block';
              p.textContent = note;
              input.parentNode.insertBefore(p, input.nextSibling);
            }
          }
          new MutationObserver(lock).observe(document.documentElement, { subtree: true, childList: true, attributes: true, attributeFilter: ['readonly'] });
          lock();
        })(${JSON.stringify(note)});
    """.trimIndent()
}
