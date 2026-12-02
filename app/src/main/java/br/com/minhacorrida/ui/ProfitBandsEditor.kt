package br.com.minhacorrida.ui

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import br.com.minhacorrida.R
import br.com.minhacorrida.core.parser.NumberParser
import br.com.minhacorrida.core.usecase.ProfitBand
import br.com.minhacorrida.core.usecase.ProfitBands

/**
 * Lucro mínimo por faixa de km nas Configurações (0.2.73): check liga/desliga e uma linha por
 * faixa — "até [km] km · lucro R$ [valor] · ✕". Km vazio = "acima" (vale para o resto).
 * Desligado, vale o lucro mínimo único. Só monta e lê os campos; gravar é com quem chama.
 *
 * @param onChange chamado a cada mudança (o simulador recalcula o card).
 */
class ProfitBandsEditor(
    private val activity: Activity,
    private val enabled: CheckBox,
    private val container: LinearLayout,
    private val addButton: Button,
    private val onChange: () -> Unit,
) {
    private class Row(val view: LinearLayout, val km: EditText, val profit: EditText)

    private val rows = mutableListOf<Row>()

    private val watcher = object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: android.text.Editable?) = onChange()
    }

    init {
        addButton.setOnClickListener { addRow(null).km.requestFocus() }
        enabled.setOnCheckedChangeListener { _, _ ->
            refreshVisibility()
            onChange()
        }
    }

    /** Mostra as faixas gravadas e se a regra está ligada. */
    fun show(isOn: Boolean, bands: ProfitBands) {
        container.removeAllViews()
        rows.clear()
        bands.bands.forEach { addRow(it) }
        enabled.isChecked = isOn
        refreshVisibility()
    }

    /**
     * Lê as faixas digitadas. Linhas totalmente vazias são ignoradas.
     * @return as faixas, ou null se algum número for inválido, houver km repetido, mais de uma
     *   faixa "acima" ou nenhuma faixa.
     */
    fun read(): ProfitBands? = try {
        val bands = rows.mapNotNull { row ->
            val kmText = row.km.text.toString().trim()
            val profitText = row.profit.text.toString().trim()
            if (kmText.isEmpty() && profitText.isEmpty()) return@mapNotNull null
            val profit = NumberParser.parse(profitText) ?: return null
            val km = if (kmText.isEmpty()) null else (NumberParser.parse(kmText) ?: return null)
            ProfitBand(km, profit)
        }
        ProfitBands(bands)
    } catch (e: IllegalArgumentException) {
        android.util.Log.w("MC/ProfitBands", "Faixas inválidas: ${e.message}")
        null
    }

    /** Faixas para o simulador: null com a regra desligada ou campos inválidos. */
    fun activeOrNull(): ProfitBands? = if (enabled.isChecked) read() else null

    val isOn: Boolean get() = enabled.isChecked

    private fun refreshVisibility() {
        val visibility = if (enabled.isChecked) View.VISIBLE else View.GONE
        container.visibility = visibility
        addButton.visibility = visibility
    }

    private fun addRow(band: ProfitBand?): Row {
        val density = activity.resources.displayMetrics.density
        fun label(text: String) = TextView(activity).apply {
            this.text = text
            setTextColor(activity.getColor(R.color.mc_text))
            textSize = 15f
        }
        fun field(hint: String, decimals: Int) = DecimalMask.attach(
            EditText(activity).apply {
                this.hint = hint
                setTextColor(activity.getColor(R.color.mc_text))
                setHintTextColor(activity.getColor(R.color.mc_text_muted))
                gravity = Gravity.CENTER
            },
            decimals,
        )
        // Vírgula automática: km com 1 casa ("40" → "4,0"), lucro com 2 ("500" → "5,00").
        val km = field(activity.getString(R.string.profit_band_km_hint), 1)
            .also { f -> band?.upToKm?.let { DecimalMask.set(f, it) } }
        val profit = field("0,00", 2).also { f -> band?.let { DecimalMask.set(f, it.minProfit) } }
        km.addTextChangedListener(watcher)
        profit.addTextChangedListener(watcher)
        val line = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val row = Row(line, km, profit)
        val remove = Button(activity).apply {
            text = "✕"
            contentDescription = activity.getString(R.string.profit_band_remove)
            setTextColor(activity.getColor(R.color.mc_yellow))
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setOnClickListener {
                container.removeView(line)
                rows.remove(row)
                if (rows.isEmpty()) addRow(null)
                onChange()
            }
        }
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        line.addView(label(activity.getString(R.string.profit_band_up_to)), LinearLayout.LayoutParams(wrap, wrap))
        line.addView(km, LinearLayout.LayoutParams((72 * density).toInt(), wrap))
        line.addView(label(activity.getString(R.string.profit_band_km_profit)), LinearLayout.LayoutParams(wrap, wrap))
        line.addView(profit, LinearLayout.LayoutParams(0, wrap, 1f))
        line.addView(remove, LinearLayout.LayoutParams((48 * density).toInt(), wrap))
        container.addView(line)
        rows += row
        return row
    }
}
