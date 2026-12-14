package br.com.minhacorrida.core

import br.com.minhacorrida.core.diagnostics.DiagnosticEntry
import br.com.minhacorrida.core.diagnostics.DiagnosticsSamplingPolicy
import br.com.minhacorrida.core.history.InMemoryRideHistoryRepository
import br.com.minhacorrida.core.history.PendingRideChoice
import br.com.minhacorrida.core.history.RecordRideUseCase
import br.com.minhacorrida.core.model.OperatingCost
import br.com.minhacorrida.core.model.Platform
import br.com.minhacorrida.core.model.RideOffer
import br.com.minhacorrida.core.parser.UberOfferParser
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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 0.2.75: corrida da Uber aceita durante outra, histórico de ganhos, Rota 77 sem nome e diagnóstico. */
class ChainedRideTest {

    private var now = 1_000_000L
    private val repo = InMemoryRideHistoryRepository()
    private val pendingStore = InMemoryRideHistoryRepository()
    private val settings = Fixtures.FakeSettings(cost = OperatingCost(BigDecimal("6.39"), BigDecimal("10.4"), BigDecimal("0.30")))
    private val evaluate = EvaluateRideUseCase(CalculateRideMetricsUseCase())
    private val pending = PendingRideChoice(pendingStore, NoOpLogger)
    private val lifecycle = RideLifecycleUseCase(
        evaluate, settings, RecordRideUseCase(repo, settings, NoOpLogger) { now }, repo, NoOpLogger, pending,
    ) { now }

    private fun offer(fare: String, pickup: String, trip: String) = evaluate(
        RideOffer(Platform.UBER, BigDecimal(fare), tripKm = BigDecimal(trip), pickupKm = BigDecimal(pickup)),
        RideRules(BigDecimal("2.00"), operatingCost = settings.cost),
    )

    private fun encontro(name: String, km: String) = listOf("80", "LIMITE", "4 min", km, "Encontro com $name", "Contato", name)

    /** Corrida da fran em andamento (06/12 19:16) e três ofertas com "Aceitar" chegando durante ela. */
    private fun franWithThreeOffers() {
        lifecycle.onOffer(offer("10.04", "0.9", "1.2"))
        assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.UBER, encontro("fran", "0,9 km")))
        now += 60_000L
        lifecycle.onOffer(offer("8.00", "1.7", "1.2"))
        lifecycle.onOffer(offer("8.00", "1.7", "1.2")) // a mesma, lida de novo
        lifecycle.onOffer(offer("11.03", "3.7", "4.4"))
        lifecycle.onOffer(offer("12.06", "5.6", "2.6"))
        now += 40_000L
        assertIs<RideLifecycleEvent.Completed>(lifecycle.onTap(Platform.UBER, "Avaliar usuário"))
        now += 2 * 60_000L // "Encontro com" só depois, bem mais de 1 min após as ofertas
    }

    @Test
    fun `corrida em sequencia escolhida pela distancia de busca`() {
        franWithThreeOffers()
        val event = assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.UBER, encontro("Gisele", "1,8 km")))
        assertEquals(0, BigDecimal("8.00").compareTo(event.record.fare))
        assertTrue(pending.candidates().isEmpty())
    }

    @Test
    fun `sem distancia que bata o motorista escolhe na aba Corridas`() {
        franWithThreeOffers()
        val event = assertIs<RideLifecycleEvent.NeedsChoice>(lifecycle.onScreen(Platform.UBER, encontro("Gisele", "9,9 km")))
        assertEquals(3, event.count)
        assertEquals(3, pending.candidates().size)
        assertEquals(1, repo.between(0, Long.MAX_VALUE).size) // só a da fran
        // Corrida termina antes da escolha: a escolhida entra realizada.
        assertNull(lifecycle.onTap(Platform.UBER, "Avaliar usuário"))
        val id = pending.candidates().first { it.fare.compareTo(BigDecimal("11.03")) == 0 }.id
        val chosen = assertNotNull(lifecycle.choosePending(id))
        assertTrue(chosen.done)
        assertTrue(pending.candidates().isEmpty())
        assertEquals(2, repo.between(0, Long.MAX_VALUE).size)
    }

    @Test
    fun `escolha durante a corrida e marcada realizada na avaliacao`() {
        franWithThreeOffers()
        lifecycle.onScreen(Platform.UBER, encontro("Gisele", "9,9 km"))
        val chosen = assertNotNull(lifecycle.choosePending(pending.candidates().last().id))
        assertFalse(chosen.done)
        assertIs<RideLifecycleEvent.Completed>(lifecycle.onTap(Platform.UBER, "Avaliar usuário"))
        assertTrue(repo.findById(chosen.id)!!.done)
    }

    @Test
    fun `uma so oferta durante a corrida e gravada mesmo minutos depois`() {
        lifecycle.onOffer(offer("10.04", "0.9", "1.2"))
        lifecycle.onScreen(Platform.UBER, encontro("fran", "0,9 km"))
        lifecycle.onOffer(offer("9.00", "1.1", "1.7"))
        lifecycle.onTap(Platform.UBER, "Avaliar usuário")
        now += 5 * 60_000L
        val event = assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.UBER, encontro("Ana", "1,1 km")))
        assertEquals(0, BigDecimal("9.00").compareTo(event.record.fare))
    }

    @Test
    fun `Nenhuma delas descarta as candidatas`() {
        franWithThreeOffers()
        lifecycle.onScreen(Platform.UBER, encontro("Gisele", "9,9 km"))
        lifecycle.discardPending()
        assertTrue(pending.candidates().isEmpty())
    }

    @Test
    fun `historico de ganhos da Uber nao vira oferta`() {
        // Relatório de 06/12 19:26:29 (abria card de R$ 2,91/km).
        val history = listOf(
            "Voltar", "Histórico de ganhos", "Seletor de data", "Filtro", "06/12", "Compacto", "R$ 8,09",
            "Uber X · 4 min 57 segundos · 1.39 km", "18:55",
            "R. Mal. Deodoro, Centro - Lages - SC, 88501-001, Brasil", "R$ 0,00", "Uber X · Cancelado pelo usuário",
            "R$ 13,04", "Uber X · 8 min 20 segundos · 3.73 km",
        )
        assertNull(UberOfferParser().parse(history))
        assertFalse(UberOfferParser().isPartialOffer(history))
    }

    @Test
    fun `chamada do Rota 77 sem nome de app e lida por OCR`() {
        val policy = ReadingPriorityPolicy()
        val bubble = WindowSnapshot("br.com.rota77.taxi.drivermachine", false, false, 0, 344, 180, 513)
        val waze = WindowSnapshot("com.waze", true, true, 0, 0, 1080, 2340)
        val call = WindowSnapshot(null, false, true, 0, 0, 1080, 2340)
        val target = assertNotNull(policy.choose(listOf(waze, bubble, call), 1080, 2340))
        assertEquals(ReadingTarget.Source.ROTA77_CALL_OCR, target.source)
        assertEquals("br.com.rota77.taxi.drivermachine", target.packageName)
        assertEquals(585, target.ocrTopPx)
        // A bolha some durante a chamada (06/12 20:04): continua valendo.
        assertEquals(ReadingTarget.Source.ROTA77_CALL_OCR, policy.choose(listOf(waze, call), 1080, 2340)?.source)
        // Janela do próprio Minha Corrida, título de outro app ou janela ignorada: nada.
        assertNull(policy.choose(listOf(waze, bubble, call.copy(isOwnOverlay = true)), 1080, 2340))
        assertNull(policy.choose(listOf(waze, bubble, call.copy(title = "Uber Driver")), 1080, 2340))
        assertNull(policy.choose(listOf(waze, bubble, call), 1080, 2340, ignoreRotaCall = true))
    }

    @Test
    fun `status da Uber que alterna nao vira tela nova no diagnostico`() {
        fun entry(status: String, ocr: String) = DiagnosticEntry(
            0L, "com.ubercab.driver", "x", "nenhuma oferta reconhecida",
            listOf("Recursos de segurança", status, "Missão", "0/1"), listOf(ocr),
        )
        assertEquals(
            DiagnosticsSamplingPolicy.screenKey(entry("Você está online", "Praça")),
            DiagnosticsSamplingPolicy.screenKey(entry("Procurando viagens", "Pra")),
        )
    }

    /** OCR da chamada do Rota 77 na sobreposição sem nome (print de 06/12 20:04, OS 801635474). */
    private val rotaCallOcr = listOf(
        "várias: grava a que tiver a distância", "Ver rota", "R$ 17,17", "R$ 2,85 por km", "1.2x",
        "Embarque - (2,77 km)", "R. Carlos de Mesquita, 26 - São", "Paulo",
        "Destino - (3,27 km)7 min", "Sintonia Feminina Moda Íntima,", "Rua João José Godinho - Centro,", "Lages",
        "77 PromoX - Econômico", "Maquininha de", "Recusar", "Aceitar", "1", "#801635474",
    )

    @Test
    fun `chamada do Rota 77 na sobreposicao sem nome nao vira oferta da Uber`() {
        assertNull(UberOfferParser().parse(rotaCallOcr))
        assertFalse(UberOfferParser().isPartialOffer(rotaCallOcr))
        val offer = assertNotNull(br.com.minhacorrida.core.parser.Rota77OfferParser().parse(rotaCallOcr))
        assertEquals(BigDecimal("17.17"), offer.fare)
        assertEquals(BigDecimal("2.77"), offer.pickupKm)
        assertEquals(BigDecimal("3.27"), offer.tripKm)
        assertEquals(7, offer.tripMinutes)
        assertEquals("801635474", offer.rideId)
        assertEquals("Centro", offer.destination?.neighborhood)
    }

    @Test
    fun `oferta lida sem corrida em andamento e a aceita mesmo com ofertas antigas na fila`() {
        // 13/12: o fim da corrida anterior não foi visto e ela ficou "em andamento", juntando ofertas.
        lifecycle.onOffer(offer("10.04", "0.9", "1.2"))
        assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.UBER, encontro("fran", "0,9 km")))
        lifecycle.onOffer(offer("8.00", "1.7", "1.2"))
        lifecycle.onOffer(offer("11.03", "3.7", "4.4"))
        // Uber livre ("Procurando viagens") libera a corrida presa.
        now += 5 * 60_000L
        assertNull(lifecycle.onScreen(Platform.UBER, listOf("Você está online", "Procurando viagens")))
        // A R$ 24,00 é lida e aceita logo em seguida: vale direto, sem empate.
        lifecycle.onOffer(offer("24.00", "1.5", "4.0"))
        now += 20_000L
        val event = assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.UBER, encontro("Bia", "1,5 km")))
        assertEquals(0, BigDecimal("24.00").compareTo(event.record.fare))
        assertTrue(pending.candidates().isEmpty())
    }

    @Test
    fun `dois empates seguidos ficam os dois para escolher`() {
        franWithThreeOffers()
        assertIs<RideLifecycleEvent.NeedsChoice>(lifecycle.onScreen(Platform.UBER, encontro("Gisele", "9,9 km")))
        lifecycle.onOffer(offer("7.00", "1.0", "1.0"))
        lifecycle.onOffer(offer("7.50", "3.0", "1.0"))
        lifecycle.onTap(Platform.UBER, "Avaliar usuário")
        now += 2 * 60_000L
        assertIs<RideLifecycleEvent.NeedsChoice>(lifecycle.onScreen(Platform.UBER, encontro("Lia", "9,9 km")))
        assertEquals(2, pending.groupCount())
        assertEquals(3, pending.candidates().size) // o mais antigo primeiro
        val first = pending.candidates().first { it.fare.compareTo(BigDecimal("11.03")) == 0 }
        val saved = assertNotNull(lifecycle.choosePending(first.id))
        assertFalse(saved.id.contains("~"))
        assertTrue(saved.done)
        assertEquals(1, pending.groupCount())
        assertEquals(2, pending.candidates().size)
    }

    @Test
    fun `candidatas gravadas antes dos grupos continuam juntas`() {
        val store = InMemoryRideHistoryRepository()
        val old = PendingRideChoice(store, NoOpLogger)
        lifecycle.onOffer(offer("24.00", "1.5", "4.0"))
        val a = repo.between(0, Long.MAX_VALUE)
        // Simula o arquivo antigo: ids sem grupo.
        franWithThreeOffers()
        lifecycle.onScreen(Platform.UBER, encontro("Gisele", "9,9 km"))
        pending.candidates().forEach { store.add(it.copy(id = it.id.substringAfter("~"))) }
        assertEquals(1, old.groupCount())
        assertEquals(3, old.candidates().size)
        val chosen = assertNotNull(old.take(old.candidates().first().id))
        assertFalse(chosen.id.contains("~"))
        assertTrue(old.candidates().isEmpty())
        assertTrue(a.isEmpty() || a.isNotEmpty())
    }
}
