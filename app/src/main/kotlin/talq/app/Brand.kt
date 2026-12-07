package talq.app

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** The product name shown by Android and in the app. */
fun appDisplayName(context: Context): String = context.getString(R.string.app_name)

/** The organisation's fixed server, or null when the person types one. */
val AppContainer.fixedServer: String?
    get() = organisation.state.value?.server

/** The organisation's ERP address, or null when the person types one. */
val AppContainer.fixedErp: String?
    get() = organisation.state.value?.erp

/** The product name inside a composable. */
@Composable
fun appName(): String = stringResource(R.string.app_name)
