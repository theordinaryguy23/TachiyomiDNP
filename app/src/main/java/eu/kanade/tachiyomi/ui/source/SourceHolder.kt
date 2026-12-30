package eu.kanade.tachiyomi.ui.source

import android.content.res.ColorStateList
import android.view.View
import androidx.core.view.isVisible
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.databinding.SourceItemBinding
import eu.kanade.tachiyomi.source.LocalSource
import eu.kanade.tachiyomi.source.icon
import eu.kanade.tachiyomi.ui.base.holder.BaseFlexibleViewHolder
import eu.kanade.tachiyomi.util.system.getResourceColor
import eu.kanade.tachiyomi.util.view.compatToolTipText
import eu.kanade.tachiyomi.util.view.makeContainerShape

class SourceHolder(
    view: View,
    val adapter: SourceAdapter,
) : BaseFlexibleViewHolder(view, adapter) {
    val binding = SourceItemBinding.bind(view)

    init {
        binding.sourceCard.setCardBackgroundColor(itemView.context.getResourceColor(R.attr.colorSurface))
        binding.sourcePin.setOnClickListener {
            adapter.sourceListener.onPinClick(flexibleAdapterPosition)
        }
        binding.sourceLatest.setOnClickListener {
            adapter.sourceListener.onLatestClick(flexibleAdapterPosition)
        }
    }

    fun bind(item: SourceItem) {
        try {
            val source = item.source

            val underPinnedSection = item.header?.code?.equals(SourcePresenter.PINNED_KEY) ?: false
            val underLastUsedSection = item.header?.code?.equals(SourcePresenter.LAST_USED_KEY) ?: false
            val isPinned = item.isPinned ?: underPinnedSection
            val showLanguage = try {
                source.includeLangInName(adapter.enabledLanguages, adapter.extensionManager)
            } catch (e: Throwable) {
                true
            }
            val sourceName = try {
                if (showLanguage && (underPinnedSection || underLastUsedSection)) source.toString() else source.name
            } catch (e: Throwable) {
                item.source.id.toString()
            }
            binding.title.text = sourceName

            binding.sourcePin.apply {
                iconTint =
                    ColorStateList.valueOf(
                        context.getResourceColor(
                            if (isPinned) {
                                R.attr.colorSecondary
                            } else {
                                android.R.attr.textColorSecondary
                            },
                        ),
                    )
                compatToolTipText = context.getString(if (isPinned) R.string.unpin else R.string.pin)
                contentDescription = context.getString(
                    if (isPinned) R.string.paper_ink_unpin_source else R.string.paper_ink_pin_source,
                    sourceName,
                )
                setIconResource(
                    if (isPinned) {
                        R.drawable.ic_pin_24dp
                    } else {
                        R.drawable.ic_pin_outline_24dp
                    },
                )
            }

            itemView.post {
                try {
                    val icon = source.icon()
                    when {
                        icon != null -> binding.sourceImage.setImageDrawable(icon)
                        item.source.id == LocalSource.ID -> binding.sourceImage.setImageResource(R.mipmap.ic_local_source)
                    }
                } catch (e: Throwable) {
                    // Ignore icon load error
                }
            }

            binding.sourceLatest.contentDescription = itemView.context.getString(R.string.paper_ink_latest_from, sourceName)
            binding.sourceLatest.isVisible = try { source.supportsLatest } catch (e: Throwable) { false }
        } catch (e: Throwable) {
            timber.log.Timber.e(e, "Error binding SourceHolder")
        }
    }


    override fun getFrontView(): View = binding.sourceCard

    override fun getRearStartView(): View = binding.startView

    override fun getRearEndView(): View = binding.endView

    fun setCorners(
        top: Boolean,
        bottom: Boolean,
    ) {
        val shapeModel = binding.sourceCard.makeContainerShape(top, bottom)
        binding.sourceCard.shapeAppearanceModel = shapeModel
        binding.startView.shapeAppearanceModel = shapeModel
        binding.endView.shapeAppearanceModel = shapeModel
    }
}
