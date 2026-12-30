package eu.kanade.tachiyomi.ui.source

import android.view.View
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import eu.davidea.flexibleadapter.FlexibleAdapter
import eu.davidea.flexibleadapter.items.AbstractFlexibleItem
import eu.davidea.flexibleadapter.items.IFlexible
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.databinding.BrowseActionsItemBinding
import eu.kanade.tachiyomi.ui.base.holder.BaseFlexibleViewHolder

/** Action header for installed sources, separate from the global manga search. */
internal class BrowseActionsItem(
    private val controller: BrowseController,
    private val query: String,
    private val loaded: Boolean,
    private val visibleCount: Int,
    private val totalCount: Int,
    private val hasOnline: Boolean,
) : AbstractFlexibleItem<BrowseActionsItem.Holder>() {
    override fun getLayoutRes() = R.layout.browse_actions_item

    override fun isSwipeable() = false
    override fun isDraggable() = false
    override fun isSelectable() = false

    override fun createViewHolder(
        view: View,
        adapter: FlexibleAdapter<IFlexible<RecyclerView.ViewHolder>>,
    ) = Holder(view, adapter)

    override fun bindViewHolder(
        adapter: FlexibleAdapter<IFlexible<RecyclerView.ViewHolder>>,
        holder: Holder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        val b = holder.binding
        val context = b.root.context
        b.summary.text = when {
            !loaded -> context.getString(R.string.paper_ink_sources_loading)
            query.isNotBlank() && visibleCount == 0 -> context.getString(R.string.paper_ink_sources_no_matches, query)
            query.isNotBlank() -> context.getString(R.string.paper_ink_sources_filtered, visibleCount, totalCount, query)
            totalCount == 0 -> context.getString(R.string.paper_ink_sources_empty)
            !hasOnline -> context.getString(R.string.paper_ink_sources_local_only)
            else -> context.resources.getQuantityString(R.plurals.paper_ink_sources_count, totalCount, totalCount)
        }
        b.clearFilter.isVisible = query.isNotBlank()
        b.findSource.setOnClickListener { controller.showInstalledSourceFilter() }
        b.clearFilter.setOnClickListener { controller.clearInstalledSourceFilter() }
        b.sourceHealth.setOnClickListener { controller.openSourceHealth() }
        b.extensions.setOnClickListener { controller.showSheet() }
    }

    override fun equals(other: Any?) = other is BrowseActionsItem &&
        query == other.query && loaded == other.loaded && visibleCount == other.visibleCount &&
        totalCount == other.totalCount && hasOnline == other.hasOnline

    override fun hashCode() = listOf(query, loaded, visibleCount, totalCount, hasOnline).hashCode()

    class Holder(
        view: View,
        adapter: FlexibleAdapter<IFlexible<RecyclerView.ViewHolder>>,
    ) : BaseFlexibleViewHolder(view, adapter, true) {
        val binding = BrowseActionsItemBinding.bind(view)
    }
}
