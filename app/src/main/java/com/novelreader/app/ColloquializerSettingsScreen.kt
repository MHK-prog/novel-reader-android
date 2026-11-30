package com.novelreader.app

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.ArrayList
import java.util.LinkedHashSet

internal fun interface ColloquializerPairAction {
    @Throws(Exception::class)
    fun save(existing: ColloquialRuleRow?, source: String, replacement: String, exceptions: List<String>, onlyThisChapter: Boolean)
}

/** Owns the replacement-rule settings page and its editing dialogs. */
internal class ColloquializerSettingsScreen(private val host: MainActivity) {
    private val store get() = host.colloquializerStore
    private val folders = ArrayDeque<ColloquialFolderRow>()
    private val selected = linkedSetOf<Long>()
    private val folderId get() = folders.lastOrNull()?.id ?: 0
    private var moving = false
    private var origin = 0L
    private var refreshPage: (() -> Unit)? = null

    fun onBack(): Boolean {
        if (selected.isNotEmpty() && !moving) {
            selected.clear()
        } else if (folders.isNotEmpty()) {
            folders.removeLast()
        } else if (moving) {
            moving = false
            selected.clear()
        } else {
            refreshPage = null
            return false
        }
        refreshPage?.invoke()
        return true
    }

    fun show() {
        if (host.page != "colloquializer") {
            folders.clear()
            selected.clear()
            moving = false
        }
        host.setPage("colloquializer")
        host.appColumn.removeAllViews()
        host.animatePageTransition()
        val header = FrameLayout(host)
        host.appColumn.addView(header, LinearLayout.LayoutParams(-1, host.dp(50f)))
        val controls = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(host.dp(18f), host.dp(8f), host.dp(18f), 0)
        }
        fun addActions(vararg items: Triple<String, String, () -> Unit>) {
            val row = LinearLayout(host).apply { layoutDirection = View.LAYOUT_DIRECTION_RTL }
            items.forEachIndexed { index, (title, icon, action) ->
                row.addView(host.textButton(title, icon, host.PURPLE, Runnable { action() }),
                    LinearLayout.LayoutParams(0, host.dp(48f), 1f).apply {
                        if (index > 0) rightMargin = host.dp(7f)
                    })
            }
            controls.addView(row, host.fieldParams())
        }
        addActions(Triple("ورود JSON", "scan_text", ::chooseRules), Triple("خروجی JSON", "export", ::chooseExport))
        addControls(controls)
        addActions(Triple("پسوندهای p", "edit") { showVariableTable(false) },
            Triple("پیشوندهای m", "edit") { showVariableTable(true) },
            Triple("بررسی قوانین", "scan_text", ::auditRules))
        host.addPreferenceSwitch(controls, "فعال‌سازی محاوره‌ای‌ساز", "extensions",
            "enabled.colloquializer", true)
        host.appColumn.addView(controls, LinearLayout.LayoutParams(-1, -2))

        val search = host.edit("جستجو در قانون‌ها", false).apply { isSingleLine = true }
        val searchArea = LinearLayout(host).apply {
            setPadding(host.dp(18f), 0, host.dp(18f), 0)
            addView(host.clearableInput(search), host.fieldParams())
        }
        host.appColumn.addView(searchArea, LinearLayout.LayoutParams(-1, -2))

        val list = ListView(host).apply {
            divider = null
            dividerHeight = host.dp(7f)
            setPadding(host.dp(18f), host.dp(5f), host.dp(18f), host.dp(8f))
            clipToPadding = false
            isVerticalScrollBarEnabled = false
        }
        val browser = RuleCardAdapter(host, selected, { moving }, ::editRule, ::confirmDeleteRule)
        list.adapter = browser
        list.setOnItemClickListener { _, _, position, _ ->
            when (val row = browser.getItem(position)) {
                is RuleCard.Folder -> {
                    if (!moving) selected.clear()
                    folders.addLast(row.value)
                    search.text.clear()
                    refreshPage?.invoke()
                    list.setSelection(0)
                }
                is RuleCard.Pair -> if (!moving) {
                    if (selected.isEmpty()) editRule(row.value) else toggleSelection(row.value.id)
                }
            }
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            val row = browser.getItem(position) as? RuleCard.Pair ?: return@setOnItemLongClickListener false
            if (moving) return@setOnItemLongClickListener false
            toggleSelection(row.value.id)
            true
        }
        val listFrame = FrameLayout(host)
        listFrame.addView(list, FrameLayout.LayoutParams(-1, -1))
        val empty = host.emptyLabel("قانونی پیدا نشد.")
        listFrame.addView(empty, FrameLayout.LayoutParams(-1, -1))
        list.emptyView = empty
        host.appColumn.addView(listFrame, LinearLayout.LayoutParams(-1, 0, 1f))

        refreshPage = {
            val selecting = selected.isNotEmpty()
            val name = folders.lastOrNull()?.name ?: "محاوره‌ای‌ساز"
            val title = when {
                moving -> "انتقال به «$name»"
                selecting -> "${selected.size} جفت"
                else -> name
            }
            val rightIcon = if (selecting) "folder" else if (folders.isEmpty()) "menu" else "back"
            val leftIcon = if (moving) "move_rule" else if (selecting) "rule_file" else "help"
            header.removeAllViews()
            header.addView(host.makeHeader(title, "", rightIcon, leftIcon,
                Runnable {
                    if (selecting) createFolder()
                    else if (folders.isEmpty()) host.openDrawer() else onBack()
                }, Runnable {
                    if (selecting) transfer() else showHelp()
                }, 0, 68, true), FrameLayout.LayoutParams(-1, -1))
            controls.visibility = if (selecting) View.GONE else View.VISIBLE
            searchArea.visibility = if (moving) View.GONE else View.VISIBLE
            val query = if (moving) "" else search.text.toString().trim()
            browser.rows = try {
                val dirs = store.foldersIn(folderId).filter { moving || it.name.contains(query, true) }
                val rules = store.rulesIn(folderId).filter {
                    it.source.contains(query, true) || it.replacement.contains(query, true) ||
                        it.exceptions.contains(query, true)
                }
                dirs.map { RuleCard.Folder(it) } + rules.map { RuleCard.Pair(it) }
            } catch (_: Exception) {
                host.toast("خواندن قوانین ناموفق بود.")
                emptyList()
            }
            browser.notifyDataSetChanged()
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { refreshPage?.invoke() }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        refreshPage?.invoke()
    }

    private fun toggleSelection(id: Long) {
        if (!selected.add(id)) selected.remove(id)
        refreshPage?.invoke()
    }

    private fun transfer() {
        if (!moving) {
            origin = folderId
            moving = true
            host.toast("پوشهٔ مقصد را باز کن، سپس دکمهٔ انتقال را بزن.")
        } else if (folderId == origin) {
            host.toast("یک پوشهٔ دیگر را باز کن.")
            return
        } else {
            try {
                store.moveRules(selected, folderId)
                selected.clear()
                moving = false
                host.toast("جفت‌ها منتقل شدند.")
            } catch (_: Exception) {
                host.toast("انتقال جفت‌ها ناموفق بود.")
            }
        }
        refreshPage?.invoke()
    }

    private fun createFolder() {
        val field = host.edit("نام پوشه", false)
        val dialog = AlertDialog.Builder(host).setTitle("پوشهٔ جدید")
            .setView(host.dialogPadding(host.clearableInput(field)))
            .setNegativeButton("لغو", null).setPositiveButton("ساختن", null).create()
        dialog.show()
        host.styleDialogWindow(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                store.createFolder(folderId, field.text.toString().trim())
                refreshPage?.invoke()
                dialog.dismiss()
            } catch (error: Exception) {
                field.error = error.message ?: "ساخت پوشه ناموفق بود."
            }
        }
    }

    fun showPairDialog(
        title: String,
        initialSource: String?,
        initialRule: ColloquialRuleRow?,
        showChapterOption: Boolean,
        saveAction: ColloquializerPairAction,
    ) {
        val source = colloquializerField("عبارت مبدأ").apply {
            setText(initialSource ?: "")
            setSelection(length())
        }
        val replacement = colloquializerField("عبارت مقصد")
        var current = initialRule ?: store.find(source.text.toString())
        var previousDefault = current?.replacement ?: source.text.toString()
        replacement.setText(previousDefault)

        val fields = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val sourceColumn = fieldColumn("عبارت مبدأ", source)
        val replacementColumn = fieldColumn("عبارت مقصد", replacement)
        fields.addView(sourceColumn, LinearLayout.LayoutParams(0, -2, 1f).apply {
            leftMargin = host.dp(8f)
        })
        fields.addView(replacementColumn, LinearLayout.LayoutParams(0, -2, 1f))

        val form = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        form.addView(fields, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = if (showChapterOption) host.dp(9f) else 0
        })
        val exceptionsField = colloquializerField("مثلاً شدن، داشته باشد").apply {
            isSingleLine = true
            setText(current?.exceptionValues()?.joinToString("، ").orEmpty())
        }
        form.addView(fieldColumn("استثناها (با ویرگول جدا کن)", exceptionsField),
            LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = if (showChapterOption) host.dp(9f) else 0
            })
        val onlyThisChapter = if (showChapterOption) CheckBox(host).apply {
            text = "فقط همین Chapter؛ به قوانین اضافه نشود"
            setTextColor(host.TEXT)
            typeface = host.vazir ?: android.graphics.Typeface.DEFAULT
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        } else null
        if (onlyThisChapter != null) form.addView(onlyThisChapter, host.fieldParams())

        source.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                if (initialRule != null) return
                val prior = current
                current = store.find(s.toString())
                val default = current?.replacement ?: s.toString()
                if (current != null || replacement.text.toString() == previousDefault) replacement.setText(default)
                if (prior?.id != current?.id) exceptionsField.setText(current?.exceptionValues()?.joinToString("، ").orEmpty())
                previousDefault = default
            }
        })
        val dialog = AlertDialog.Builder(host)
            .setTitle(title)
            .setView(host.dialogPadding(form))
            .setNegativeButton("لغو", null)
            .setPositiveButton("ذخیره", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val newSource = source.text.toString()
                val newReplacement = replacement.text.toString()
                if (newSource.trim().isEmpty()) {
                    source.error = "عبارت مبدأ خالی است."
                    source.requestFocus()
                    return@setOnClickListener
                }
                try {
                    saveAction.save(initialRule ?: current, newSource.trim(), newReplacement,
                        parseExceptions(exceptionsField.text.toString()), onlyThisChapter?.isChecked == true)
                    dialog.dismiss()
                } catch (error: Exception) {
                    val message = error.message
                    host.toast(if (message.isNullOrBlank()) "ذخیرهٔ جفت ناموفق بود." else message)
                }
            }
        }
        dialog.show()
        host.styleDialogWindow(dialog)
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    fun importRules(uri: Uri) {
        val progressDialog = AlertDialog.Builder(host)
            .setMessage("در حال بررسی فایل قوانین…")
            .setCancelable(false)
            .create()
        progressDialog.show()
        host.styleDialogWindow(progressDialog)
        host.colloquializerExecutor.execute {
            var errorMessage: String? = null
            try {
                val input: InputStream = host.contentResolver.openInputStream(uri)
                    ?: throw IOException("فایل خوانده نشد.")
                input.use { source ->
                    ByteArrayOutputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val count = source.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > 10 * 1024 * 1024) throw IOException("حجم فایل بیشتر از ۱۰ مگابایت است.")
                            output.write(buffer, 0, count)
                        }
                        host.colloquializerStore.saveRules(output.toString("UTF-8"))
                    }
                }
            } catch (error: Exception) {
                errorMessage = error.message ?: "فایل JSON معتبر نیست."
            }
            val result = errorMessage
            host.runOnUiThread {
                if (host.isFinishing) return@runOnUiThread
                progressDialog.dismiss()
                if (result == null) host.toast("قوانین محاوره‌ای‌ساز ذخیره شد.")
                else host.toast("بارگذاری ناموفق بود: " + result)
                if (host.page == "colloquializer") show()
                else if (host.page == "reader") host.showReader()
            }
        }
    }

    private fun addControls(content: LinearLayout) {
        val actions = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        actions.addView(host.textButton("افزودن جفت", "add", host.PURPLE,
            Runnable { showAddRule() }), LinearLayout.LayoutParams(0, host.dp(48f), 1f))
        actions.addView(host.textButton("حذف قوانین", "delete", MainActivity.RED, Runnable {
            try {
                host.colloquializerStore.saveRules("[]")
                host.toast("قوانین جایگزینی پاک شدند.")
                show()
            } catch (error: Exception) {
                host.toast("پاک کردن قوانین ناموفق بود: " + (error.message ?: ""))
            }
        }), LinearLayout.LayoutParams(0, host.dp(48f), 1f).apply { leftMargin = host.dp(7f) })
        content.addView(actions, LinearLayout.LayoutParams(-1, host.dp(48f)).apply {
            bottomMargin = host.dp(7f)
        })
    }

    fun showHelp() {
        val help = host.text(
            "x رشته‌ای از حروف فارسی، s فاصلهٔ اختیاری، m پیشوند و p پسوند است. برای نمونه‌های جداگانه شماره بگذار: xزبانx1 ← xزبونx1.\n\n" +
                "استثناها با ویرگول جدا می‌شوند و می‌توانند الگو باشند. «مانند (و)» فقط خود «مانند» را قبل از «و» محافظت می‌کند. در جدول p، «(ه)sهایمان» فقط بعد از «ه» منطبق می‌شود.",
            14, host.TEXT
        ).apply {
            gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            textAlignment = View.TEXT_ALIGNMENT_VIEW_END
            setPadding(host.dp(8f), host.dp(10f), host.dp(8f), host.dp(10f))
        }
        val dialog = AlertDialog.Builder(host)
            .setTitle("راهنمای محاوره‌ای‌ساز")
            .setView(host.dialogPadding(help))
            .setPositiveButton("بستن", null)
            .create()
        dialog.show()
        host.styleDialogWindow(dialog)
    }

    private fun showVariableTable(prefix: Boolean) {
        val store = host.colloquializerStore
        val field = host.edit(if (prefix) "یک پیشوند در هر ردیف" else "ورودی => خروجی", true).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(if (prefix) store.prefixTable() else store.suffixTable())
            setRtlAlignment()
            gravity = Gravity.TOP or Gravity.RIGHT
            minLines = 4
            maxLines = 9
        }
        val form = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        form.addView(host.text(if (prefix) "هر مقدار m را در یک ردیف بنویس. ∅ یعنی خالی؛ s فاصلهٔ اختیاری است."
            else "هر ردیف: ورودی => خروجی. ∅ یعنی خالی؛ (ه) یعنی پسوند باید بعد از ه بیاید.", 14, host.TEXT)
            .apply { setRtlAlignment() })
        form.addView(field, LinearLayout.LayoutParams(-1, -2))
        val dialog = AlertDialog.Builder(host).setTitle(if (prefix) "پیشوندهای m" else "پسوندهای p")
            .setView(host.dialogPadding(form))
            .setNegativeButton("لغو", null)
            .setNeutralButton("پیش‌فرض", null)
            .setPositiveButton("ذخیره", null)
            .create()
        dialog.show()
        host.styleDialogWindow(dialog)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { field.setText(if (prefix) PastSuffixTable.prefixDefaults else PastSuffixTable.defaults) }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                if (prefix) store.savePrefixTable(field.text.toString()) else store.saveSuffixTable(field.text.toString())
                dialog.dismiss()
            } catch (error: IllegalArgumentException) {
                field.error = error.message
            }
        }
    }

    private fun auditRules() {
        val progress = AlertDialog.Builder(host).setMessage("در حال بررسی قوانین…")
            .setNegativeButton("لغو", null).show()
        host.styleDialogWindow(progress)
        host.colloquializerExecutor.execute {
            val result = runCatching {
                val rows = store.allRules()
                val json = JSONArray(rows.map { it.toPair() }).toString()
                val suffixes = store.suffixTable()
                val prefixes = store.prefixTable()
                val matches = TextReplacementEngine.coveredRules(json, suffixes, prefixes)
                matches.map { rows[it.index] to it.broaderSource }
            }
            host.runOnUiThread {
                if (!progress.isShowing || host.isFinishing || host.isDestroyed) return@runOnUiThread
                progress.dismiss()
                result.onSuccess(::showAuditResults)
                    .onFailure { host.toast("بررسی قوانین ناموفق بود: " + it.message.orEmpty()) }
            }
        }
    }

    private fun showAuditResults(matches: List<Pair<ColloquialRuleRow, String>>) {
        if (matches.isEmpty()) {
            host.toast("قانون هم‌پوشان پیدا نشد.")
            return
        }
        val checked = BooleanArray(matches.size)
        val labels = matches.map { (rule, broader) ->
            "${rule.source} ← ${rule.replacement}\nپوشش: $broader"
        }.toTypedArray()
        val dialog = AlertDialog.Builder(host).setTitle("قوانین هم‌پوشان")
            .setMultiChoiceItems(labels, checked) { _, position, value -> checked[position] = value }
            .setNegativeButton("نگه داشتن", null)
            .setPositiveButton("حذف موارد انتخابی") { _, _ ->
                val current = store.allRules().associateBy { it.id }
                store.deleteRules(matches.indices.filter { checked[it] }.mapNotNull {
                    val row = matches[it].first
                    row.id.takeIf { id -> row == current[id] }
                }.toSet())
                refreshPage?.invoke()
            }.create()
        dialog.show()
        host.styleDialogWindow(dialog)
    }

    private fun editRule(rule: ColloquialRuleRow) {
        showPairDialog("ویرایش قانون جایگزینی", rule.source, rule, false) { existing, source, replacement, exceptions, _ ->
            store.savePair(existing, folderId, source, replacement, exceptions)
            refreshPage?.invoke()
        }
    }

    private fun showAddRule() {
        showPairDialog("افزودن جفت جایگزینی", "", null, false) { existing, source, replacement, exceptions, _ ->
            store.savePair(existing, folderId, source, replacement, exceptions)
            refreshPage?.invoke()
        }
    }

    private fun confirmDeleteRule(rule: ColloquialRuleRow) {
        val dialog = AlertDialog.Builder(host).setTitle("حذف قانون؟")
            .setMessage(rule.source + "  ←  " + rule.replacement)
            .setNegativeButton("لغو", null)
            .setPositiveButton("حذف") { _, _ ->
                store.deleteRules(setOf(rule.id))
                refreshPage?.invoke()
            }.create()
        dialog.show()
        host.styleDialogWindow(dialog)
    }

    private fun chooseRules() {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES,
                arrayOf("application/json", "text/json", "text/plain", "application/octet-stream"))
        }
        try {
            host.startActivityForResult(picker, MainActivity.REQUEST_COLLOQUIALIZER)
        } catch (_: Exception) {
            host.toast("انتخاب‌گر فایل در دسترس نیست.")
        }
    }

    private fun chooseExport() {
        val picker = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "colloquializer-rules.json")
        }
        try {
            host.startActivityForResult(picker, MainActivity.REQUEST_COLLOQUIALIZER_EXPORT)
        } catch (_: Exception) {
            host.toast("انتخاب‌گر فایل در دسترس نیست.")
        }
    }

    fun exportRules(uri: Uri) {
        try {
            val output = host.contentResolver.openOutputStream(uri, "wt")
                ?: throw IOException("فایل خروجی باز نشد.")
            output.use { it.write(host.colloquializerStore.readRules().toByteArray(Charsets.UTF_8)) }
            host.toast("خروجی قوانین ذخیره شد.")
        } catch (error: Exception) {
            host.toast("گرفتن خروجی ناموفق بود: ${error.message ?: "خطا"}")
        }
    }

    private fun parseExceptions(value: String?): ArrayList<String> {
        val exceptions = LinkedHashSet<String>()
        if (value.isNullOrEmpty()) return ArrayList()
        for (part in value.split(Regex("[,،\\n]"))) {
            val exception = part.trim()
            if (exception.isNotEmpty()) exceptions.add(exception)
        }
        return ArrayList(exceptions)
    }

    private fun colloquializerField(hint: String): EditText = host.edit(hint, false).apply {
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        background = host.roundDrawable(host.SURFACE_ALT, host.PURPLE, 15)
        setPadding(host.dp(14f), host.dp(9f), host.dp(14f), host.dp(9f))
        setRtlAlignment()
    }

    private fun fieldColumn(label: String, field: EditText): LinearLayout = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        val labelView = host.text(label, 12, host.MUTED).apply { setRtlAlignment() }
        addView(labelView, LinearLayout.LayoutParams(-1, host.dp(22f)))
        addView(host.clearableInput(field), LinearLayout.LayoutParams(-1, host.dp(48f)))
    }

    private fun TextView.setRtlAlignment() {
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        val vertical = gravity and Gravity.VERTICAL_GRAVITY_MASK
        gravity = Gravity.RIGHT or (if (vertical == 0) Gravity.CENTER_VERTICAL else vertical)
        textAlignment = View.TEXT_ALIGNMENT_GRAVITY
        textDirection = View.TEXT_DIRECTION_RTL
    }
}
