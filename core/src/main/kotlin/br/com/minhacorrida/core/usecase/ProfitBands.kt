package br.com.minhacorrida.core.usecase

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Uma faixa do lucro mínimo por distância.
 *
 * @property upToKm limite de km total (busca + viagem) da faixa, inclusive; null = "acima da
 *   faixa anterior" (vale para qualquer km maior).
 * @property minProfit lucro líquido mínimo da corrida nessa faixa (R$).
 */
data class ProfitBand(val upToKm: BigDecimal?, val minProfit: BigDecimal) {
    init {
        require(minProfit.signum() >= 0) { "Lucro mínimo da faixa não pode ser negativo" }
        require(upToKm == null || upToKm.signum() > 0) { "Limite de km da faixa deve ser positivo" }
    }
}

/**
 * Lucro mínimo por faixa de km (pedido de 15/11 e 02/12): corridas curtas pedem menos lucro
 * que as longas, para a contraproposta curta não ficar cara demais e ser recusada.
 * Ex.: até 4 km R$ 5,00 · até 7 km R$ 6,00 · acima R$ 7,50.
 *
 * As faixas são ordenadas pelo limite; a primeira com `km <= upToKm` vale. Sem faixa "acima"
 * e km maior que todos os limites, [forKm] devolve null (vale o lucro mínimo único).
 */
class ProfitBands(bands: List<ProfitBand>) {

    val bands: List<ProfitBand> = bands.sortedWith(compareBy(nullsLast()) { it.upToKm })

    init {
        require(this.bands.isNotEmpty()) { "Informe ao menos uma faixa" }
        require(this.bands.count { it.upToKm == null } <= 1) { "Só uma faixa \"acima\"" }
        val limits = this.bands.mapNotNull { it.upToKm }
        require(limits.zipWithNext().all { (a, b) -> a < b }) { "Limites de km repetidos" }
    }

    /** Faixa da corrida com [totalKm] (busca + viagem), ou null se nenhuma cobre esse km. */
    fun forKm(totalKm: BigDecimal): ProfitBand? =
        bands.firstOrNull { it.upToKm == null || totalKm <= it.upToKm }

    /** Texto curto da faixa para o card: "até 4 km", "4 a 7 km", "acima de 7 km". */
    fun label(band: ProfitBand): String {
        val index = bands.indexOf(band)
        val previous = bands.getOrNull(index - 1)?.upToKm
        return when {
            band.upToKm == null && previous == null -> "qualquer km"
            band.upToKm == null -> "acima de ${km(previous!!)} km"
            previous == null -> "até ${km(band.upToKm)} km"
            else -> "${km(previous)} a ${km(band.upToKm)} km"
        }
    }

    companion object {
        /**
         * Valores iniciais, estimados pelo relatório de 05/11 a 02/12 (82 corridas, custo R$ 0,91/km):
         * - até 4 km: R$ 5,00 — corrida curta (~8–10 min). Com R$ 6,00 a contraproposta curta do
         *   inDrive subia R$ 1 e era recusada; R$ 5,00 ainda dá ~R$ 0,50/min.
         * - 4 a 7 km: R$ 6,00 — o mínimo de hoje (mediana do lucro aceito nessa faixa: ~R$ 8).
         * - acima de 7 km: R$ 7,50 — corrida longa prende ~20 min; acima de 7 km o R$ 2,00/km já
         *   costuma decidir, então a faixa só pesa perto do limite.
         */
        val DEFAULT = ProfitBands(
            listOf(
                ProfitBand(BigDecimal("4.0"), BigDecimal("5.00")),
                ProfitBand(BigDecimal("7.0"), BigDecimal("6.00")),
                ProfitBand(null, BigDecimal("7.50")),
            ),
        )

        private fun km(v: BigDecimal): String {
            val s = v.setScale(1, RoundingMode.HALF_UP)
            return if (s.stripTrailingZeros().scale() <= 0) s.setScale(0).toPlainString() else s.toPlainString().replace('.', ',')
        }
    }
}
