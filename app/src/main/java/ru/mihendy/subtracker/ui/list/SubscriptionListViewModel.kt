package ru.mihendy.subtracker.ui.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ru.mihendy.subtracker.data.SubscriptionRepository

class SubscriptionListViewModel(private val repository: SubscriptionRepository) : ViewModel() {
    private val store = SubscriptionListStore()

    val state = store.state
    val syncErrors = repository.syncErrors

    init {
        SubscriptionListService(repository, viewModelScope).connect(state, ::dispatch)
    }

    fun returnSyncError() = repository.returnSyncError()

    fun dispatch(action: SubscriptionListAction) = store.dispatch(action)
}
