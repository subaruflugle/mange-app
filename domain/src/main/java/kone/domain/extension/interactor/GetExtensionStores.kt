package kone.domain.extension.interactor

import dev.zacsweers.metro.Inject
import kone.domain.extension.model.ExtensionStore
import kone.domain.extension.repository.ExtensionStoreRepository
import kotlinx.coroutines.flow.Flow

@Inject
class GetExtensionStores(
    private val repository: ExtensionStoreRepository,
) {
    suspend fun get(): List<ExtensionStore> = repository.getAll()

    fun subscribe(): Flow<List<ExtensionStore>> = repository.getAllAsFlow()
}
