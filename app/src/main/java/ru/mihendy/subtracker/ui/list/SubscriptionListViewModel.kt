package ru.mihendy.subtracker.ui.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.launch
import ru.mihendy.subtracker.data.SubscriptionRepository
import ru.mihendy.subtracker.data.SyncCredentials

class SubscriptionListViewModel(private val repository: SubscriptionRepository) : ViewModel() {
    private val store = SubscriptionListStore()

    val state = store.state
    val syncErrors = repository.syncErrors
    val syncState = repository.syncState

    init {
        SubscriptionListService(repository, viewModelScope).connect(state, ::dispatch)
    }

    fun returnSyncError() = repository.returnSyncError()

    fun connect(credentials: SyncCredentials) {
        viewModelScope.launch { repository.connect(credentials) }
    }

    fun disconnect() {
        viewModelScope.launch { repository.disconnect() }
    }

    fun refresh() {
        viewModelScope.launch { repository.refreshFromBackend() }
    }

    fun dispatch(action: SubscriptionListAction) = store.dispatch(action)
}
