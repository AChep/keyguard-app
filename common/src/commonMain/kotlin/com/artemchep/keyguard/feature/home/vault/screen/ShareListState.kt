package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.artemchep.keyguard.common.service.browser.PhoneLogin
import com.artemchep.keyguard.common.service.browser.PhoneReview
import com.artemchep.keyguard.common.service.browser.WebRow
import com.artemchep.keyguard.common.service.browser.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

// Keep short lists synchronous so they can be displayed in the same frame as the input.
private const val INLINE_LIST_LIMIT = 128

/** Search belongs to this wizard, while field selections belong to an individual prompt. */
internal class WebPickerState {
    var query by mutableStateOf("")
    val scroll = LazyListState()

    @Composable
    fun matches(view: WebView): List<IndexedValue<WebRow>>? {
        val term = query.trim()
        val rows = view.rows
        if (term.isEmpty() || rows.size <= INLINE_LIST_LIMIT) {
            return remember(view, term) { webPickerMatches(rows, term) }
        }
        // A fresh slot clears any stale click targets while a new query or catalog is pending.
        return key(view, term) {
            val matches by produceState<List<IndexedValue<WebRow>>?>(null) {
                value = withContext(Dispatchers.Default) { webPickerMatches(rows, term, coroutineContext) }
            }
            matches
        }
    }
}

private fun webPickerMatches(
    rows: List<WebRow>,
    term: String,
    context: CoroutineContext = EmptyCoroutineContext,
): List<IndexedValue<WebRow>> {
    if (term.isEmpty()) {
        // Only create indexed rows for items the lazy list actually requests.
        return object : AbstractList<IndexedValue<WebRow>>() {
            override val size get() = rows.size

            override fun get(index: Int) = IndexedValue(index, rows[index])
        }
    }
    return buildList {
        rows.forEachIndexed { index, row ->
            context.ensureActive()
            if (row.label.contains(term, ignoreCase = true) || row.detail.contains(term, ignoreCase = true)) {
                add(IndexedValue(index, row))
            }
        }
    }
}

/** Ordering belongs to the review. Consent still resets on every duration or login change. */
@Composable
internal fun rememberPhoneAccount(
    review: PhoneReview,
    accountId: String?,
): List<PhoneLogin>? {
    val orders = remember(review) { mutableMapOf<String, List<PhoneLogin>>() }
    if (accountId == null) return emptyList()

    return key(review, accountId) {
        if (review.logins.size <= INLINE_LIST_LIMIT) {
            orders.getOrPut(accountId) { review.account(accountId) }
        } else {
            val account by produceState(orders[accountId]) {
                if (value == null) {
                    val sorted = withContext(Dispatchers.Default) { review.account(accountId, coroutineContext) }
                    orders[accountId] = sorted
                    value = sorted
                }
            }
            account
        }
    }
}

private fun PhoneReview.account(
    id: String,
    context: CoroutineContext = EmptyCoroutineContext,
): List<PhoneLogin> = logins.filter {
    context.ensureActive()
    it.accountId == id
}.sortedBy { it.title.lowercase() }
