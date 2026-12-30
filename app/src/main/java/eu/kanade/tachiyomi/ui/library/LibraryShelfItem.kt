package eu.kanade.tachiyomi.ui.library

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import coil.dispose
import eu.davidea.flexibleadapter.FlexibleAdapter
import eu.davidea.flexibleadapter.items.AbstractFlexibleItem
import eu.davidea.flexibleadapter.items.IFlexible
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.image.coil.loadManga
import eu.kanade.tachiyomi.databinding.PaperInkLibraryShelfBinding
import eu.kanade.tachiyomi.ui.base.holder.BaseFlexibleViewHolder

internal data class LibraryShelfPresentation(
    val selected: LibraryShelf,
    val empty: Boolean,
    val resumeRevision: Long?,
)

/** Full-width content header; independent of category headers and selection/drag operations. */
internal class LibraryShelfItem : AbstractFlexibleItem<LibraryShelfItem.Holder>() {
    var selected = LibraryShelf.ALL
    var resume: LibraryResumeEntry? = null
        set(value) {
            field = value
            resumeRevision++
        }
    private var resumeRevision = 0L
    var showResume = true
    var empty = false

    fun presentation(): LibraryShelfPresentation =
        LibraryShelfPresentation(
            selected,
            empty && selected != LibraryShelf.ALL,
            resumeRevision.takeIf { showResume && resume != null },
        )

    override fun getLayoutRes(): Int = R.layout.paper_ink_library_shelf

    override fun createViewHolder(
        view: View,
        adapter: FlexibleAdapter<IFlexible<RecyclerView.ViewHolder>>,
    ): Holder = Holder(view, adapter)

    override fun bindViewHolder(
        adapter: FlexibleAdapter<IFlexible<RecyclerView.ViewHolder>>,
        holder: Holder,
        position: Int,
        payloads: MutableList<Any>,
    ) {
        val state = presentation()
        holder.bind(state, resume.takeIf { state.resumeRevision != null })
        (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan = true
    }

    override fun isSelectable() = false
    override fun isDraggable() = false
    override fun isSwipeable() = false
    override fun equals(other: Any?) = this === other
    override fun hashCode() = -101

    class Holder(view: View, private val libraryAdapter: FlexibleAdapter<IFlexible<RecyclerView.ViewHolder>>) :
        BaseFlexibleViewHolder(view, libraryAdapter, true) {
        private val binding = PaperInkLibraryShelfBinding.bind(view)
        private var boundResumeRevision: Long? = null
        private val controller get() = (libraryAdapter as? LibraryCategoryAdapter)?.controller
        private val choices = mapOf(
            LibraryShelf.ALL to binding.shelfAll,
            LibraryShelf.READING to binding.shelfReading,
            LibraryShelf.UNREAD to binding.shelfUnread,
            LibraryShelf.DOWNLOADED to binding.shelfDownloaded,
            LibraryShelf.COMPLETED to binding.shelfCompleted,
        )

        init {
            ViewCompat.setAccessibilityHeading(binding.resumeHeading, true)
            choices.forEach { (shelf, chip) ->
                chip.setOnClickListener {
                    binding.shelfGroup.check(chip.id)
                    controller?.selectShelf(shelf)
                }
            }
        }

        fun bind(state: LibraryShelfPresentation, entry: LibraryResumeEntry?) {
            binding.shelfEmpty.isVisible = state.empty
            choices[state.selected]?.let { chip ->
                binding.shelfGroup.check(chip.id)
                binding.shelfScroll.doOnLayout { scroll ->
                    if (binding.shelfGroup.checkedChipId != chip.id) return@doOnLayout
                    val target = LibraryShelfViewport.offsetFor(
                        current = scroll.scrollX,
                        viewportWidth = scroll.width,
                        contentWidth = binding.shelfGroup.width,
                        selectedLeft = chip.left,
                        selectedRight = chip.right,
                        rtl = scroll.layoutDirection == View.LAYOUT_DIRECTION_RTL,
                    )
                    if (target != scroll.scrollX) scroll.scrollTo(target, 0)
                }
            }
            binding.resumeCard.isVisible = entry != null
            // Filter/category/header rebinds do not change the image or resume metadata.
            if (boundResumeRevision == state.resumeRevision) return
            boundResumeRevision = state.resumeRevision
            binding.resumeCover.dispose()
            binding.resumeCover.setImageDrawable(null)
            binding.resumeButton.setOnClickListener(null)
            if (entry == null) return
            val context = itemView.context
            binding.resumeCover.loadManga(entry.manga)
            binding.resumeTitle.text = entry.manga.title
            binding.resumeChapter.text = entry.chapter.name
            val position = LibraryResumeProgress.from(entry.chapter.last_page_read, entry.chapter.pages_left)
            binding.resumeProgress.isVisible = position != null
            if (position != null) {
                binding.resumeProgress.max = position.totalPages
                binding.resumeProgress.progress = position.page
                binding.resumePage.text = context.getString(
                    R.string.paper_ink_resume_page_total, position.page, position.totalPages,
                )
            } else {
                binding.resumePage.text = context.getString(
                    R.string.paper_ink_resume_page,
                    entry.chapter.last_page_read.coerceIn(0, Int.MAX_VALUE - 1) + 1,
                )
            }
            binding.resumeButton.contentDescription = context.getString(
                R.string.paper_ink_resume_description,
                entry.manga.title,
                entry.chapter.name,
            )
            binding.resumeButton.setOnClickListener { controller?.resumeFromShelf(entry) }
        }
    }
}
