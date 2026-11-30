package com.novelreader.app

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

internal sealed interface RuleCard {
    data class Folder(val value: ColloquialFolderRow) : RuleCard
    data class Pair(val value: ColloquialRuleRow) : RuleCard
}

internal class RuleCardAdapter(
    private val host: MainActivity,
    private val selected: Set<Long>,
    private val moving: () -> Boolean,
    private val editRule: (ColloquialRuleRow) -> Unit,
    private val deleteRule: (ColloquialRuleRow) -> Unit,
) : BaseAdapter() {
    var rows: List<RuleCard> = emptyList()
    override fun getCount() = rows.size
    override fun getItem(position: Int) = rows[position]
    override fun getItemId(position: Int) = when (val row = rows[position]) {
        is RuleCard.Folder -> -row.value.id
        is RuleCard.Pair -> row.value.id
    }
    override fun hasStableIds() = true

    private class Views(
        val root: LinearLayout, val title: TextView, val summary: TextView,
        val icon: NativeIconView, val edit: FrameLayout, val delete: FrameLayout,
    )

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val views = convertView?.tag as? Views ?: createRow()
        val row = getItem(position)
        val rule = (row as? RuleCard.Pair)?.value
        val checked = rule != null && rule.id in selected
        views.root.background = host.roundDrawable(
            if (checked) host.SURFACE_ALT else host.SURFACE,
            if (checked) host.PURPLE else 0xFF302A38.toInt(), 13,
        )
        if (rule == null) {
            views.title.text = (row as RuleCard.Folder).value.name
            views.summary.visibility = View.GONE
            views.icon.setName("folder")
            views.icon.visibility = View.VISIBLE
        } else {
            views.title.text = rule.source
            views.summary.text = buildString {
                append("←  ").append(rule.replacement)
                val exceptions = rule.exceptionValues()
                if (exceptions.isNotEmpty()) append(" · بجز ").append(exceptions.joinToString("، "))
            }
            views.summary.visibility = View.VISIBLE
            views.icon.setName("check")
            views.icon.visibility = if (checked) View.VISIBLE else View.GONE
        }
        val actions = rule != null && selected.isEmpty() && !moving()
        views.edit.visibility = if (actions) View.VISIBLE else View.GONE
        views.delete.visibility = views.edit.visibility
        views.edit.setOnClickListener(if (rule == null) null else View.OnClickListener { editRule(rule) })
        views.delete.setOnClickListener(if (rule == null) null else View.OnClickListener { deleteRule(rule) })
        return views.root
    }

    private fun createRow(): Views {
        val root = LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            minimumHeight = host.dp(57f)
            setPadding(host.dp(10f), host.dp(5f), host.dp(8f), host.dp(5f))
        }
        val icon = NativeIconView(host, "folder", host.PURPLE)
        root.addView(icon, LinearLayout.LayoutParams(host.dp(22f), host.dp(22f)).apply {
            marginEnd = host.dp(10f)
        })
        val labels = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        fun label(size: Int, color: Int) = host.text("", size, color).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            textDirection = View.TEXT_DIRECTION_RTL
            gravity = Gravity.RIGHT
        }
        val title = label(14, host.TEXT)
        val summary = label(13, host.MUTED)
        labels.addView(title)
        labels.addView(summary)
        root.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        val edit = host.iconButton("edit", host.PURPLE, false, null)
        val delete = host.iconButton("delete", MainActivity.RED, false, null)
        root.addView(edit, LinearLayout.LayoutParams(host.dp(42f), host.dp(46f)))
        root.addView(delete, LinearLayout.LayoutParams(host.dp(42f), host.dp(46f)))
        host.applyPressScale(root)
        return Views(root, title, summary, icon, edit, delete).also { root.tag = it }
    }
}
