package eu.kanade.tachiyomi.ui.source

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.getResourceColor

/** Hairline separating adjacent source rows, aligned to the title rather than the icon. */
class SourceDividerItemDecoration(context: Context) : RecyclerView.ItemDecoration() {
    private val line = Paint().apply { color = context.getResourceColor(R.attr.colorOutlineVariant) }
    private val thickness = 1.dpToPx
    private val titleInset = 68.dpToPx
    private val trailingInset = 16.dpToPx

    override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val rtl = parent.layoutDirection == View.LAYOUT_DIRECTION_RTL
        for (i in 0 until parent.childCount - 1) {
            val child = parent.getChildAt(i)
            if (parent.getChildViewHolder(child) !is SourceHolder ||
                parent.getChildViewHolder(parent.getChildAt(i + 1)) !is SourceHolder
            ) continue
            val params = child.layoutParams as RecyclerView.LayoutParams
            val top = child.bottom + params.bottomMargin + child.translationY
            val left = parent.paddingLeft + if (rtl) trailingInset else titleInset
            val right = parent.width - parent.paddingRight - if (rtl) titleInset else trailingInset
            if (right > left) c.drawRect(left.toFloat(), top, right.toFloat(), top + thickness, line)
        }
    }

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val holder = parent.getChildViewHolder(view)
        outRect.set(0, 0, 0, if (holder is SourceHolder) thickness else 0)
    }
}
