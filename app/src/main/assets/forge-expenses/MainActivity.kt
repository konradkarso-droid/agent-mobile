package org.forge.expenses

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val ink = Color.rgb(19, 51, 56)
    private val teal = Color.rgb(0, 104, 92)
    private val paper = Color.rgb(243, 247, 244)
    private val muted = Color.rgb(71, 103, 104)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private lateinit var total: TextView
    private lateinit var status: TextView
    private lateinit var amount: EditText
    private lateinit var add: Button
    private lateinit var undo: Button
    private lateinit var list: ListView
    private var busy = false

    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        cornerRadius = dp(14).toFloat()
        setColor(color)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.statusBarColor = ink
        window.navigationBarColor = ink
        list = ListView(this).apply {
            setBackgroundColor(paper)
            divider = null
            isVerticalScrollBarEnabled = false
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(12))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = rounded(ink)
            addView(label("РАСХОДЫ   /   ВСЕГО", 13f, Color.rgb(146, 227, 202)))
            total = label("—", 34f, Color.WHITE).apply {
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(8), 0, 0)
            }
            addView(total)
        }
        header.addView(card)
        status = label("Открываю записи…", 15f, muted).apply {
            setPadding(0, dp(12), 0, dp(16))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        header.addView(status)
        amount = EditText(this).apply {
            hint = "Сумма, например 120,50"
            setSingleLine()
            // Числовая клавиатура без фильтра, который превратил бы вставленное «-5» в «5».
            setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
            imeOptions = EditorInfo.IME_ACTION_DONE
            setTextColor(ink)
            setHintTextColor(muted)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(Color.WHITE)
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_DONE) { save(); true } else false
            }
        }
        header.addView(amount)
        val actions = LinearLayout(this).apply { setPadding(0, dp(10), 0, dp(12)) }
        add = Button(this).apply {
            text = "Добавить"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(teal)
            setOnClickListener { save() }
        }
        undo = Button(this).apply {
            text = "Убрать последнюю"
            isAllCaps = false
            setTextColor(teal)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { refresh { it.undo() } }
        }
        actions.addView(add, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(undo, LinearLayout.LayoutParams(0, -2, 1.3f))
        header.addView(actions)
        header.addView(label("ПОСЛЕДНИЕ ЗАПИСИ", 13f, muted))
        list.addHeaderView(header, null, false)
        setContentView(list)
        refresh()
    }

    private fun save() {
        if (busy || !add.isEnabled) return
        val cents = Amount.parse(amount.text.toString())
        if (cents == null) {
            amount.error = "Нужна положительная сумма до 9 цифр и до 2 знаков после запятой"
            return
        }
        refresh(clear = true) { it.add(cents) }
    }

    private fun refresh(clear: Boolean = false, change: ((Ledger) -> Ledger)? = null) {
        if (busy) return
        busy = true
        add.isEnabled = false
        undo.isEnabled = false
        amount.isEnabled = false
        // Поворот экрана не должен запустить чтение раньше незаконченной записи.
        worker.execute {
            val ledger = try {
                val store = Storage(filesDir)
                if (change == null) store.read() else store.change(change)
            } catch (_: Exception) { null }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                if (ledger == null) {
                    status.setTextColor(Color.rgb(163, 46, 37))
                    status.text = "Ошибка хранилища. Закройте приложение и откройте снова."
                    return@runOnUiThread
                }
                if (clear) amount.text.clear()
                total.text = Amount.show(ledger.total)
                val count = ledger.entries.size
                status.text = when (count) {
                    0 -> "Добавьте первый расход"
                    Ledger.LIMIT -> "Журнал заполнен · " + count
                    else -> "Записей · " + count + "    Сохранено на устройстве"
                }
                add.isEnabled = count < Ledger.LIMIT
                amount.isEnabled = add.isEnabled
                undo.isEnabled = count > 0
                list.adapter = Rows(ledger.entries.asReversed())
            }
        }
    }

    private inner class Rows(val items: List<Long>) : BaseAdapter() {
        private val weights: List<Int> = emptyList() // CHART
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = (count - position).toLong()
        override fun isEnabled(position: Int) = false
        override fun areAllItemsEnabled() = false
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val line = recycled as? LinearLayout ?: LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(8), dp(20), dp(8))
                addView(label("", 14f, muted), dp(56), -2)
                addView(ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 1000
                    progressTintList = android.content.res.ColorStateList.valueOf(teal)
                }, LinearLayout.LayoutParams(0, dp(14), 1f))
                addView(label("", 18f, ink).apply { setPadding(dp(12), 0, 0, 0) })
            }
            (line.getChildAt(0) as TextView).text = "№" + getItemId(position)
            (line.getChildAt(1) as ProgressBar).apply {
                visibility = if (weights.isEmpty()) View.INVISIBLE else View.VISIBLE
                progress = weights.getOrNull(position) ?: 0
            }
            (line.getChildAt(2) as TextView).text = Amount.show(getItem(position))
            return line
        }
    }

    private companion object {
        val worker = Executors.newSingleThreadExecutor()
    }
}
