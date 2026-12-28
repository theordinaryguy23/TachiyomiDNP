package eu.kanade.tachiyomi.widget

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.RelativeLayout
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.databinding.CommonViewEmptyBinding
import eu.kanade.tachiyomi.util.view.setVectorCompat

class EmptyView
    @JvmOverloads
    constructor(
        context: Context,
        attrs: AttributeSet? = null,
    ) : RelativeLayout(context, attrs) {
        private val binding: CommonViewEmptyBinding =
            CommonViewEmptyBinding.inflate(LayoutInflater.from(context), this, true)

        /**
         * Hide the information view
         */
        fun hide() {
            this.isVisible = false
        }

        /**
         * Show the information view
         * @param textResource text of information view
         */
        fun show(
            @DrawableRes drawable: Int,
            @StringRes textResource: Int,
            actions: List<Action>? = null,
        ) {
            show(drawable, context.getString(textResource), actions)
        }

        /**
         * Show the information view
         * @param drawable icon of information view
         * @param textResource text of information view
         */
        fun show(
            @DrawableRes drawable: Int,
            message: String,
            actions: List<Action>? = null,
        ) {
            binding.imageView.setVectorCompat(drawable, android.R.attr.textColorHint)
            binding.textLabel.text = message

            binding.actionsContainer.removeAllViews()
            binding.actionsContainer.isVisible = !actions.isNullOrEmpty()
            if (!actions.isNullOrEmpty()) {
                actions.forEach {
                    val button =
                        (LayoutInflater.from(context).inflate(
                            R.layout.material_text_button, binding.actionsContainer, false,
                        ) as MaterialButton)
                            .apply {
                                setText(it.resId)
                                setOnClickListener(it.listener)
                                val touchTarget = kotlin.math.ceil(48 * resources.displayMetrics.density).toInt()
                                minHeight = touchTarget
                                minWidth = touchTarget
                                setSingleLine(false)
                                if (context.resources.configuration.screenHeightDp < 600) {
                                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                                }
                            }
                    binding.actionsContainer.addView(button)
                }
            }

            this.isVisible = true
        }

        data class Action(
            @StringRes val resId: Int,
            val listener: OnClickListener,
        )
    }
