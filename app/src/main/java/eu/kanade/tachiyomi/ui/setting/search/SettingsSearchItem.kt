package eu.kanade.tachiyomi.ui.setting.search

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import eu.davidea.flexibleadapter.FlexibleAdapter
import eu.davidea.flexibleadapter.items.AbstractFlexibleItem
import eu.davidea.flexibleadapter.items.IFlexible
import eu.kanade.tachiyomi.R

/**
 * Item that contains search result information.
 *
 * Each row carries its matching preference and active highlight query.
 */
class SettingsSearchItem(
    val settingsSearchResult: SettingsSearchHelper.SettingsSearchResult,
    val searchResult: String,
) : AbstractFlexibleItem<SettingsSearchHolder>() {
    override fun getLayoutRes(): Int = R.layout.settings_search_controller_card

    /**
     * Create view holder (see [SettingsSearchAdapter].
     *
     * @return holder of view.
     */
    override fun createViewHolder(
        view: View,
        adapter: FlexibleAdapter<IFlexible<RecyclerView.ViewHolder>>,
    ): SettingsSearchHolder = SettingsSearchHolder(view, adapter as SettingsSearchAdapter)

    override fun bindViewHolder(
        adapter: FlexibleAdapter<IFlexible<RecyclerView.ViewHolder>>,
        holder: SettingsSearchHolder,
        position: Int,
        payloads: List<Any?>?,
    ) {
        holder.bind(this)
    }

    override fun equals(other: Any?): Boolean {
        if (other is SettingsSearchItem) {
            return settingsSearchResult == other.settingsSearchResult && searchResult == other.searchResult
        }
        return false
    }

    override fun hashCode(): Int = 31 * settingsSearchResult.hashCode() + searchResult.hashCode()
}
