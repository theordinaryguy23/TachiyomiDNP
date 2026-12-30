package eu.kanade.tachiyomi.ui.manga.chapter

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.view.View
import androidx.core.animation.doOnEnd
import androidx.core.animation.doOnStart
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.databinding.ChaptersItemBinding
import eu.kanade.tachiyomi.ui.manga.MangaDetailsAdapter
import eu.kanade.tachiyomi.util.chapter.ChapterUtil
import eu.kanade.tachiyomi.util.chapter.ChapterUtil.Companion.preferredChapterName
import eu.kanade.tachiyomi.util.isLocal
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.getResourceColor
import eu.kanade.tachiyomi.util.view.makeContainerShape

@SuppressLint("ClickableViewAccessibility")
class ChapterHolder(
    view: View,
    private val adapter: MangaDetailsAdapter,
) : BaseChapterHolder(view, adapter) {
    private val binding = ChaptersItemBinding.bind(view)
    private var localSource = false
    private var readingInProgress = false

    init {
        binding.chapterCard.setCardBackgroundColor(itemView.context.getResourceColor(R.attr.colorSurface))
        binding.downloadButton.downloadButton.setOnLongClickListener {
            adapter.delegate.startDownloadRange(flexibleAdapterPosition)
            true
        }
        binding.expandedDownloadTarget.setOnTouchListener { _, event ->
            binding.downloadButton.downloadButton.onTouchEvent(event)
        }
    }

    fun bind(
        item: ChapterItem,
        manga: Manga,
    ) {
        val chapter = item.chapter
        val isLocked = item.isLocked
        readingInProgress = !isLocked && !chapter.read && chapter.last_page_read > 0
        itemView.transitionName = "details chapter ${chapter.id ?: 0L} transition"
        binding.chapterTitle.text =
            chapter.preferredChapterName(itemView.context, manga, adapter.preferences)

        binding.downloadButton.downloadButton.isVisible = !manga.isLocal() && !isLocked
        localSource = manga.isLocal()

        ChapterUtil.setTextViewForChapter(binding.chapterTitle, item, hideStatus = isLocked)
        // Read/unread is conveyed by text, not low-contrast disabled coloring.
        binding.chapterTitle.setTextColor(itemView.context.getResourceColor(R.attr.colorOnSurface))
        if (isLocked) {
            binding.chapterTitle.setCompoundDrawablesRelative(null, null, null, null)
            binding.chapterTitle.translationX = 0f
        }

        val statuses = ChapterPresentation.labels(
            read = chapter.read,
            started = chapter.last_page_read > 0,
            bookmarked = chapter.bookmark,
            downloaded = item.status == Download.State.DOWNLOADED,
            locked = isLocked,
        ).map { itemView.context.getString(it.stringRes) }.toMutableList()

        ChapterUtil.relativeDate(chapter)?.let { statuses.add(it) }

        val showPagesLeft = !chapter.read && chapter.last_page_read > 0 && !isLocked

        if (showPagesLeft && chapter.pages_left > 0) {
            statuses.add(
                itemView.resources.getQuantityString(
                    R.plurals.pages_left,
                    chapter.pages_left,
                    chapter.pages_left,
                ),
            )
        } else if (showPagesLeft) {
            statuses.add(
                itemView.context.getString(
                    R.string.page_,
                    chapter.last_page_read + 1,
                ),
            )
        }

        if (chapter.scanlator?.isNotBlank() == true) {
            statuses.add(chapter.scanlator!!)
        }

        if (getFrontView().translationX == 0f) {
            binding.read.setImageResource(
                if (item.read) R.drawable.ic_eye_off_24dp else R.drawable.ic_eye_24dp,
            )
            binding.bookmark.setImageResource(
                if (item.bookmark) R.drawable.ic_bookmark_off_24dp else R.drawable.ic_bookmark_24dp,
            )
        }
        // this will color the scanlator the same bookmarks
        binding.chapterScanlator.setTextColor(itemView.context.getResourceColor(R.attr.colorOnSurfaceVariant))
        binding.chapterScanlator.text = statuses.joinToString(" • ")

        val status =
            when {
                adapter.isSelected(flexibleAdapterPosition) -> Download.State.CHECKED
                else -> item.status
            }

        notifyStatus(status, item.isLocked, item.progress)
        resetFrontView()
        if (flexibleAdapterPosition == 1) {
            if (!adapter.hasShownSwipeTut.get() && ValueAnimator.areAnimatorsEnabled()) showSlideAnimation()
        }
    }

    private fun showSlideAnimation() {
        val slide = 100f.dpToPx
        val animatorSet = AnimatorSet()
        val anim1 = slideAnimation(0f, slide)
        anim1.startDelay = 1000
        anim1.doOnStart { binding.startView.isVisible = true }
        val anim2 = slideAnimation(slide, -slide)
        anim2.duration = 600
        anim2.startDelay = 500
        anim2.addUpdateListener {
            if (binding.startView.isVisible && getFrontView().translationX <= 0) {
                binding.startView.isVisible = false
                binding.endView.isVisible = true
            }
        }
        val anim3 = slideAnimation(-slide, 0f)
        anim3.startDelay = 750
        animatorSet.playSequentially(anim1, anim2, anim3)
        animatorSet.doOnEnd { adapter.hasShownSwipeTut.set(true) }
        animatorSet.start()
    }

    private fun slideAnimation(
        from: Float,
        to: Float,
    ): ObjectAnimator =
        ObjectAnimator
            .ofFloat(getFrontView(), View.TRANSLATION_X, from, to)
            .setDuration(300)

    override fun getFrontView(): View = binding.chapterCard

    override fun getRearEndView(): View = binding.endView

    override fun getRearStartView(): View = binding.startView

    private fun resetFrontView() {
        if (getFrontView().translationX != 0f) {
            itemView.post {
                androidx.transition.TransitionManager.endTransitions(adapter.recyclerView)
                adapter.notifyItemChanged(flexibleAdapterPosition)
            }
        }
    }

    fun notifyStatus(
        status: Download.State,
        locked: Boolean,
        progress: Int,
        animated: Boolean = false,
    ) = with(binding.downloadButton.downloadButton) {
        val selected = status == Download.State.CHECKED
        val surface = context.getResourceColor(R.attr.colorSurface)
        val primary = context.getResourceColor(R.attr.colorPrimary)
        binding.chapterStateMarker.isVisible = ChapterPresentation.showReadingMarker(selected, readingInProgress, locked)
        binding.chapterCard.setCardBackgroundColor(
            if (selected && !locked) ColorUtils.blendARGB(surface, primary, 0.10f) else surface,
        )
        adapter.delegate.accentColor()?.let {
            binding.startView.setCardBackgroundColor(it)


            binding.bookmark.imageTintList =
                ColorStateList.valueOf(
                    context.getResourceColor(android.R.attr.textColorPrimaryInverse),
                )
            TextViewCompat.setCompoundDrawableTintList(
                binding.chapterTitle,
                ColorStateList.valueOf(it),
            )
            accentColor = it
        }
        if (locked) {
            isVisible = false
            return
        }
        isVisible = !localSource
        setDownloadStatus(status, progress, animated)
    }

    fun setCorners(
        top: Boolean,
        bottom: Boolean,
    ) {
        val shapeModel = binding.chapterCard.makeContainerShape(top, bottom)
        binding.chapterCard.shapeAppearanceModel = shapeModel
        binding.startView.shapeAppearanceModel = shapeModel
        binding.endView.shapeAppearanceModel = shapeModel
    }
}
