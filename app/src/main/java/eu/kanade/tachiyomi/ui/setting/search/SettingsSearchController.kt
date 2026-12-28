package eu.kanade.tachiyomi.ui.setting.search

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import androidx.appcompat.widget.SearchView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.databinding.SettingsSearchControllerBinding
import eu.kanade.tachiyomi.ui.base.controller.BaseController
import eu.kanade.tachiyomi.ui.main.SearchControllerInterface
import eu.kanade.tachiyomi.ui.setting.SettingsController
import eu.kanade.tachiyomi.util.view.activityBinding
import eu.kanade.tachiyomi.util.view.liftAppbarWith
import eu.kanade.tachiyomi.util.view.withFadeTransaction
import eu.kanade.tachiyomi.widget.EmptyView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber

/** Settings search with distinct indexing, prompt, results, empty and recoverable error states. */
class SettingsSearchController :
    BaseController<SettingsSearchControllerBinding>(),
    SearchControllerInterface,
    SettingsSearchAdapter.OnTitleClickListener {
    private var adapter: SettingsSearchAdapter? = null
    private var searchView: SearchView? = null
    private var indexJob: Job? = null
    private val state = SettingsSearchState<SettingsSearchHelper.SettingsSearchResult> { item, query ->
        item.matches(query)
    }

    init {
        setHasOptionsMenu(true)
    }

    override fun createBinding(inflater: LayoutInflater) = SettingsSearchControllerBinding.inflate(inflater)

    override fun getTitle(): String = state.query

    override fun onCreateOptionsMenu(
        menu: Menu,
        inflater: MenuInflater,
    ) {
        inflater.inflate(R.menu.settings_main, menu)

        val searchItem = activityBinding?.searchToolbar?.searchItem
        searchView = activityBinding?.searchToolbar?.searchView
        activityBinding?.searchToolbar?.setQueryHint(applicationContext?.getString(R.string.search_settings), false)

        // Expanding an action view can clear its text. Preserve our query before listening.
        searchView?.setOnQueryTextListener(null)
        searchItem?.expandActionView()
        searchView?.setQuery(state.query, false)
        searchView?.setOnQueryTextListener(
            object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String?): Boolean {
                    state.updateQuery(query)
                    render()
                    return false
                }

                override fun onQueryTextChange(newText: String?): Boolean {
                    state.updateQuery(newText)
                    render()
                    return true
                }
            },
        )
        render()
    }

    override fun onActionViewCollapse(item: MenuItem?) {
        router.popCurrentController()
    }

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        adapter = SettingsSearchAdapter(this)
        liftAppbarWith(binding.recycler, true)
        binding.recycler.layoutManager = LinearLayoutManager(view.context)
        binding.recycler.adapter = adapter
        loadIndex(view.context)
    }

    override fun onDestroyView(view: View) {
        indexJob?.cancel()
        indexJob = null
        searchView = null
        binding.recycler.adapter = null
        adapter = null
        super.onDestroyView(view)
    }

    override fun onSaveViewState(view: View, outState: Bundle) {
        super.onSaveViewState(view, outState)
        outState.putString(KEY_QUERY, state.query)
    }

    override fun onRestoreViewState(view: View, savedViewState: Bundle) {
        super.onRestoreViewState(view, savedViewState)
        if (savedViewState.containsKey(KEY_QUERY)) {
            state.updateQuery(savedViewState.getString(KEY_QUERY))
        }
        render()
    }

    private fun loadIndex(context: Context) {
        indexJob?.cancel()
        state.startLoading()
        render()
        indexJob = viewScope.launch {
            try {
                state.finishLoading(SettingsSearchHelper.loadPreferenceSearchResults(context))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Could not index settings for search")
                state.failLoading()
            }
            render()
        }
    }

    private fun render() {
        val adapter = adapter ?: return
        val snapshot = state.snapshot()
        binding.progress.isVisible = snapshot.status == SettingsSearchState.Status.LOADING
        binding.recycler.isVisible = snapshot.status == SettingsSearchState.Status.RESULTS
        // Passing the normalized query to each row also refreshes the highlighted text.
        adapter.updateDataSet(snapshot.results.map { SettingsSearchItem(it, snapshot.normalizedQuery) }, false)
        when (snapshot.status) {
            SettingsSearchState.Status.LOADING,
            SettingsSearchState.Status.RESULTS,
            -> binding.emptyView.hide()
            SettingsSearchState.Status.PROMPT -> binding.emptyView.show(R.drawable.ic_search_24dp, R.string.setting_search_prompt)
            SettingsSearchState.Status.EMPTY -> binding.emptyView.show(R.drawable.ic_search_off_24dp, R.string.no_results_found)
            SettingsSearchState.Status.ERROR ->
                binding.emptyView.show(
                    R.drawable.ic_info_outline_24dp,
                    R.string.setting_search_load_error,
                    listOf(EmptyView.Action(R.string.retry) { loadIndex(binding.root.context) }),
                )
        }
    }

    override fun onTitleClick(ctrl: SettingsController) {
        router.pushController(ctrl.withFadeTransaction())
    }

    private companion object {
        const val KEY_QUERY = "settings_search_query"
    }
}
