package com.nexo.data.local

import com.nexo.data.local.dao.OrphanBookDao
import com.nexo.domain.session.ActiveUserProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Hands books saved without an owner to the first account that becomes active,
 * whichever writer publishes it (session restore, sign-in, or the widget's cold
 * start). Adoption is idempotent: once the orphans are owned, later runs match
 * no row.
 */
class OrphanBookAdoption(
    private val dao: OrphanBookDao,
    private val activeUserProvider: ActiveUserProvider,
) {
    fun install(scope: CoroutineScope): Job =
        scope.launch {
            activeUserProvider.userId.filterNotNull().collect { userId ->
                runCatching { dao.adoptOrphans(userId) }
            }
        }
}
