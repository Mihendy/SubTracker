package ru.mihendy.subtracker.ui.list

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.mihendy.subtracker.R
import ru.mihendy.subtracker.data.SyncStatus
import ru.mihendy.subtracker.data.SubscriptionId

@Composable
fun SubscriptionListRoute(
    model: SubscriptionListViewModel,
    onOpen: (SubscriptionId?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val syncState by model.syncState.collectAsStateWithLifecycle()
    var showSyncSettings by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val snackbarMutex = remember { Mutex() }
    val resources = LocalResources.current

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, lifecycle, resources) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            model.syncErrors.collect {
                var shown = false
                try {
                    snackbarMutex.withLock {
                        currentCoroutineContext().ensureActive()
                        // Все сообщения используют один мьютекс. Хост свободен,
                        // поэтому showSnackbar сразу начинает показ.
                        shown = true
                        snackbar.showSnackbar(resources.getString(R.string.list_sync_failed))
                    }
                } finally {
                    if (!shown) model.returnSyncError()
                }
            }
        }
    }

    val editor = state.screen.editor
    LaunchedEffect(editor) {
        if (editor != null) {
            onOpen(editor.id)
            model.dispatch(SubscriptionListAction.EditorOpened(editor))
        }
    }

    val notice = state.screen.notice
    LaunchedEffect(notice, resources) {
        if (notice == null) return@LaunchedEffect
        val result = snackbarMutex.withLock {
            when (notice) {
                is ListNotice.Deleted -> snackbar.showSnackbar(
                    message = resources.getString(R.string.list_deleted, notice.subscription.name),
                    actionLabel = resources.getString(R.string.list_undo),
                    duration = SnackbarDuration.Short,
                )
                is ListNotice.DeleteFailed -> snackbar.showSnackbar(
                    resources.getString(R.string.edit_delete_failed),
                )
                is ListNotice.RestoreFailed -> snackbar.showSnackbar(
                    resources.getString(R.string.edit_save_failed),
                )
            }
        }
        model.dispatch(
            SubscriptionListAction.NoticeClosed(notice, result == SnackbarResult.ActionPerformed),
        )
    }

    if (showSyncSettings) {
        SyncSettings(
            state = syncState,
            onConnect = model::connect,
            onDisconnect = model::disconnect,
            onDismiss = { showSyncSettings = false },
        )
    }

    SubscriptionListScreen(
        state = state,
        snackbarHostState = snackbar,
        onAction = model::dispatch,
        modifier = modifier,
        onOpenSync = {
            showSyncSettings = true
            when (syncState.status) {
                SyncStatus.CloudDenied, SyncStatus.Failed, SyncStatus.Synced -> model.refresh()
                else -> Unit
            }
        },
    )
}
