package br.com.minhacorrida.core

import br.com.minhacorrida.core.history.InMemoryRideHistoryRepository
import br.com.minhacorrida.core.history.RecordRideUseCase
import br.com.minhacorrida.core.model.OperatingCost
import br.com.minhacorrida.core.model.Platform
import br.com.minhacorrida.core.model.RideOffer
import br.com.minhacorrida.core.port.NoOpLogger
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Textos reais dos relatórios de diagnóstico de 09/11 (inDrive 18:26–18:43, Uber 18:49–19:00). */
class RideLifecycleUseCaseTest {
    private var now = 1_794_000_000_000L
    private val repo = InMemoryRideHistoryRepository()
    private val settings = Fixtures.FakeSettings(
        min = BigDecimal("2.00"),
        cost = OperatingCost(BigDecimal("6.30"), BigDecimal("10.5"), BigDecimal("0.25")),
        inDriveFee = BigDecimal("10"),
    )
    private val evaluate = EvaluateRideUseCase(CalculateRideMetricsUseCase())
    private val lifecycle = RideLifecycleUseCase(
        evaluate, settings, RecordRideUseCase(repo, settings, NoOpLogger) { now }, repo, NoOpLogger,
    ) { now }

    private fun rules() = RideRules(BigDecimal("2.00"), operatingCost = settings.cost, inDriveFeePercent = settings.inDriveFee)
    private fun offer(platform: Platform, fare: String, pickup: String, trip: String) =
        evaluate(RideOffer(platform, BigDecimal(fare), tripKm = BigDecimal(trip), pickupKm = BigDecimal(pickup)), rules())

    private fun rides() = repo.between(0, Long.MAX_VALUE)

    // ---- inDrive: Jana, pedido R$ 10,50, contraproposta R$ 13 aceita ----

    private val janaPedido = offer(Platform.INDRIVE, "10.50", "1.2", "3.3")
    private val oferecendo = listOf("Oferecendo sua tarifa R$ 13. Aguarde a resposta", "Jana", "4.95", "R$ 10,50", "Preço justo")
    private val indoBuscar = listOf(
        "Navegar", "Embarque em ~3 min", "Ponto de embarque", "Rua Célio Batista de Castro 95 (Santa Helena)",
        "Jana", "4.95 (534)", "R$ 13 · Dinheiro", "Ponto de destino", "Unifacvest (Avenida Marechal Floriano - Centro, Lages - SC)", "Estou aqui",
    )
    private val esperando = listOf("Tempo de espera 04:58", "O passageiro foi notificado", "Jana", "R$ 13 · Dinheiro", "Começar a corrida")
    private val emViagem = listOf("Chegada em ~5 min", "R$ 13 · Dinheiro", "Jana", "Concluir corrida")
    private val pergunta = listOf("A viagem foi concluída?", "Jana", "R$ 13 · Dinheiro", "Sim, concluir", "Não, continuar")
    private val avaliacao = listOf("Você está R$ 13 mais perto de atingir seu plano de renda diária", "Avalie seu passageiro", "Fechar")

    @Test
    fun `inDrive grava so quando o passageiro aceita, com o valor da contraproposta, e conclui no fim`() {
        lifecycle.onOffer(janaPedido)
        assertIs<RideLifecycleEvent.CounterOfferSent>(lifecycle.onScreen(Platform.INDRIVE, oferecendo))
        assertTrue(rides().isEmpty()) // aguardando o passageiro: nada gravado

        val confirmed = assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.INDRIVE, indoBuscar)).record
        assertEquals("13.00", confirmed.fare.toPlainString())
        assertEquals("10.50", confirmed.originalFare!!.toPlainString())
        assertEquals("11.70", confirmed.netFare.toPlainString()) // 13 − 10%
        assertFalse(confirmed.done)

        // Telas seguintes da mesma corrida não gravam de novo.
        assertNull(lifecycle.onScreen(Platform.INDRIVE, esperando))
        assertNull(lifecycle.onScreen(Platform.INDRIVE, emViagem))
        assertNull(lifecycle.onScreen(Platform.INDRIVE, pergunta))
        assertEquals(1, rides().size)

        assertIs<RideLifecycleEvent.Completed>(lifecycle.onScreen(Platform.INDRIVE, avaliacao))
        assertTrue(rides().single().done)
    }

    @Test
    fun `inDrive contraproposta nao aceita nao grava (Vitoria, 18h28)`() {
        lifecycle.onOffer(offer(Platform.INDRIVE, "7.50", "1.3", "3.6"))
        lifecycle.onScreen(Platform.INDRIVE, listOf("Oferecendo sua tarifa R$ 13. Aguarde a resposta", "Vitória jagelski"))
        lifecycle.onScreen(Platform.INDRIVE, listOf("Opções", "Igor", "R$ 12,50", "Pedidos de viagem"))
        assertTrue(rides().isEmpty())
    }

    @Test
    fun `inDrive vermelho aceito tambem e gravado (decisao do motorista)`() {
        lifecycle.onOffer(offer(Platform.INDRIVE, "7.00", "3.0", "2.9"))
        val saved = assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.INDRIVE, indoBuscar.map {
            if (it.startsWith("R$")) "R$ 7 · PIX" else it
        })).record
        assertFalse(saved.good)
    }

    @Test
    fun `confirmacao sem pedido lido nao grava e nao insiste`() {
        assertIs<RideLifecycleEvent.ConfirmedWithoutOffer>(lifecycle.onScreen(Platform.INDRIVE, indoBuscar))
        assertNull(lifecycle.onScreen(Platform.INDRIVE, esperando))
        assertTrue(rides().isEmpty())
    }

    // ---- Uber: Fernanda, R$ 7,24 em 1,5 + 1,3 km ----

    private val fernanda = offer(Platform.UBER, "7.24", "1.5", "1.3")
    private val uberIndoBuscar = listOf(
        "60", "LIMITE", "Recursos de segurança", "Navegar", "Não é possível ficar offline", "Preferências",
        "4 min", "1,5 km", "Encontro com Fernanda", "Conteúdo", "Contato", "Fernanda", "Ícone", "Entrega", "•  UberX",
    )
    private val uberEmViagem = listOf("Destino de Fernanda", "Fernanda", "Registro de viagens")
    private val uberAvaliacao = listOf("Registro de viagens", "Como foi a viagem?", "Fernanda", "Avaliar usuário")

    @Test
    fun `Uber grava ao aparecer Encontro com e conclui na avaliacao`() {
        lifecycle.onOffer(fernanda)
        val saved = assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.UBER, uberIndoBuscar)).record
        assertEquals("7.24", saved.fare.toPlainString())
        assertEquals(Platform.UBER, saved.platform)

        // Ofertas que chegam durante a corrida (R$ 9,96; R$ 12,13…) não são gravadas.
        lifecycle.onOffer(offer(Platform.UBER, "9.96", "5.7", "4.3"))
        assertNull(lifecycle.onScreen(Platform.UBER, uberIndoBuscar))
        assertNull(lifecycle.onScreen(Platform.UBER, uberEmViagem))
        assertEquals(1, rides().size)

        assertIs<RideLifecycleEvent.Completed>(lifecycle.onScreen(Platform.UBER, uberAvaliacao))
        assertTrue(rides().single().done)
    }

    @Test
    fun `Uber oferta so mostrada (sem Encontro com) nao grava`() {
        lifecycle.onOffer(offer(Platform.UBER, "12.13", "6.2", "5.9"))
        lifecycle.onScreen(Platform.UBER, listOf("Você está online", "Procurando viagens", "Missão"))
        assertTrue(rides().isEmpty())
    }

    @Test
    fun `Uber texto do OCR com lixo antes ainda confirma`() {
        lifecycle.onOffer(fernanda)
        assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.UBER, listOf("Oo Encontro com Fernanda")))
    }

    @Test
    fun `pedido antigo (mais de 10 min) nao vale para a confirmacao`() {
        lifecycle.onOffer(fernanda)
        now += 11 * 60_000L
        assertIs<RideLifecycleEvent.ConfirmedWithoutOffer>(lifecycle.onScreen(Platform.UBER, uberIndoBuscar))
        assertTrue(rides().isEmpty())
    }

    @Test
    fun `pedido de 16-11 - fim da Uber reconhecido mesmo com lixo do OCR ou frase completa`() {
        listOf(
            listOf("Oo Como foi a viagem?"),
            listOf("Como foi a viagem com Fernanda?"),
            listOf("Como foi sua viagem?"),
            listOf("Fernanda", "Avaliar passageiro"),
            listOf("Avalie o usuário"),
        ).forEachIndexed { i, screen ->
            // Uma oferta diferente por rodada (a mesma corrida não é gravada duas vezes).
            lifecycle.onOffer(offer(Platform.UBER, "${10 + i}.00", "1.5", "1.3"))
            assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.UBER, uberIndoBuscar))
            assertIs<RideLifecycleEvent.Completed>(lifecycle.onScreen(Platform.UBER, screen), "não reconheceu: $screen")
        }
        // Tela de corrida comum não conclui.
        lifecycle.onOffer(offer(Platform.UBER, "20.00", "1.5", "1.3"))
        lifecycle.onScreen(Platform.UBER, uberIndoBuscar)
        assertNull(lifecycle.onScreen(Platform.UBER, uberEmViagem))
    }

    @Test
    fun `Uber 19-11 20h23 - oferta recusada minutos antes nao vira a corrida aceita`() {
        // R$ 18,08 (3,9 + 9,2 km) lida e recusada; a aceita (R$ 14,01) não foi lida.
        lifecycle.onOffer(offer(Platform.UBER, "18.08", "3.9", "9.2"))
        now += 2 * 60_000L
        assertIs<RideLifecycleEvent.ConfirmedWithoutOffer>(lifecycle.onScreen(Platform.UBER, uberIndoBuscar))
        assertTrue(rides().isEmpty())
    }

    @Test
    fun `Uber oferta lida segundos antes do Encontro com continua valendo`() {
        lifecycle.onOffer(fernanda)
        now += 40_000L
        assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.UBER, uberIndoBuscar))
    }

    @Test
    fun `inDrive mantem 10 min entre o pedido e o aceite do passageiro`() {
        lifecycle.onOffer(janaPedido)
        now += 5 * 60_000L
        assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.INDRIVE, indoBuscar))
    }

    @Test
    fun `Uber corrida em dinheiro 19-11 conclui no pagamento`() {
        val pagamento = listOf("o Dinheiro", "Quanto você recebeu em dinheiro?", "Outro valor", "R$ 3,70")
        val concluir = listOf("R$ 3,70", "Deslize para recolher o pagamento em dinheiro", "Concluir pagamento")
        listOf(pagamento, concluir).forEachIndexed { i, screen ->
            lifecycle.onOffer(offer(Platform.UBER, "${12 + i}.00", "1.0", "2.0"))
            assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.UBER, uberIndoBuscar))
            assertIs<RideLifecycleEvent.Completed>(lifecycle.onScreen(Platform.UBER, screen))
        }
        assertTrue(rides().all { it.done })
        // "Coletar pagamento" aparece durante a viagem: não conclui.
        lifecycle.onOffer(offer(Platform.UBER, "20.00", "1.0", "2.0"))
        lifecycle.onScreen(Platform.UBER, uberIndoBuscar)
        assertNull(lifecycle.onScreen(Platform.UBER, uberEmViagem + "Coletar pagamento"))
    }

    @Test
    fun `toque em Avaliar usuario conclui e outros toques nao`() {
        lifecycle.onOffer(fernanda)
        lifecycle.onScreen(Platform.UBER, uberIndoBuscar)
        assertNull(lifecycle.onTap(Platform.UBER, "Tenho interesse"))
        assertIs<RideLifecycleEvent.Completed>(lifecycle.onTap(Platform.UBER, "Avaliar usuário"))
        assertTrue(rides().single().done)
        // Sem corrida em andamento, o toque não faz nada.
        assertNull(lifecycle.onTap(Platform.UBER, "Avaliar usuário"))
    }

    @Test
    fun `contraproposta repetida na tela so avisa uma vez`() {
        lifecycle.onOffer(janaPedido)
        assertIs<RideLifecycleEvent.CounterOfferSent>(lifecycle.onScreen(Platform.INDRIVE, oferecendo))
        assertNull(lifecycle.onScreen(Platform.INDRIVE, oferecendo))
        val outra = listOf("Oferecendo sua tarifa R$ 15. Aguarde a resposta", "Jana")
        assertIs<RideLifecycleEvent.CounterOfferSent>(lifecycle.onScreen(Platform.INDRIVE, outra))
    }

    // Telas reais de 22/11 (corrida R$ 34 · PIX da Debora).
    private val deboraIndoBuscar = listOf(
        "Cancelar viagem", "Mapa do Google", "13:58", "Navegar", "Safety Icon", "Debora", "5.0", "(224)",
        "Moradas Lages (Rua 31 de Março - Guarujá, Lages - SC)", "Rua Miguel de Oliveira (Vila Nova, Lages - SC)",
        "PIX", "Ligar", "R$ 34 · PIX", "Estou aqui",
    )

    @Test
    fun `inDrive 22-11 corrida anterior sem avaliacao nao bloqueia a seguinte`() {
        lifecycle.onOffer(janaPedido)
        assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.INDRIVE, indoBuscar))
        // Avaliação da Jana não foi vista. Próxima corrida:
        now += 30 * 60_000L
        lifecycle.onOffer(offer(Platform.INDRIVE, "26.00", "1.0", "4.1"))
        val event = lifecycle.onScreen(Platform.INDRIVE, deboraIndoBuscar)
        assertIs<RideLifecycleEvent.Confirmed>(event)
        assertEquals(0, BigDecimal("34").compareTo(event.record.fare))
        // A avaliação da Debora marca a corrida dela, não a da Jana.
        assertIs<RideLifecycleEvent.Completed>(lifecycle.onScreen(Platform.INDRIVE, listOf("Avalie seu passageiro", "Fechar")))
        val (jana, debora) = rides().sortedBy { it.timestampMillis }
        assertFalse(jana.done)
        assertTrue(debora.done)
    }

    @Test
    fun `inDrive contraproposta nova libera corrida anterior com o mesmo valor`() {
        lifecycle.onOffer(janaPedido)
        lifecycle.onScreen(Platform.INDRIVE, indoBuscar)
        now += 20 * 60_000L
        lifecycle.onOffer(janaPedido)
        lifecycle.onScreen(Platform.INDRIVE, oferecendo)
        assertIs<RideLifecycleEvent.Confirmed>(lifecycle.onScreen(Platform.INDRIVE, indoBuscar))
        assertEquals(2, rides().size)
    }
}
