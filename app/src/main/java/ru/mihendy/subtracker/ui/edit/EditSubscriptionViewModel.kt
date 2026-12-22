package ru.mihendy.subtracker.ui.edit

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.mihendy.subtracker.data.Subscription
import ru.mihendy.subtracker.data.SubscriptionId
import ru.mihendy.subtracker.data.SubscriptionRepository
import timber.log.Timber
import java.io.IOException
import java.time.LocalDate

sealed interface EditContent {
    data object Loading : EditContent
    data object Failed : EditContent
    data class Ready(val initialDraft: SubscriptionDraft) : EditContent
}

enum class EditOperation {
    Idle, Saving, Deleting, Saved, Deleted, SaveFailed, DeleteFailed,
}

data class EditSubscriptionState(
    val content: EditContent = EditContent.Loading,
    val operation: EditOperation = EditOperation.Idle,
)

class EditSubscriptionViewModel(
    private val id: SubscriptionId?,
    private val repository: SubscriptionRepository,
) : ViewModel() {
    private val current = MutableStateFlow(EditSubscriptionState())
    val state = current.asStateFlow()
    val canDelete = id != null

    init {
        load()
    }

    fun retry() {
        if (current.value.content == EditContent.Failed) load()
    }

    private fun load() {
        current.update { it.copy(content = EditContent.Loading) }
        viewModelScope.launch {
            val content = try {
                val draft = id?.let { repository.get(it) }?.let(SubscriptionDraft::from)
                    ?: SubscriptionDraft(nextPaymentDate = LocalDate.now())
                EditContent.Ready(draft)
            } catch (e: IOException) {
                Timber.e(e, "Не удалось открыть подписку")
                EditContent.Failed
            }
            current.update { it.copy(content = content) }
        }
    }

    fun save(subscription: Subscription) =
        runOperation(EditOperation.Saving, EditOperation.Saved, EditOperation.SaveFailed) {
            repository.save(subscription)
        }

    fun delete() {
        val subscriptionId = id ?: return
        runOperation(EditOperation.Deleting, EditOperation.Deleted, EditOperation.DeleteFailed) {
            repository.delete(subscriptionId)
        }
    }

    fun dismissError(operation: EditOperation) {
        current.update {
            if (it.operation == operation) it.copy(operation = EditOperation.Idle) else it
        }
    }

    private fun runOperation(
        pending: EditOperation,
        succeeded: EditOperation,
        failed: EditOperation,
        operation: suspend () -> Boolean,
    ) {
        if (current.value.operation != EditOperation.Idle) return
        current.update { it.copy(operation = pending) }
        viewModelScope.launch {
            val result = if (operation()) succeeded else failed
            current.update { it.copy(operation = result) }
        }
    }
}
