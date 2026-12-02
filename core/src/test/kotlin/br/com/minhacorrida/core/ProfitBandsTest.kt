package br.com.minhacorrida.core

import br.com.minhacorrida.core.model.OperatingCost
import br.com.minhacorrida.core.model.Platform
import br.com.minhacorrida.core.model.RideOffer
import br.com.minhacorrida.core.model.RideRating
import br.com.minhacorrida.core.usecase.CalculateRideMetricsUseCase
import br.com.minhacorrida.core.usecase.EvaluateRideUseCase
import br.com.minhacorrida.core.usecase.ProfitBand
import br.com.minhacorrida.core.usecase.ProfitBands
import br.com.minhacorrida.core.usecase.RideRules
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lucro mínimo por faixa de km (0.2.73). */
class ProfitBandsTest {

    private val bands = ProfitBands.DEFAULT // até 4 km R$ 5 · 4 a 7 km R$ 6 · acima R$ 7,50
    private val cost = OperatingCost(BigDecimal("6.39"), BigDecimal("10.4"), BigDecimal("0.30")) // ~0,91/km
    private val evaluate = EvaluateRideUseCase(CalculateRideMetricsUseCase())
    private val rules = RideRules(
        minValuePerKm = BigDecimal("2.00"),
        operatingCost = cost,
        inDriveFeePercent = BigDecimal("10"),
        minNetProfit = BigDecimal("6.00"),
        profitBands = bands,
    )

    private fun km(v: String) = BigDecimal(v)

    @Test
    fun `cada km cai na sua faixa e o limite e inclusive`() {
        assertEquals(BigDecimal("5.00"), bands.forKm(km("3.4"))!!.minProfit)
        assertEquals(BigDecimal("5.00"), bands.forKm(km("4.0"))!!.minProfit)
        assertEquals(BigDecimal("6.00"), bands.forKm(km("4.1"))!!.minProfit)
        assertEquals(BigDecimal("7.50"), bands.forKm(km("14.8"))!!.minProfit)
    }

    @Test
    fun `rotulos das faixas`() {
        assertEquals(listOf("até 4 km", "4 a 7 km", "acima de 7 km"), bands.bands.map(bands::label))
        val half = ProfitBands(listOf(ProfitBand(km("3.5"), BigDecimal.ONE)))
        assertEquals("até 3,5 km", half.label(half.bands.single()))
    }

    @Test
    fun `sem faixa acima o km maior usa o lucro unico`() {
        val onlyShort = ProfitBands(listOf(ProfitBand(km("4"), BigDecimal("5.00"))))
        assertNull(onlyShort.forKm(km("9")))
        val r = rules.copy(profitBands = onlyShort)
        assertEquals(BigDecimal("6.00"), r.minNetProfitFor(km("9")))
        assertEquals(BigDecimal("5.00"), r.minNetProfitFor(km("3")))
    }

    @Test
    fun `faixas invalidas sao recusadas`() {
        assertFailsWith<IllegalArgumentException> { ProfitBands(emptyList()) }
        assertFailsWith<IllegalArgumentException> {
            ProfitBands(listOf(ProfitBand(km("4"), BigDecimal.ONE), ProfitBand(km("4"), BigDecimal.TEN)))
        }
        assertFailsWith<IllegalArgumentException> {
            ProfitBands(listOf(ProfitBand(null, BigDecimal.ONE), ProfitBand(null, BigDecimal.TEN)))
        }
        assertFailsWith<IllegalArgumentException> { ProfitBand(km("4"), BigDecimal("-1")) }
    }

    @Test
    fun `corrida curta do inDrive - Min verde menor com a faixa de R$ 5`() {
        // 3,0 km (1,4 + 1,6): gasto ~R$ 2,74. Com R$ 6: (2,74+6)/0,9 = 9,71 → R$ 10.
        // Com a faixa R$ 5: (2,74+5)/0,9 = 8,60 → R$ 9 (contraproposta R$ 1 menor).
        val offer = RideOffer(Platform.INDRIVE, BigDecimal("12"), tripKm = km("1.6"), pickupKm = km("1.4"))
        val withBands = evaluate(offer, rules)
        val without = evaluate(offer, rules.copy(profitBands = null))
        assertEquals(BigDecimal("5.00"), withBands.minimum.minNetProfit)
        assertEquals("até 4 km", withBands.minimum.profitBand)
        assertTrue(withBands.minimum.greenFare < without.minimum.greenFare)
        assertNull(without.minimum.profitBand)
    }

    @Test
    fun `cor usa o lucro da faixa`() {
        // Uber R$ 8,50 em 3,0 km: lucro ~5,76 — amarelo com R$ 6 único, verde com a faixa de R$ 5.
        val offer = RideOffer(Platform.UBER, BigDecimal("8.50"), tripKm = km("2.0"), pickupKm = km("1.0"))
        assertEquals(RideRating.GOOD, evaluate(offer, rules).rating)
        assertEquals(RideRating.LOW_PROFIT, evaluate(offer, rules.copy(profitBands = null)).rating)
    }

    @Test
    fun `corrida longa pede o lucro da faixa acima`() {
        // Uber R$ 16 em 7,5 km: R$/km 2,13 ok; lucro ~9,17 ≥ 7,50 → verde, faixa "acima de 7 km".
        val offer = RideOffer(Platform.UBER, BigDecimal("16"), tripKm = km("5.5"), pickupKm = km("2.0"))
        val a = evaluate(offer, rules)
        assertEquals(RideRating.GOOD, a.rating)
        assertEquals(BigDecimal("7.50"), a.minimum.minNetProfit)
        assertEquals("acima de 7 km", a.minimum.profitBand)
    }
}
