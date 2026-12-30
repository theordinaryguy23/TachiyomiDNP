package eu.kanade.tachiyomi.ui.source.globalsearch

import android.annotation.SuppressLint
import android.view.View
import androidx.core.view.isVisible
import com.google.android.material.carousel.CarouselLayoutManager
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.network.SourceSearchFailure
import eu.kanade.tachiyomi.databinding.SourceGlobalSearchControllerCardBinding
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.base.holder.BaseFlexibleViewHolder
import eu.kanade.tachiyomi.ui.migration.SearchController
import eu.kanade.tachiyomi.util.system.LocaleHelper

/**
 * Holder that binds the [GlobalSearchItem] containing catalogue cards.
 *
 * @param view view of [GlobalSearchItem]
 * @param adapter instance of [GlobalSearchAdapter]
 */
class GlobalSearchHolder(
    view: View,
    val adapter: GlobalSearchAdapter,
) : BaseFlexibleViewHolder(view, adapter) {
    /**
     * Adapter containing manga from search results.
     */
    private val mangaAdapter = GlobalSearchCardAdapter(adapter.controller)

    private var lastBoundResults: List<GlobalSearchMangaItem>? = null

    private val binding = SourceGlobalSearchControllerCardBinding.bind(view)

    init {
        // Set layout horizontal.
        binding.recycler.layoutManager =
            CarouselLayoutManager()
        binding.recycler.adapter = mangaAdapter
        binding.titleMoreIcon.isVisible = adapter.controller !is SearchController && adapter.controller.extensionFilter == null
        if (binding.titleMoreIcon.isVisible) {
            binding.titleWrapper.setOnClickListener {
                adapter.titleClickListener.onTitleClick(bindingAdapterPosition)
            }
        }
    }

    /**
     * Show the loading of source search result.
     *
     * @param item item of card.
     */
    fun bind(item: GlobalSearchItem) {
        val source = item.source
        val results = item.results

        val titlePrefix = if (item.highlighted) "▶" else ""
        val langSuffix = if (source.lang.isNotEmpty()) " (${source.lang})" else ""

        // Set Title with country code if available.
        binding.title.text = titlePrefix + source.name + langSuffix
        binding.subtitle.isVisible = source !is LocalSource
        binding.subtitle.text = LocaleHelper.getDisplayName(source.lang)

        // Reset recycled cards, including actions, before binding another source.
        binding.noResults.setText(R.string.no_results_found)
        binding.retrySource.isVisible = false
        binding.retrySource.setOnClickListener(null)
        binding.verifySource.isVisible = false
        binding.verifySource.setOnClickListener(null)

        when {
            item.error != null -> {
                binding.progress.isVisible = false
                binding.noResultsContainer.isVisible = true
                binding.sourceCard.isVisible = false
                val message = when (item.error) {
                    SourceSearchFailure.VERIFICATION_REQUIRED -> R.string.cloudflare_search_verification_required
                    SourceSearchFailure.RATE_LIMITED -> R.string.rate_limit_exceeded
                    SourceSearchFailure.AUTH_REQUIRED -> R.string.source_search_auth_required
                    SourceSearchFailure.BLOCKED -> R.string.source_search_blocked
                    SourceSearchFailure.CONNECTION -> R.string.source_search_connection
                    SourceSearchFailure.UNAVAILABLE -> R.string.source_search_unavailable
                    SourceSearchFailure.EXTENSION_INCOMPATIBLE -> R.string.source_health_extension_incompatible
                    else -> R.string.source_search_failed
                }
                binding.noResults.setText(message)
                binding.retrySource.isVisible = true
                binding.retrySource.setOnClickListener { adapter.controller.retrySource(source.id) }
                if (item.error == SourceSearchFailure.VERIFICATION_REQUIRED && source is HttpSource) {
                    binding.verifySource.isVisible = true
                    binding.verifySource.setOnClickListener { adapter.controller.openSourceWebView(source) }
                }
            }
            results == null -> {
                binding.progress.isVisible = true
                showHolder()
            }
            results.isEmpty() -> {
                binding.progress.isVisible = false
                binding.noResultsContainer.isVisible = true
                binding.sourceCard.isVisible = false
            }
            else -> {
                binding.progress.isVisible = false
                showHolder()
            }
        }
        if (results !== lastBoundResults) {
            mangaAdapter.updateDataSet(results)
            lastBoundResults = results
        }
    }

    fun updateManga(position: Int) = mangaAdapter.notifyItemChanged(position)

    @SuppressLint("NotifyDataSetChanged")
    fun updateAll() = mangaAdapter.notifyDataSetChanged()

    /**
     * Called from the presenter when a manga is initialized.
     *
     * @param manga the initialized manga.
     */
    fun setImage(manga: Manga) {
        getHolder(manga)?.setImage(manga)
    }

    /**
     * Returns the view holder for the given manga.
     *
     * @param manga the manga to find.
     * @return the holder of the manga or null if it's not bound.
     */
    private fun getHolder(manga: Manga): GlobalSearchMangaHolder? {
        mangaAdapter.allBoundViewHolders.forEach { holder ->
            val item = mangaAdapter.getItem(holder.flexibleAdapterPosition)
            if (item != null && item.manga.id!! == manga.id!!) {
                return holder as GlobalSearchMangaHolder
            }
        }

        return null
    }

    private fun showHolder() {
        binding.sourceCard.isVisible = true
        binding.noResultsContainer.isVisible = false
    }
}
