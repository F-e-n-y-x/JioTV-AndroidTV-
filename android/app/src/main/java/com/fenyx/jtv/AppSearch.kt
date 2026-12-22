package com.fenyx.jtv

import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.atomic.AtomicLong

/**
 * Searches that start outside the screens (#34): the remote's Search / mic key reaching the activity
 * (MainActivity.onSearchRequested) and android.intent.action.SEARCH (an assistant "search JTV for …").
 * MainActivity asks, MainNavigation opens the Search screen, SearchScreen takes the words.
 */
object AppSearch {
    /** [query] null: listen (voice search); else type these words. [id] tells repeats apart. */
    data class Request(val query: String?, val id: Long)

    private val ids = AtomicLong()

    /** The latest unanswered request; MainNavigation clears it once Search is open. */
    val pending = MutableStateFlow<Request?>(null)

    /** Words for the Search field, set when Search opens; [takeQuery] hands them over once. */
    val query = androidx.compose.runtime.mutableStateOf<String?>(null)

    fun ask(query: String?) {
        pending.value = Request(query?.trim()?.takeIf { it.isNotEmpty() }, ids.incrementAndGet())
    }

    fun takeQuery(): String? = query.value.also { query.value = null }

    /** The words of a search intent ("" when it has none), or null when [action] isn't a search. */
    fun queryFrom(action: String?, query: String?): String? =
        if (action == android.content.Intent.ACTION_SEARCH) query.orEmpty() else null
}
