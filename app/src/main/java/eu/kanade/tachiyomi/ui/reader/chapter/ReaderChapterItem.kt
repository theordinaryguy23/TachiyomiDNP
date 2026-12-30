package eu.kanade.tachiyomi.ui.reader.chapter

import android.graphics.Typeface
import android.view.View
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.isVisible
import com.mikepenz.fastadapter.FastAdapter
import com.mikepenz.fastadapter.items.AbstractItem
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.data.database.models.Manga
import eu.kanade.tachiyomi.data.preference.PreferencesHelper
import eu.kanade.tachiyomi.databinding.ReaderChapterItemBinding
import eu.kanade.tachiyomi.util.chapter.ChapterUtil
import eu.kanade.tachiyomi.ui.manga.chapter.ChapterPresentation
import eu.kanade.tachiyomi.util.system.getResourceColor
import eu.kanade.tachiyomi.util.chapter.ChapterUtil.Companion.preferredChapterName
import uy.kohesive.injekt.injectLazy

class ReaderChapterItem(
    val chapter: Chapter,
    val manga: Manga,
    val isCurrent: Boolean,
) : AbstractItem<ReaderChapterItem.ViewHolder>(),
    Chapter by chapter {
    val preferences: PreferencesHelper by injectLazy()

    /** defines the type defining this item. must be unique. preferably an id */
    override val type: Int = R.id.reader_chapter_layout

    /** defines the layout which will be used for this item in the list */
    override val layoutRes: Int = R.layout.reader_chapter_item

    override var identifier: Long = chapter.id!!

    override fun getViewHolder(v: View): ViewHolder = ViewHolder(v)

    class ViewHolder(
        view: View,
    ) : FastAdapter.ViewHolder<ReaderChapterItem>(view) {
        val binding = ReaderChapterItemBinding.bind(view)

        override fun bindView(
            item: ReaderChapterItem,
            payloads: List<Any>,
        ) {
            val manga = item.manga


            binding.chapterTitle.text =
                item.preferredChapterName(itemView.context, manga, item.preferences)

            val statuses = ChapterPresentation.labels(
                read = item.read,
                started = item.last_page_read > 0,
                bookmarked = item.bookmark,
                current = item.isCurrent,
            ).map { itemView.context.getString(it.stringRes) }.toMutableList()
            if (!item.read && item.last_page_read > 0) {
                statuses.add(itemView.context.getString(R.string.page_, item.last_page_read + 1))
            }
            ChapterUtil.relativeDate(item)?.let { statuses.add(it) }
            item.scanlator?.takeIf { it.isNotBlank() }?.let { statuses.add(item.scanlator ?: "") }

            if (item.isCurrent) {
                binding.chapterTitle.setTypeface(null, Typeface.BOLD)
            } else {
                binding.chapterTitle.setTypeface(null, Typeface.NORMAL)
            }

            binding.currentMarker.isVisible = item.isCurrent
            binding.chapterTitle.setTextColor(itemView.context.getResourceColor(R.attr.colorOnSurface))
            binding.chapterSubtitle.setTextColor(itemView.context.getResourceColor(R.attr.colorOnSurfaceVariant))

            binding.bookmarkImage.setImageResource(
                if (item.bookmark) {
                    R.drawable.ic_bookmark_24dp
                } else {
                    R.drawable.ic_bookmark_border_24dp
                },
            )

            val drawableColor = itemView.context.getResourceColor(if (item.bookmark) R.attr.colorPrimary else R.attr.colorOnSurfaceVariant)
            DrawableCompat.setTint(binding.bookmarkImage.drawable, drawableColor)
            binding.bookmarkButton.contentDescription = itemView.context.getString(
                if (item.bookmark) R.string.paper_ink_remove_bookmark else R.string.paper_ink_add_bookmark,
            )

            binding.chapterSubtitle.text = statuses.joinToString(" • ")
        }

        override fun unbindView(item: ReaderChapterItem) {
            binding.chapterTitle.text = null
            binding.chapterSubtitle.text = null
            binding.currentMarker.isVisible = false
            binding.bookmarkButton.contentDescription = null
            binding.bookmarkImage.isVisible = true
            binding.progress.isVisible = false
        }
    }
}
