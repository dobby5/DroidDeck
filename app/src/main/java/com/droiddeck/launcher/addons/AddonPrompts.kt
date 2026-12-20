package com.droiddeck.launcher.addons

import android.app.Activity
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.droiddeck.launcher.R
import com.droiddeck.launcher.files.InAppFilePicker
import com.droiddeck.launcher.ui.FolderPicker
import com.droiddeck.launcher.ui.focusGlide
import java.io.File

/** Questions an add-on puts to the user through the launcher's own dialogs, so their answer is the user's alone. */
internal object AddonPrompts {
    /**
     * [suggested] is offered first; the picker opens straight away without one. With [launcher] the picker shows the
     * launcher's own storage, opens in [start], lists [place] among its places and offers [name] for a new folder.
     * [answer] gets the folder, or null.
     */
    class Folder(
        val addon: String, val title: String?, val suggested: File?, val launcher: Boolean = false, val start: File? = null,
        val name: String? = null, val place: File? = null, val answer: (File?) -> Unit,
    )

    val folders = mutableStateListOf<Folder>()
    private val main = Handler(Looper.getMainLooper())

    fun ask(request: Folder) = main.post { folders += request }

    fun drop(request: Folder) = main.post { folders -= request }

    fun answer(request: Folder, dir: File?) {
        if (folders.remove(request)) request.answer(dir)
    }
}

@Composable
internal fun AddonPromptsHost() {
    val request = AddonPrompts.folders.firstOrNull() ?: return
    val ctx = LocalContext.current
    var picking by remember(request) { mutableStateOf(request.suggested == null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val dir = if (r.resultCode == Activity.RESULT_OK) InAppFilePicker.pickedFile(r.data) else null
        if (dir != null || request.suggested == null) AddonPrompts.answer(request, dir) else picking = false
    }
    if (request.launcher && picking) {
        val rules = remember(request) { LauncherFolders.rules(ctx, request.start, request.place) }
        val title = request.title ?: ctx.getString(R.string.addons_folder_pick, request.addon)
        FolderPicker(title, request.name, rules, onDismiss = { if (request.suggested == null) AddonPrompts.answer(request, null) else picking = false },
            tag = "addonFolderPicker", viewKey = "addon-folders") { dir -> AddonPrompts.answer(request, dir) }
        return
    }
    LaunchedEffect(request, picking) {
        if (!picking || request.launcher) return@LaunchedEffect
        val start = generateSequence(request.suggested) { it.parentFile }.firstOrNull { it.isDirectory }
        val title = request.title ?: ctx.getString(R.string.addons_folder_pick, request.addon)
        picker.launch(InAppFilePicker.buildDirIntent(ctx, title, start?.path))
    }
    val suggested = request.suggested ?: return
    if (picking) return
    AlertDialog(
        onDismissRequest = { AddonPrompts.answer(request, null) },
        title = { Text(stringResource(R.string.addons_folder_title, request.addon)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                request.title?.let { Text(it) }
                Text(suggested.path, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.addons_folder_note))
            }
        },
        confirmButton = {
            Row {
                TextButton({ picking = true }, Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.addons_folder_other)) }
                TextButton({ AddonPrompts.answer(request, suggested) }, Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.addons_folder_use)) }
            }
        },
        dismissButton = { TextButton({ AddonPrompts.answer(request, null) }, Modifier.focusGlide(CircleShape)) { Text(stringResource(R.string.common_cancel)) } },
    )
}
