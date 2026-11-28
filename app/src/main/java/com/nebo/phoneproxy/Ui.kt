package com.nebo.phoneproxy

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** 纯代码构建界面的小工具（不引入 androidx / XML 布局）。 */
internal object Ui {

    fun dp(ctx: Context, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    fun page(ctx: Context): Pair<ScrollView, LinearLayout> {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(ctx, 16)
            setPadding(p, p, p, p)
        }
        val scroll = ScrollView(ctx).apply { addView(col) }
        return scroll to col
    }

    fun title(ctx: Context, text: String) = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(ctx, 14), 0, dp(ctx, 4))
    }

    fun text(ctx: Context, text: String = "", mono: Boolean = false, sizeSp: Float = 14f) = TextView(ctx).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
        setTextIsSelectable(true)
        if (mono) typeface = Typeface.MONOSPACE
    }

    fun button(ctx: Context, text: String, onClick: () -> Unit) = Button(ctx).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    fun field(
        ctx: Context,
        parent: LinearLayout,
        label: String,
        value: String,
        hint: String = "",
        number: Boolean = false,
        password: Boolean = false,
        multiline: Boolean = false,
    ): EditText {
        parent.addView(text(ctx, label, sizeSp = 13f).apply { setPadding(0, dp(ctx, 10), 0, 0) })
        val e = EditText(ctx).apply {
            setText(value)
            this.hint = hint
            inputType = when {
                number -> InputType.TYPE_CLASS_NUMBER
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            if (multiline) {
                minLines = 3
                typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            }
        }
        parent.addView(e)
        return e
    }
}
