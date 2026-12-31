package talq.app.nav

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import talq.app.AppContainer

/** The view models of each account's screens. Kept by the activity's own store, so a turned phone keeps them. */
class AccountModels : ViewModel() {
    private val stores = HashMap<String, ViewModelStore>()

    fun of(slot: String): ViewModelStore = stores.getOrPut(slot) { ViewModelStore() }

    fun drop(slot: String) {
        stores.remove(slot)?.clear()
    }

    override fun onCleared() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }
}

/**
 * The screens of the account in [slot]. Another account starts on its own list and with view models of its own: those of the
 * one before go with its screens, or they would live on, with its closed session, until the app is closed.
 */
@Composable
internal fun AccountScreens(container: AppContainer, slot: String, content: @Composable () -> Unit) {
    val activity = checkNotNull(LocalViewModelStoreOwner.current)
    val models: AccountModels = viewModel(key = "account-models")
    key(slot) {
        val owner = remember(activity) {
            val factory = activity as HasDefaultViewModelProviderFactory
            object : ViewModelStoreOwner, HasDefaultViewModelProviderFactory by factory {
                override val viewModelStore = models.of(slot)
            }
        }
        DisposableEffect(Unit) {
            onDispose { if (container.slot.value != slot) models.drop(slot) }
        }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { content() }
    }
}
