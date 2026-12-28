package eu.kanade.tachiyomi.ui.setting.search

import eu.davidea.flexibleadapter.FlexibleAdapter
import eu.kanade.tachiyomi.ui.setting.SettingsController

/**
 * Search rows have no mutable view state. In particular, do not restore a holder by adapter
 * position: that position can refer to a different preference after filtering.
 */
class SettingsSearchAdapter(
    controller: SettingsSearchController,
) : FlexibleAdapter<SettingsSearchItem>(null, controller, true) {
    val titleClickListener: OnTitleClickListener = controller

    interface OnTitleClickListener {
        fun onTitleClick(ctrl: SettingsController)
    }
}
