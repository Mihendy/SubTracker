package ru.mihendy.subtracker.ui.list

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import ru.mihendy.subtracker.data.Importance
import ru.mihendy.subtracker.data.Money
import ru.mihendy.subtracker.data.Subscription
import java.math.BigDecimal
import java.time.LocalDate

class SubscriptionListReducerTest {
    private val subscription = Subscription(
        name = "Музыка",
        price = Money(BigDecimal("199"), Money.RUB),
        nextPaymentDate = LocalDate.of(2026, 12, 1),
        importance = Importance.NORMAL,
    )

    @Test
    fun confirmDeleteRequestsMutation() {
        val state = SubscriptionListState(
            content = ListContent.Loaded(1, listOf(subscription)),
            screen = ListScreenState(confirming = subscription),
        )
        val result = reduceSubscriptionList(state, SubscriptionListAction.ConfirmDelete)

        val mutation = result.screen.mutation as ListMutation.Delete
        assertEquals(state.copy(screen = ListScreenState(mutation = mutation)), result)
        assertEquals(subscription, mutation.subscription)
    }

    @Test
    fun repositoryUpdateRecoversFromLoadFailure() {
        val store = SubscriptionListStore()
        store.dispatch(SubscriptionListAction.LoadFailed(1))
        assertEquals(ListContent.Failed(1), store.state.value.content)

        store.dispatch(SubscriptionListAction.ItemsChanged(emptyList()))

        assertEquals(ListContent.Loaded(1, emptyList()), store.state.value.content)
    }

    @Test
    fun repositorySnapshotTakesPrecedenceOverPendingLoadResponse() {
        val store = SubscriptionListStore()
        store.dispatch(SubscriptionListAction.ItemsChanged(listOf(subscription)))

        store.dispatch(SubscriptionListAction.LoadFailed(1))
        store.dispatch(SubscriptionListAction.Loaded(1, emptyList()))

        assertEquals(ListContent.Loaded(1, listOf(subscription)), store.state.value.content)
    }

    @Test
    fun retryClearsFailureAndIgnoresPreviousRequest() {
        val store = SubscriptionListStore()
        store.dispatch(SubscriptionListAction.LoadFailed(1))
        store.dispatch(SubscriptionListAction.Reload)
        assertEquals(ListContent.Loading(2), store.state.value.content)

        store.dispatch(SubscriptionListAction.LoadFailed(1))
        store.dispatch(SubscriptionListAction.Loaded(1, listOf(subscription)))
        assertEquals(ListContent.Loading(2), store.state.value.content)

        store.dispatch(SubscriptionListAction.Loaded(2, listOf(subscription)))
        assertEquals(ListContent.Loaded(2, listOf(subscription)), store.state.value.content)
    }

    @Test
    fun lateResponseCannotReplaceNewerList() = runBlocking {
        val store = SubscriptionListStore()
        val firstId = store.state.value.content.requestId
        val first = CompletableDeferred<List<Subscription>>()
        val second = CompletableDeferred<List<Subscription>>()
        val firstResponse = launch {
            store.dispatch(SubscriptionListAction.Loaded(firstId, first.await()))
        }
        store.dispatch(SubscriptionListAction.Reload)
        val secondId = store.state.value.content.requestId
        val secondResponse = launch {
            store.dispatch(SubscriptionListAction.Loaded(secondId, second.await()))
        }

        second.complete(listOf(subscription))
        secondResponse.join()
        val newest = store.state.value
        assertEquals(ListContent.Loaded(secondId, listOf(subscription)), newest.content)

        first.complete(emptyList())
        firstResponse.join()
        assertEquals(newest, store.state.value)
    }
}
