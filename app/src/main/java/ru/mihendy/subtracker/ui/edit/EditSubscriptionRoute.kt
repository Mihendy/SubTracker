package ru.mihendy.subtracker.ui.edit

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.mihendy.subtracker.R

/** Черновик сохраняется Compose, загрузка и запись принадлежат ViewModel редактора. */
@Composable
fun EditSubscriptionRoute(
    model: EditSubscriptionViewModel,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by model.state.collectAsStateWithLifecycle()
    var draft by rememberSaveable(stateSaver = SubscriptionDraft.Saver) {
        mutableStateOf(null)
    }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    val content = state.content
    LaunchedEffect(content) {
        if (draft == null && content is EditContent.Ready) draft = content.initialDraft
    }

    val operation = state.operation
    LaunchedEffect(operation) {
        when (operation) {
            EditOperation.Saved, EditOperation.Deleted -> onDone()
            EditOperation.SaveFailed, EditOperation.DeleteFailed -> {
                val message = if (operation == EditOperation.SaveFailed) {
                    R.string.edit_save_failed
                } else {
                    R.string.edit_delete_failed
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                model.dismissError(operation)
            }
            EditOperation.Idle, EditOperation.Saving, EditOperation.Deleting -> Unit
        }
    }

    val current = draft ?: (content as? EditContent.Ready)?.initialDraft
    if (current == null || operation == EditOperation.Saving || operation == EditOperation.Deleting) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (content == EditContent.Failed) {
                TextButton(onClick = model::retry) { Text(stringResource(R.string.list_retry)) }
            } else {
                CircularProgressIndicator()
            }
        }
    } else {
        EditSubscriptionScreen(
            draft = current,
            onDraftChange = { draft = it },
            onSave = { current.toSubscription()?.let(model::save) },
            onDelete = if (model.canDelete) ({ confirmDelete = true }) else null,
            modifier = modifier,
        )
    }

    if (confirmDelete && model.canDelete && current != null) {
        DeleteConfirmDialog(
            name = current.name,
            onConfirm = {
                confirmDelete = false
                model.delete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/** Диалог «Удалить подписку «…»?» с кнопками «Удалить» и «Отмена». */
@Composable
private fun DeleteConfirmDialog(
    name: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_delete_confirm, name)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.edit_delete)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) }
        },
    )
}
