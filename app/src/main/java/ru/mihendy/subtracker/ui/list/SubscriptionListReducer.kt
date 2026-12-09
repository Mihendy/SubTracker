package ru.mihendy.subtracker.ui.list

fun reduceSubscriptionList(
    state: SubscriptionListState,
    action: SubscriptionListAction,
): SubscriptionListState {
    val content = state.content
    val screen = state.screen
    return when (action) {
        SubscriptionListAction.Reload ->
            state.copy(content = ListContent.Loading(content.requestId + 1))

        is SubscriptionListAction.Loaded ->
            if (content is ListContent.Loading && action.id == content.requestId) {
                state.copy(content = ListContent.Loaded(action.id, action.items))
            } else state

        is SubscriptionListAction.LoadFailed ->
            if (content is ListContent.Loading && action.id == content.requestId) {
                state.copy(content = ListContent.Failed(action.id))
            } else state

        is SubscriptionListAction.ItemsChanged ->
            state.copy(content = ListContent.Loaded(content.requestId, action.items))

        is SubscriptionListAction.Open ->
            state.copy(screen = screen.copy(editor = OpenEditor(action.id)))

        is SubscriptionListAction.EditorOpened ->
            if (action.editor == screen.editor) {
                state.copy(screen = screen.copy(editor = null))
            } else state

        is SubscriptionListAction.AskToDelete ->
            if (screen.mutation == null) {
                state.copy(screen = screen.copy(confirming = action.subscription))
            } else state

        SubscriptionListAction.CancelDelete ->
            state.copy(screen = screen.copy(confirming = null))

        SubscriptionListAction.ConfirmDelete -> {
            val subscription = screen.confirming
            if (subscription == null || screen.mutation != null) state
            else state.copy(
                screen = screen.copy(
                    confirming = null,
                    mutation = ListMutation.Delete(subscription),
                    notice = null,
                ),
            )
        }

        is SubscriptionListAction.MutationFinished -> {
            if (action.mutation != screen.mutation) return state
            val notice = when (val mutation = action.mutation) {
                is ListMutation.Delete ->
                    if (action.saved) {
                        ListNotice.Deleted(mutation.subscription)
                    } else {
                        ListNotice.DeleteFailed(mutation)
                    }

                is ListMutation.Restore ->
                    if (action.saved) null else ListNotice.RestoreFailed(mutation)
            }
            state.copy(screen = screen.copy(mutation = null, notice = notice))
        }

        is SubscriptionListAction.NoticeClosed -> {
            if (action.notice != screen.notice) return state
            val mutation = if (action.undo && action.notice is ListNotice.Deleted) {
                ListMutation.Restore(action.notice.subscription)
            } else screen.mutation
            state.copy(screen = screen.copy(notice = null, mutation = mutation))
        }
    }
}
