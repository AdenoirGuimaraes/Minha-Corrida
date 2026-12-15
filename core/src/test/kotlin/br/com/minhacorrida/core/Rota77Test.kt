package br.com.minhacorrida.core

import br.com.minhacorrida.core.history.InMemoryRideHistoryRepository
import br.com.minhacorrida.core.history.RecordRideUseCase
import br.com.minhacorrida.core.model.OperatingCost
import br.com.minhacorrida.core.model.Platform
import br.com.minhacorrida.core.parser.Rota77OfferParser
import br.com.minhacorrida.core.port.NoOpLogger
import br.com.minhacorrida.core.reading.ReadingPriorityPolicy
import br.com.minhacorrida.core.reading.ReadingTarget
import br.com.minhacorrida.core.reading.WindowSnapshot
import br.com.minhacorrida.core.usecase.CalculateRideMetricsUseCase
import br.com.minhacorrida.core.usecase.EvaluateRideUseCase
import br.com.minhacorrida.core.usecase.RideLifecycleEvent
import br.com.minhacorrida.core.usecase.RideLifecycleUseCase
import br.com.minhacorrida.core.usecase.RideRules
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Rota 77: textos dos prints de 06/12 (OS 801566697, Gisele, R$ 13,00, 2,58 + 2,86 km). */
class Rota77Test {

    private val parser = Rota77OfferParser()

    /** 1. Chamada por cima do Waze. */
    private val callOverlay = listOf(
        "GETHAL", "VILA MARIZA", "SANTA MARIA", "PENHA", "Google",
        "R$ 13,00", "R$ 2,39/km", "1.1x", "4,9",
        "(2,58 km) R. Donato Caetano Machado, 1123  - Penha",
        "6 min (2,86 km) Paróquia Nossa Senhora do Ros, Av. Luiz de Camões, 209 - Coral, Lages",
        "77 PromoX - Econômico", "Dinheiro", "Recusar", "Aceitar", "1s", "OS 801566697",
    )

    /** 2. Chamada com o Rota 77 aberto (textos em nós separados). */
    private val callForeground = listOf(
        "Ver rota", "R$ 13,00", "R$ 2,39 por km", "4,9", "1.1x",
        "Embarque  - (2,58 km)", "R. Donato Caetano Machado, 1123", "- Penha",
        "Destino - (2,86 km)6 min", "Paróquia Nossa Senhora do Ros, Av. Luiz de Camões, 209 - Coral, Lages",
        "77 PromoX - Econômico", "Dinheiro", "Recusar", "Aceitar", "5", "#801566697",
    )

    /** 3. Aba Pendentes. */
    private val pending = listOf(
        "Disp. (0)", "Pend. (1)", "Prog. (0)", "77 PromoX - Econômico", "1.1x", "Dinheiro", "R$ 13,00",
        "Embarque (2,54 km) R. Donato Caetano Machado, 1123  - Penha",
        "Destino 6 min (2,86 km) Paróquia Nossa Senhora do Ros, Av. Luiz de Camões, 209 - Coral, Lages",
        "OS: 801566697", "Mapa", "Conectado", "Corridas",
    )

    /** 5–7. Corrida aceita. */
    private fun rideScreen(title: String, button: String) = listOf(
        title, "R. Donato Caetano Machado, 1123 - Penha", "Ir", "Detalhes da rota", "Rota77 - Lages-SC",
        "Gisele", "122 corridas", "Informações da corrida", "Pedido às 17:51hs", "OS: 801566697",
        "Dinheiro", "Total", "R$ 16,20", "Categoria", "77 PromoX - Econômico",
        "Percurso com passageiro", "2,86 km", "Tarifa dinâmica", "1.1x", button,
    )

    @Test
    fun `chamada por cima de outro app`() {
        val offer = assertNotNull(parser.parse(callOverlay))
        assertEquals(Platform.ROTA77, offer.platform)
        assertEquals(BigDecimal("13.00"), offer.fare)
        assertEquals(BigDecimal("2.58"), offer.pickupKm)
        assertEquals(BigDecimal("2.86"), offer.tripKm)
        assertEquals(6, offer.tripMinutes)
        assertEquals(BigDecimal("4.9"), offer.passengerRating)
        assertEquals("801566697", offer.rideId)
        assertEquals("Coral", offer.destination?.neighborhood)
        assertEquals("Lages", offer.destination?.city)
    }

    @Test
    fun `chamada com o app aberto e na aba pendentes`() {
        val open = assertNotNull(parser.parse(callForeground))
        assertEquals(BigDecimal("13.00"), open.fare)
        assertEquals(BigDecimal("2.58"), open.pickupKm)
        assertEquals(BigDecimal("2.86"), open.tripKm)
        assertEquals(6, open.tripMinutes)
        assertEquals("801566697", open.rideId)
        assertEquals("Coral", open.destination?.neighborhood)

        val list = assertNotNull(parser.parse(pending))
        assertEquals(BigDecimal("2.54"), list.pickupKm)
        assertEquals("801566697", list.rideId)
        // Mesma OS com a busca diminuindo: mesma corrida (não reabre o card nem repete a voz).
        assertTrue(list.sameRideAs(open))
    }

    @Test
    fun `R$ por km igual ao do app e sem taxa descontada`() {
        val evaluate = EvaluateRideUseCase(CalculateRideMetricsUseCase())
        val a = evaluate(parser.parse(callOverlay)!!, RideRules(BigDecimal("2.00"), inDriveFeePercent = BigDecimal("10")))
        assertEquals(BigDecimal("2.39"), a.metrics.valuePerKm)
    }

    @Test
    fun `telas da corrida aceita nao viram oferta`() {
        assertNull(parser.parse(rideScreen("Vá até Gisele", "Cheguei ao local")))
        assertNull(parser.parse(listOf("Resumo", "Valor a ser cobrado", "R$ 16,20", "Finalizar corrida")))
    }

    @Test
    fun `corrida aceita e concluida pela OS`() {
        val repo = InMemoryRideHistoryRepository()
        var now = 1_000_000L
        val settings = Fixtures.FakeSettings(cost = OperatingCost(BigDecimal("6.39"), BigDecimal("10.4"), BigDecimal("0.30")))
        val evaluate = EvaluateRideUseCase(CalculateRideMetricsUseCase())
        val lifecycle = RideLifecycleUseCase(
            evaluate, settings, RecordRideUseCase(repo, settings, NoOpLogger) { now }, repo, NoOpLogger,
        ) { now }
        val rules = RideRules(BigDecimal("2.00"), operatingCost = settings.cost)

        // Chamada vista, foi para os Pendentes e aceita 3 min depois.
        lifecycle.onOffer(evaluate(parser.parse(callOverlay)!!, rules))
        assertNull(lifecycle.onScreen(Platform.ROTA77, pending))
        now += 3 * 60_000L
        val confirmed = lifecycle.onScreen(Platform.ROTA77, rideScreen("Vá até Gisele", "Cheguei ao local"))
        assertIs<RideLifecycleEvent.Confirmed>(confirmed)
        assertEquals(0, BigDecimal("13.00").compareTo(confirmed.record.fare))
        // Mesma OS nas telas seguintes: não grava de novo.
        assertNull(lifecycle.onScreen(Platform.ROTA77, rideScreen("Aguarde o passageiro", "Iniciar corrida")))
        assertNull(lifecycle.onScreen(Platform.ROTA77, rideScreen("Vá até o destino", "Finalizar e cobrar") + "Finalize para ver o valor a ser cobrado"))
        // Resumo depois de "Finalizar e cobrar": realizada.
        val done = lifecycle.onScreen(Platform.ROTA77, listOf("Vá até o destino", "Resumo", "Valor a ser cobrado", "R$ 16,20", "Pagamento", "Dinheiro", "Finalizar corrida"))
        assertIs<RideLifecycleEvent.Completed>(done)
        assertTrue(repo.between(0, Long.MAX_VALUE).single().done)
    }

    @Test
    fun `chamada lida de outra OS nao vira a corrida aceita`() {
        val repo = InMemoryRideHistoryRepository()
        val settings = Fixtures.FakeSettings()
        val evaluate = EvaluateRideUseCase(CalculateRideMetricsUseCase())
        val lifecycle = RideLifecycleUseCase(
            evaluate, settings, RecordRideUseCase(repo, settings, NoOpLogger) { 0L }, repo, NoOpLogger,
        ) { 0L }
        val other = parser.parse(callOverlay.map { it.replace("801566697", "801000001") })!!
        lifecycle.onOffer(evaluate(other, RideRules(BigDecimal("2.00"))))
        assertIs<RideLifecycleEvent.ConfirmedWithoutOffer>(lifecycle.onScreen(Platform.ROTA77, rideScreen("Vá até Gisele", "Cheguei ao local")))
        assertTrue(repo.between(0, Long.MAX_VALUE).isEmpty())
    }

    @Test
    fun `chamada do Rota 77 por cima do Waze e lida`() {
        val policy = ReadingPriorityPolicy()
        val windows = listOf(
            WindowSnapshot("com.waze", isActive = true, isApplication = true, left = 0, top = 0, right = 1080, bottom = 2340),
            WindowSnapshot("br.com.rota77.taxi.drivermachine", isActive = false, isApplication = true, left = 0, top = 0, right = 1080, bottom = 2340),
        )
        val target = assertNotNull(policy.choose(windows, 1080, 2340))
        assertEquals("br.com.rota77.taxi.drivermachine", target.packageName)
        assertEquals(ReadingTarget.Source.FOREGROUND, target.source)
        // Desligado nas configurações: não lê.
        assertNull(policy.choose(windows, 1080, 2340, enabledPlatforms = setOf(Platform.UBER, Platform.INDRIVE)))
    }

    /** 15/12 18:08:56: chamada por cima do inDrive, busca em metros e com parada (OS 806438102). */
    private val callWithStopInMeters = listOf(
        "Ver rota", "R$ 21,66", "R$ 3,16 por km", "5,0", "1.3x", "Embarque", "- (513m)",
        "R. Benjamin Constant, 234  - Centro", "1º destino", "R. Nelson Carneiro Borges, 215 - São Luiz, Lages",
        "Último destino - (6,35 km)", "16 min", "R. João Batista Tezza, 1546 - Copacabana, Lages",
        "77 PromoX - Econômico", "Dinheiro", "Recusar", "Aceitar", "8", "#806438102",
    )

    @Test
    fun `chamada com busca em metros e parada e lida`() {
        val offer = assertNotNull(parser.parse(callWithStopInMeters))
        assertEquals(BigDecimal("21.66"), offer.fare)
        assertEquals(0, BigDecimal("0.513").compareTo(offer.pickupKm))
        assertEquals(BigDecimal("6.35"), offer.tripKm)
        assertEquals(16, offer.tripMinutes)
        assertEquals("806438102", offer.rideId)
        assertEquals("Copacabana", offer.destination?.neighborhood)
        // Mesmo R$/km que o Rota 77 mostra: 21,66 ÷ (0,513 + 6,35) = 3,16.
        val perKm = offer.fare.divide(offer.pickupKm!!.add(offer.tripKm), 2, java.math.RoundingMode.HALF_UP)
        assertEquals(BigDecimal("3.16"), perKm)
    }
}
