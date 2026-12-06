package br.com.minhacorrida.infra

import android.content.Context
import br.com.minhacorrida.core.model.OperatingCost
import br.com.minhacorrida.core.model.OverlayTimeout
import br.com.minhacorrida.core.model.Platform
import br.com.minhacorrida.core.goal.DailyGoalCalculator
import br.com.minhacorrida.core.goal.GoalSettingsRepository
import br.com.minhacorrida.core.goal.ProfitDeduction
import br.com.minhacorrida.core.port.SettingsRepository
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/** Persiste as preferências em SharedPreferences (leitura em memória, rápida). */
class SharedPrefsSettingsRepository(context: Context) :
    SettingsRepository, GoalSettingsRepository, br.com.minhacorrida.core.km.KmSettingsRepository {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun getMinValuePerKm(): BigDecimal =
        prefs.getString(KEY_MIN_VALUE_PER_KM, null)?.toBigDecimalOrNull() ?: DEFAULT_MIN_VALUE_PER_KM

    override fun setMinValuePerKm(value: BigDecimal) {
        require(value.signum() > 0) { "Mínimo por km deve ser positivo" }
        prefs.edit().putString(KEY_MIN_VALUE_PER_KM, value.toPlainString()).apply()
    }

    override fun getOverlayTimeoutSeconds(): Int =
        prefs.getInt(KEY_OVERLAY_TIMEOUT, OverlayTimeout.DEFAULT_SECONDS)
            .takeIf(OverlayTimeout::isValid) ?: OverlayTimeout.DEFAULT_SECONDS

    override fun setOverlayTimeoutSeconds(seconds: Int) {
        require(OverlayTimeout.isValid(seconds)) {
            "Tempo deve ficar entre ${OverlayTimeout.MIN_SECONDS} e ${OverlayTimeout.MAX_SECONDS} segundos"
        }
        prefs.edit().putInt(KEY_OVERLAY_TIMEOUT, seconds).apply()
    }

    /** Custos guardados como texto (BigDecimal sem perda); qualquer valor inválido = não informado. */
    override fun getOperatingCost(): OperatingCost? {
        val fuel = prefs.getString(KEY_FUEL_PRICE, null)?.toBigDecimalOrNull() ?: return null
        val kmPerLiter = prefs.getString(KEY_KM_PER_LITER, null)?.toBigDecimalOrNull() ?: return null
        val other = prefs.getString(KEY_OTHER_COST, null)?.toBigDecimalOrNull() ?: BigDecimal.ZERO
        return runCatching { OperatingCost(fuel, kmPerLiter, other) }.getOrNull()
    }

    override fun setOperatingCost(cost: OperatingCost?) {
        val editor = prefs.edit()
        if (cost == null) {
            editor.remove(KEY_FUEL_PRICE).remove(KEY_KM_PER_LITER).remove(KEY_OTHER_COST)
        } else {
            editor.putString(KEY_FUEL_PRICE, cost.fuelPricePerLiter.toPlainString())
                .putString(KEY_KM_PER_LITER, cost.kmPerLiter.toPlainString())
                .putString(KEY_OTHER_COST, cost.otherCostPerKm.toPlainString())
        }
        editor.apply()
    }

    override fun getMinPassengerRating(): BigDecimal? =
        prefs.getString(KEY_MIN_RATING, null)?.toBigDecimalOrNull()

    override fun setMinPassengerRating(rating: BigDecimal?) {
        if (rating == null) {
            prefs.edit().remove(KEY_MIN_RATING).apply()
            return
        }
        require(rating >= BigDecimal.ONE && rating <= BigDecimal(5)) { "Nota mínima deve ficar entre 1 e 5" }
        prefs.edit().putString(KEY_MIN_RATING, rating.toPlainString()).apply()
    }

    override fun getEnabledPlatforms(): Set<Platform> {
        val names = prefs.getStringSet(KEY_PLATFORMS, null) ?: return Platform.entries.toSet()
        val saved = names.mapNotNull { name -> Platform.entries.firstOrNull { it.name == name } }.toSet()
        // Apps que entraram depois de o motorista salvar a lista (Rota 77, 0.2.74) vêm ligados.
        val known = prefs.getStringSet(KEY_PLATFORMS_KNOWN, null) ?: setOf(Platform.UBER.name, Platform.INDRIVE.name, Platform.PARTICULAR.name)
        return saved + Platform.entries.filter { it.name !in known }
    }

    override fun setEnabledPlatforms(platforms: Set<Platform>) {
        prefs.edit()
            .putStringSet(KEY_PLATFORMS, platforms.map { it.name }.toSet())
            .putStringSet(KEY_PLATFORMS_KNOWN, Platform.entries.map { it.name }.toSet())
            .apply()
    }

    override fun getInDriveFeePercent(): BigDecimal =
        prefs.getString(KEY_INDRIVE_FEE, null)?.toBigDecimalOrNull() ?: DEFAULT_INDRIVE_FEE

    override fun setInDriveFeePercent(percent: BigDecimal) {
        require(percent.signum() >= 0 && percent <= MAX_FEE) { "Taxa do inDrive deve ficar entre 0 e 50%" }
        prefs.edit().putString(KEY_INDRIVE_FEE, percent.toPlainString()).apply()
    }

    override fun getMinNetProfit(): BigDecimal? =
        prefs.getString(KEY_MIN_NET_PROFIT, null)?.toBigDecimalOrNull()

    override fun setMinNetProfit(value: BigDecimal?) {
        if (value == null) {
            prefs.edit().remove(KEY_MIN_NET_PROFIT).apply()
            return
        }
        require(value.signum() >= 0) { "Lucro mínimo não pode ser negativo" }
        prefs.edit().putString(KEY_MIN_NET_PROFIT, value.toPlainString()).apply()
    }

    override fun getMinProfitPerMinute(): BigDecimal? =
        prefs.getString(KEY_MIN_PROFIT_PER_MINUTE, null)?.toBigDecimalOrNull()

    override fun setMinProfitPerMinute(value: BigDecimal?) {
        if (value == null) {
            prefs.edit().remove(KEY_MIN_PROFIT_PER_MINUTE).apply()
            return
        }
        require(value.signum() >= 0) { "Lucro mínimo por minuto não pode ser negativo" }
        prefs.edit().putString(KEY_MIN_PROFIT_PER_MINUTE, value.toPlainString()).apply()
    }

    override fun isKmTrackingEnabled(): Boolean = prefs.getBoolean(KEY_KM_TRACKING, false)

    override fun setKmTrackingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KM_TRACKING, enabled).apply()
    }

    override fun getDailyGoal(): BigDecimal? =
        prefs.getString(KEY_DAILY_GOAL, null)?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }

    override fun setDailyGoal(value: BigDecimal?) {
        if (value == null) {
            prefs.edit().remove(KEY_DAILY_GOAL).apply()
            return
        }
        require(value.signum() > 0) { "Meta diária deve ser positiva" }
        prefs.edit().putString(KEY_DAILY_GOAL, value.toPlainString()).apply()
    }

    /** Guardadas como JSON: [{"d":"Dízimo","p":"10"}]. Itens inválidos são ignorados. */
    override fun getProfitDeductions(): List<ProfitDeduction> {
        val raw = prefs.getString(KEY_DEDUCTIONS, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                val percent = o.optString("p").toBigDecimalOrNull() ?: return@mapNotNull null
                runCatching { ProfitDeduction(o.optString("d"), percent) }.getOrNull()
            }
        } catch (e: Exception) {
            android.util.Log.w("MC/Settings", "Deduções ilegíveis; ignorando", e)
            emptyList()
        }
    }

    override fun setProfitDeductions(deductions: List<ProfitDeduction>) {
        require(DailyGoalCalculator.isValid(deductions)) { "As deduções devem somar menos de 100%" }
        val array = JSONArray()
        deductions.forEach { array.put(JSONObject().put("d", it.description.trim()).put("p", it.percent.toPlainString())) }
        prefs.edit().putString(KEY_DEDUCTIONS, array.toString()).apply()
    }

    /** Ligadas por padrão (0.2.73), com os valores estimados em [ProfitBands.DEFAULT]. */
    override fun getProfitBands(): br.com.minhacorrida.core.usecase.ProfitBands? =
        if (prefs.getBoolean(KEY_PROFIT_BANDS_ON, true)) getSavedProfitBands() else null

    /** Guardadas como JSON: [{"km":"4.0","p":"5.00"},{"km":null,"p":"7.50"}]. Ilegível → padrão. */
    override fun getSavedProfitBands(): br.com.minhacorrida.core.usecase.ProfitBands {
        val raw = prefs.getString(KEY_PROFIT_BANDS, null) ?: return br.com.minhacorrida.core.usecase.ProfitBands.DEFAULT
        return try {
            val array = JSONArray(raw)
            val bands = (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                br.com.minhacorrida.core.usecase.ProfitBand(
                    upToKm = if (o.isNull("km")) null else BigDecimal(o.getString("km")),
                    minProfit = BigDecimal(o.getString("p")),
                )
            }
            br.com.minhacorrida.core.usecase.ProfitBands(bands)
        } catch (e: Exception) {
            android.util.Log.w("MC/Settings", "Faixas de lucro ilegíveis; usando o padrão", e)
            br.com.minhacorrida.core.usecase.ProfitBands.DEFAULT
        }
    }

    override fun setProfitBands(enabled: Boolean, bands: br.com.minhacorrida.core.usecase.ProfitBands) {
        val array = JSONArray()
        bands.bands.forEach { b ->
            array.put(JSONObject().put("km", b.upToKm?.toPlainString() ?: JSONObject.NULL).put("p", b.minProfit.toPlainString()))
        }
        prefs.edit().putBoolean(KEY_PROFIT_BANDS_ON, enabled).putString(KEY_PROFIT_BANDS, array.toString()).apply()
    }

    override fun isVoiceEnabled(): Boolean = prefs.getBoolean(KEY_VOICE, true)

    override fun setVoiceEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE, enabled).apply()
    }

    /** Quem monta a regra dos bairros (o AppContainer liga aqui; evita depender do repositório de bairros). */
    @Volatile var destinationPolicyProvider: () -> br.com.minhacorrida.core.neighborhood.DestinationPolicy? = { null }
    @Volatile var maxPickupProvider: () -> java.math.BigDecimal? = { null }

    override fun getDestinationPolicy() = runCatching { destinationPolicyProvider() }.getOrNull()

    override fun getMaxPickupKm() = runCatching { maxPickupProvider() }.getOrNull()

    override fun isGoalVoiceEnabled(): Boolean = prefs.getBoolean(KEY_GOAL_VOICE, true)

    override fun setGoalVoiceEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GOAL_VOICE, enabled).apply()
    }

    private companion object {
        const val PREFS_NAME = "minha_corrida_prefs"
        const val KEY_MIN_VALUE_PER_KM = "min_value_per_km"
        const val KEY_OVERLAY_TIMEOUT = "overlay_timeout_seconds"
        const val KEY_FUEL_PRICE = "fuel_price_per_liter"
        const val KEY_KM_PER_LITER = "km_per_liter"
        const val KEY_OTHER_COST = "other_cost_per_km"
        const val KEY_MIN_RATING = "min_passenger_rating"
        const val KEY_PLATFORMS = "enabled_platforms"
        const val KEY_VOICE = "voice_enabled"
        const val KEY_GOAL_VOICE = "goal_voice_enabled"
        const val KEY_INDRIVE_FEE = "indrive_fee_percent"
        const val KEY_MIN_NET_PROFIT = "min_net_profit"
        const val KEY_MIN_PROFIT_PER_MINUTE = "min_profit_per_minute"
        const val KEY_DAILY_GOAL = "daily_goal"
        const val KEY_KM_TRACKING = "km_tracking_enabled"
        const val KEY_DEDUCTIONS = "profit_deductions"
        const val KEY_PROFIT_BANDS = "profit_bands"
        const val KEY_PLATFORMS_KNOWN = "platforms_known"
        const val KEY_PROFIT_BANDS_ON = "profit_bands_enabled"
        val DEFAULT_INDRIVE_FEE = BigDecimal("10")
        val MAX_FEE = BigDecimal("50")
        val DEFAULT_MIN_VALUE_PER_KM = BigDecimal("1.80")
    }
}
