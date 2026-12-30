package eu.kanade.tachiyomi.ui.source.health

import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.databinding.SourceHealthControllerBinding
import eu.kanade.tachiyomi.databinding.SourceHealthRowBinding
import eu.kanade.tachiyomi.network.SourceHealthLedger
import eu.kanade.tachiyomi.network.SourceHealthSession
import eu.kanade.tachiyomi.network.SourceSearchFailure
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.source.SourceManager
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.base.controller.BaseController
import eu.kanade.tachiyomi.ui.source.SourceListFilter
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.LocaleHelper
import eu.kanade.tachiyomi.util.view.copyToClipboard
import eu.kanade.tachiyomi.util.view.scrollViewWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Date
import java.util.Locale

/** Opens without any network requests. Every catalogue check or WebView visit is user-initiated. */
class SourceHealthController : BaseController<SourceHealthControllerBinding>() {
    private val sourceManager: SourceManager = Injekt.get()
    private val preferences: PreferencesHelper = Injekt.get()
    private val ledger = SourceHealthSession.ledger
    private val checking = MutableStateFlow<Long?>(null)
    private val query = MutableStateFlow("")

    override fun getTitle() = resources?.getString(R.string.source_health_title)
    override fun createBinding(inflater: LayoutInflater) = SourceHealthControllerBinding.inflate(inflater)

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        val adapter = HealthAdapter(::showActions)
        binding.recycler.layoutManager = LinearLayoutManager(view.context)
        binding.recycler.adapter = adapter
        scrollViewWith(binding.recycler, padBottom = true)
        binding.searchInput.setText(query.value)
        binding.searchInput.doAfterTextChanged { query.value = it?.toString().orEmpty() }

        binding.copyDiagnostics.setOnClickListener {
            if (!preferences.incognitoMode().get()) {
                val ids = sourceManager.getCatalogueSources()
                    .filterNot { it is LocalSource }
                    .map { it.id }.toSet()
                copyToClipboard(ledger.redactedSummary(ids), view.context.getString(R.string.source_health_diagnostics), true)
            }
        }
        binding.clearDiagnostics.setOnClickListener {
            if (checking.value == null) ledger.clear()
        }

        viewScope.launch {
            combine(
                sourceManager.catalogueSources,
                ledger.observations,
                preferences.incognitoMode().asFlow(),
                checking,
                query,
            ) { sources, observations, incognito, checkingId, filter ->
                val rows = if (incognito) {
                    emptyList()
                } else {
                    sources.filterNot { it is LocalSource }
                        .map { Row(it, observations[it.id], checkingId == it.id, checkingId == null) }
                        .sortedWith(compareBy<Row>(
                            { if (it.observation?.failure != null) 0 else if (it.observation == null) 1 else 2 },
                            { it.source.name.lowercase(Locale.ROOT) },
                            { it.source.lang },
                        ))
                }
                val filtered = rows.filter {
                    val language = LocaleHelper.getSourceDisplayName(it.source.lang, view.context)
                    SourceListFilter.matches(filter, it.source.name, "${it.source.lang} $language")
                }
                HealthScreen(filtered, incognito, checkingId, rows.size, rows.count { it.observation != null }, filter)
            }.collect { state ->
                adapter.submitList(state.rows)
                binding.searchBox.isVisible = !state.incognito
                binding.healthSummary.isVisible = !state.incognito
                if (state.incognito && query.value.isNotEmpty()) binding.searchInput.setText("")
                binding.healthSummary.text = view.context.getString(
                    R.string.paper_ink_health_summary, state.checked, state.total,
                )
                binding.copyDiagnostics.isEnabled = !state.incognito
                binding.clearDiagnostics.isEnabled = !state.incognito && state.checkingId == null
                binding.empty.isVisible = state.rows.isEmpty()
                binding.empty.setText(
                    when {
                        state.incognito -> R.string.source_health_incognito
                        state.filter.isNotBlank() && state.total > 0 -> R.string.paper_ink_health_no_matches
                        else -> R.string.source_health_no_sources
                    },
                )
            }
        }
    }

    private fun showActions(row: Row) {
        val context = view?.context ?: return
        if (preferences.incognitoMode().get() || checking.value != null) return
        // Resolve again; extension installations may have changed since the row was rendered.
        val source = sourceManager.get(row.source.id) as? CatalogueSource ?: return
        val observed = ledger.observations.value[source.id]
        val message = context.getString(statusResource(observed)) + "\n\n" +
            context.getString(R.string.source_health_check_explanation)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(source.name)
            .setMessage(message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.source_health_check_now) { _, _ -> checkSource(source.id) }

        if (source is HttpSource &&
            (observed?.failure == SourceSearchFailure.VERIFICATION_REQUIRED || observed?.failure == SourceSearchFailure.AUTH_REQUIRED)
        ) {
            dialog.setNeutralButton(R.string.open_in_webview) { _, _ ->
                if (!preferences.incognitoMode().get() && checking.value == null) {
                    // The existing visible browser handles authentication/verification. No auto retry.
                    startActivity(WebViewActivity.newIntent(context, source.baseUrl, source.id, source.name))
                }
            }
        }
        dialog.show()
    }

    private fun checkSource(sourceId: Long) {
        if (checking.value != null || preferences.incognitoMode().get()) return
        val source = sourceManager.get(sourceId) as? CatalogueSource ?: return
        checking.value = sourceId
        viewScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    SourceHealthSession.checkCatalogue(source) { !preferences.incognitoMode().get() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The ledger contains a stable category, never an extension's raw exception.
            } finally {
                checking.value = null
            }
        }
    }

    private data class HealthScreen(
        val rows: List<Row>,
        val incognito: Boolean,
        val checkingId: Long?,
        val total: Int,
        val checked: Int,
        val filter: String,
    )

    private data class Row(
        val source: CatalogueSource,
        val observation: SourceHealthLedger.Observation?,
        val checking: Boolean,
        val enabled: Boolean,
    )

    private class HealthAdapter(private val click: (Row) -> Unit) :
        ListAdapter<Row, HealthAdapter.Holder>(object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row) = oldItem.source.id == newItem.source.id
            override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem == newItem
        }) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(SourceHealthRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = getItem(position)
            val b = holder.binding
            val context = b.root.context
            b.name.text = if (row.source.lang.isBlank()) row.source.name else "${row.source.name} (${row.source.lang})"
            b.status.setText(if (row.checking) R.string.source_health_checking else statusResource(row.observation))
            b.checkedAt.isVisible = row.observation != null
            b.checkedAt.text = row.observation?.let {
                val date = Date(it.checkedAtMillis)
                context.getString(
                    R.string.source_health_checked_at,
                    DateFormat.getDateFormat(context).format(date),
                    DateFormat.getTimeFormat(context).format(date),
                )
            }.orEmpty()
            b.root.isEnabled = row.enabled
            b.root.setOnClickListener { if (row.enabled) click(row) }
            b.healthAction.isEnabled = row.enabled
            b.healthAction.contentDescription = context.getString(R.string.paper_ink_health_options_for, row.source.name)
            b.healthAction.setOnClickListener { if (row.enabled) click(row) }
        }

        class Holder(val binding: SourceHealthRowBinding) : RecyclerView.ViewHolder(binding.root)
    }

    companion object {
        private fun statusResource(observation: SourceHealthLedger.Observation?): Int =
            if (observation == null) {
                R.string.source_health_not_checked
            } else {
                when (observation.failure) {
                    null -> R.string.source_health_healthy
                    SourceSearchFailure.VERIFICATION_REQUIRED -> R.string.source_health_verification
                    SourceSearchFailure.RATE_LIMITED -> R.string.source_health_rate_limited
                    SourceSearchFailure.AUTH_REQUIRED -> R.string.source_health_auth
                    SourceSearchFailure.BLOCKED -> R.string.source_health_blocked
                    SourceSearchFailure.CONNECTION -> R.string.source_health_connection
                    SourceSearchFailure.UNAVAILABLE -> R.string.source_health_unavailable
                    SourceSearchFailure.EXTENSION_INCOMPATIBLE -> R.string.source_health_extension_incompatible
                    SourceSearchFailure.UNKNOWN -> R.string.source_health_unknown
                }
            }
    }
}
