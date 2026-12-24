package dev.nuvora.player

import android.app.AlertDialog
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import java.net.URI

internal fun logoEditorView(
    design: Design, editor: Screen.LogoEditor, model: LibraryModel, choose: () -> Unit
): View = with(design) {
    fun label(id: Int) = context.getString(id)
    if (editor.loading || editor.saving)
        return@with text(label(R.string.working)).apply { gravity = Gravity.CENTER }

    val save = button(label(R.string.guide_save), true, model::saveLogo).apply {
        isEnabled = editor.changed
        if (!isEnabled) alpha = .45f
    }
    val provider = editor.original.provider
    val useProvider = provider?.let {
        button(label(R.string.logo_provider)) { model.previewLogoLink(it) }
    }
    val file = button(label(R.string.logo_file), click = choose)
    val link = button(label(R.string.logo_link)) {
        val url = input(R.string.logo_url, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, 8192)
        val dialog = AlertDialog.Builder(context).setTitle(R.string.logo_url).setView(url)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.logo_preview, null).show()
        dialog.editFields(url)
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            url.submitForm(model, dialog) { model.previewLogoLink(url.text.toString()) }
        }
    }

    val preview = column().apply {
        background = control()
        gravity = Gravity.CENTER
        setPadding(dp(18), dp(16), dp(18), dp(16))
        addView(ImageView(context).apply {
            if (editor.preview != null) setImageBitmap(editor.preview)
            else setImageDrawable(icon(R.drawable.ic_live, secondary, 32))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }, dp(144), dp(80))
        val caption = when {
            editor.preview == null -> R.string.logo_empty
            editor.changed -> R.string.logo_preview
            else -> R.string.logo_current
        }
        addView(text(label(caption), 14, true).apply {
            gravity = Gravity.CENTER
            setTextColor(accent)
        })
        addView(text(editor.item.title, 20, true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
    }
    val options = column().apply {
        if (useProvider != null) {
            stack(useProvider, 0)
            stack(text(context.getString(R.string.logo_from, URI(provider).rawAuthority), 13).apply {
                gravity = Gravity.CENTER
                textDirection = View.TEXT_DIRECTION_LTR
            }, 0)
        }
        stack(row().apply {
            flex(file)
            flex(link, gap = 10)
        }, if (useProvider == null) 0 else 8)
        stack(text(label(R.string.logo_help), 14), 2)
        if (editor.preview != null) stack(button(label(R.string.logo_clear), click = model::clearLogo))
        editor.notice?.let {
            stack(text(label(it), 15, true).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
        }
        stack(text(label(if (model.standalone) R.string.logo_local else R.string.logo_sync), 14))
        stack(save, 4)
    }
    val form = column().apply {
        stack(row().apply {
            addView(button(label(R.string.back), click = model::cancelLogo))
            flex(text(label(R.string.channel_logo), 22, true), gap = 16)
        }, 0)
        if (wide) stack(row().apply {
            flex(preview)
            flex(options, 1.25f, 24)
        }, 20) else {
            stack(preview, 16)
            stack(options, 16)
        }
    }
    val focus = if (editor.changed && editor.notice == null) save else useProvider ?: file
    if (tv) focus.post {
        if (focus.isInTouchMode) focus.requestFocusFromTouch() else focus.requestFocus()
    }
    scroll(form)
}
