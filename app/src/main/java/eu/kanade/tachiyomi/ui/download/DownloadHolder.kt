package eu.kanade.tachiyomi.ui.download

import android.os.Build
import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.recyclerview.widget.ItemTouchHelper
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.download.model.DownloadFailure
import eu.kanade.tachiyomi.data.download.model.DownloadPresentation
import eu.kanade.tachiyomi.databinding.DownloadItemBinding
import eu.kanade.tachiyomi.ui.base.holder.BaseFlexibleViewHolder
import eu.kanade.tachiyomi.util.chapter.ChapterUtil.Companion.preferredChapterName
import eu.kanade.tachiyomi.util.system.getResourceColor
import eu.kanade.tachiyomi.util.view.setVectorCompat

/**
 * Class used to hold the data of a download.
 * All the elements from the layout file "download_item" are available in this class.
 *
 * @param view the inflated view for this holder.
 * @constructor creates a new download holder.
 */
class DownloadHolder(
    private val view: View,
    val adapter: DownloadAdapter,
) : BaseFlexibleViewHolder(view, adapter) {
    private val binding = DownloadItemBinding.bind(view)

    init {
        setDragHandleView(binding.reorder)
        binding.downloadMenu.setOnClickListener { showPopupMenu(it) }
        // No decorative looping wave; keep actual progress and indeterminate states.
        binding.downloadProgress.setWavelength(0)
        binding.downloadProgress.waveAmplitude = 0
    }

    private lateinit var download: Download

    /**
     * Binds this holder with the given category.
     *
     * @param download The download to bind.
     */
    fun bind(download: Download) {
        this.download = download
        // Update the chapter name.
        binding.chapterTitle.text =
            download.chapter
                .preferredChapterName(itemView.context, download.manga, adapter.preferences)

        // Update the manga title
        binding.title.text = download.manga.title

        binding.downloadMenu.contentDescription =
            view.context.getString(R.string.download_row_menu_description, binding.chapterTitle.text)
        binding.downloadMenu.setVectorCompat(R.drawable.ic_more_vert_24dp, R.attr.colorOnBackground)
        refreshProgress(false)
    }

    fun isBoundTo(candidate: Download): Boolean = ::download.isInitialized && download === candidate

    /** Render domain progress without a blocking WorkManager database query. */
    fun refreshProgress(animate: Boolean = true) {
        if (!::download.isInitialized) return
        val ctx = binding.root.context
        val total = download.pages?.size ?: 0
        val ready = download.downloadedImages
        val queueRunning = adapter.downloadManager.isRunning
        val phase = DownloadPresentation.phase(
            download.status == Download.State.ERROR,
            download.status == Download.State.DOWNLOADED,
            download.status == Download.State.DOWNLOADING,
            queueRunning,
            ready,
            total,
        )
        val statusText = when (phase) {
            DownloadPresentation.Phase.QUEUED -> ctx.getString(R.string.download_status_queued)
            DownloadPresentation.Phase.PAUSED -> adapter.downloadManager.pauseReason?.let {
                ctx.getString(R.string.download_status_paused_reason, ctx.getString(it.message))
            } ?: ctx.getString(R.string.download_status_paused)
            DownloadPresentation.Phase.PREPARING -> ctx.getString(R.string.download_status_preparing)
            DownloadPresentation.Phase.TRANSFERRING -> ctx.getString(R.string.downloading)
            DownloadPresentation.Phase.SAVING -> ctx.getString(R.string.download_status_saving)
            DownloadPresentation.Phase.FAILED -> ctx.getString(
                R.string.download_status_failed,
                ctx.getString((download.failure ?: DownloadFailure.UNKNOWN).message),
            )
            DownloadPresentation.Phase.COMPLETE -> ctx.getString(R.string.download_complete)
        }

        if (binding.downloadStatus.text.toString() != statusText) binding.downloadStatus.text = statusText
        val statusColor = ctx.getResourceColor(
            if (phase == DownloadPresentation.Phase.FAILED) R.attr.colorError else R.attr.colorOnSurfaceVariant,
        )
        if (binding.downloadStatus.currentTextColor != statusColor) binding.downloadStatus.setTextColor(statusColor)
        val countText = if (total > 0) ctx.getString(R.string.download_validated_pages, ready, total) else ""
        if (binding.downloadProgressText.text.toString() != countText) {
            binding.downloadProgressText.text = countText
            binding.downloadProgressText.contentDescription =
                if (total > 0) ctx.getString(R.string.download_validated_pages_description, ready, total) else null
        }

        val indeterminate = phase == DownloadPresentation.Phase.PREPARING ||
            phase == DownloadPresentation.Phase.SAVING
        val progressBar = binding.downloadProgress
        if (progressBar.isIndeterminate != indeterminate) {
            val oldVisibility = progressBar.visibility
            progressBar.visibility = View.INVISIBLE
            progressBar.isIndeterminate = indeterminate
            progressBar.visibility = oldVisibility
        }
        val transferring = phase == DownloadPresentation.Phase.TRANSFERRING
        if (progressBar.max != 100) progressBar.max = 100
        if (!indeterminate) {
            val progress = download.progress
            if (progressBar.progress != progress) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    progressBar.setProgress(progress, animate && transferring)
                } else {
                    progressBar.progress = progress
                }
            }
        }
    }

    override fun onActionStateChanged(
        position: Int,
        actionState: Int,
    ) {
        super.onActionStateChanged(position, actionState)
        if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
            binding.root.isDragged = true
        }
    }

    override fun onItemReleased(position: Int) {
        super.onItemReleased(position)
        adapter.downloadItemListener.onItemReleased(position)
        binding.root.isDragged = false
        binding.root.cardElevation = 0f
    }

    private fun showPopupMenu(view: View) {
        val item = adapter.getItem(flexibleAdapterPosition) as? DownloadItem ?: return
        if (!isBoundTo(item.download)) return

        // Create a PopupMenu, giving it the clicked view for an anchor
        val popup = PopupMenu(view.context, view)

        // Inflate our menu resource into the PopupMenu's Menu
        popup.menuInflater.inflate(R.menu.download_single, popup.menu)

        popup.menu.findItem(R.id.download_retry_one).isVisible =
            item.download.status == Download.State.ERROR && adapter.downloadManager.isRunning
        popup.menu.findItem(R.id.move_to_top).isVisible = flexibleAdapterPosition != 0
        popup.menu.findItem(R.id.move_to_bottom).isVisible = flexibleAdapterPosition != adapter
            .itemCount - 1

        // Set a listener so we are notified if a menu item is clicked
        popup.setOnMenuItemClickListener { menuItem ->
            if ((adapter.getItem(flexibleAdapterPosition) as? DownloadItem)?.download !== item.download) {
                false
            } else {
                adapter.downloadItemListener.onMenuItemClick(flexibleAdapterPosition, menuItem)
                true
            }
        }

        // Finally show the PopupMenu
        popup.show()
    }

    override fun getFrontView(): View = binding.frontView

    override fun getRearStartView(): View = binding.startView

    override fun getRearEndView(): View = binding.endView
}
