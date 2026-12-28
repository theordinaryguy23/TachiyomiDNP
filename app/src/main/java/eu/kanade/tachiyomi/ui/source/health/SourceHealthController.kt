package eu.kanade.tachiyomi.ui.source.health

import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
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
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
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

    override fun getTitle() = resources?.getString(R.string.source_health_title)
    override fun createBinding(inflater: LayoutInflater) = SourceHealthControllerBinding.inflate(inflater)

    override fun onViewCreated(view: View) {
        super.onViewCreated(view)
        val adapter = HealthAdapter(::showActions)
        binding.recycler.layoutManager = LinearLayoutManager(view.context)
        binding.recycler.adapter = adapter
        scrollViewWith(binding.recycler, padBottom = true)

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
            ) { sources, observations, incognito, checkingId ->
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
                Triple(rows, incognito, checkingId)
            }.collect { (rows, incognito, checkingId) ->
                adapter.submitList(rows)
                binding.copyDiagnostics.isEnabled = !incognito
                binding.clearDiagnostics.isEnabled = !incognito && checkingId == null
                binding.empty.isVisible = rows.isEmpty()
                binding.empty.setText(if (incognito) R.string.source_health_incognito else R.string.source_health_no_sources)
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
                    SourceHealthSession.observe(source.id, { !preferences.incognitoMode().get() }) {
                        source.getPopularManga(1)
                    }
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
                    SourceSearchFailure.UNKNOWN -> R.string.source_health_unknown
                }
            }
    }
}
