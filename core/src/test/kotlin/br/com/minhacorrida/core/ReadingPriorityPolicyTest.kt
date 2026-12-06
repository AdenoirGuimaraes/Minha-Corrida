package br.com.minhacorrida.core

import br.com.minhacorrida.core.reading.ReadingPriorityPolicy
import br.com.minhacorrida.core.reading.ReadingTarget.Source
import br.com.minhacorrida.core.reading.WindowSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReadingPriorityPolicyTest {
    private val w = 1080
    private val h = 2400
    private val policy = ReadingPriorityPolicy()

    private val inDriveFront = WindowSnapshot("sinet.startup.inDriver", true, true, 0, 0, w, h)
    private val uberBubble = WindowSnapshot("com.ubercab.driver", false, false, 900, 1100, 1080, 1250)
    private val uberCardTop = WindowSnapshot("com.ubercab.driver", false, false, 0, 1200, w, 1700)
    private val uberCardBottom = WindowSnapshot("com.ubercab.driver", false, false, 0, 1700, w, 2350)
    private val gigu = WindowSnapshot("co.gigu.app", false, false, 0, 300, 200, 450)
    private val launcher = WindowSnapshot("com.sec.android.app.launcher", true, true, 0, 0, w, h)

    @Test
    fun `tela inicial do inDrive com a bolha da Uber le o inDrive`() {
        val t = policy.choose(listOf(uberBubble, gigu, inDriveFront), w, h)!!
        assertEquals(Source.FOREGROUND, t.source)
        assertEquals("sinet.startup.inDriver", t.packageName)
    }

    @Test
    fun `cartao da Uber tem preferencia sobre o inDrive em primeiro plano`() {
        val t = policy.choose(listOf(uberBubble, uberCardTop, gigu, inDriveFront), w, h)!!
        assertEquals(Source.UBER_CARD_OVERLAY, t.source)
        assertEquals("com.ubercab.driver", t.packageName)
    }

    @Test
    fun `OCR cobre as partes de cima e de baixo do cartao`() {
        val t = policy.choose(listOf(uberCardBottom, uberBubble, uberCardTop, inDriveFront), w, h)!!
        assertEquals(1200, t.ocrTopPx)
        assertEquals(2350, t.ocrBottomPx)
    }

    @Test
    fun `faixa baixa da parte de baixo do cartao tambem entra no OCR`() {
        val strip = WindowSnapshot("com.ubercab.driver", false, false, 0, 1700, w, 1900)
        val t = policy.choose(listOf(uberCardTop, strip, uberBubble, inDriveFront), w, h)!!
        assertEquals(1200, t.ocrTopPx)
        assertEquals(1900, t.ocrBottomPx)
    }

    @Test
    fun `faixa baixa sozinha nao e cartao`() {
        val strip = WindowSnapshot("com.ubercab.driver", false, false, 0, 2150, w, 2350)
        val t = policy.choose(listOf(strip, uberBubble, inDriveFront), w, h)!!
        assertEquals(Source.FOREGROUND, t.source)
    }

    @Test
    fun `sobreposicao do tamanho da tela le so a metade de baixo`() {
        val full = WindowSnapshot("com.ubercab.driver", false, false, 0, 0, w, h)
        val t = policy.choose(listOf(full, inDriveFront), w, h)!!
        assertEquals((h * 0.25).toInt(), t.ocrTopPx)
        assertEquals(h, t.ocrBottomPx)
    }

    @Test
    fun `cartao alto nao inclui o topo onde fica o leitor`() {
        val tall = WindowSnapshot("com.ubercab.driver", false, false, 0, 100, w, 1800)
        val t = policy.choose(listOf(tall, inDriveFront), w, h)!!
        assertEquals((h * 0.2).toInt(), t.ocrTopPx)
    }

    @Test
    fun `cartao ignorado devolve a leitura ao inDrive`() {
        val t = policy.choose(listOf(uberCardTop, inDriveFront), w, h, ignoreUberCard = true)!!
        assertEquals(Source.FOREGROUND, t.source)
    }

    @Test
    fun `cartao da Uber sobre outro app tambem e lido`() {
        val t = policy.choose(listOf(uberCardTop, launcher), w, h)!!
        assertEquals(Source.UBER_CARD_OVERLAY, t.source)
    }

    // Diagnóstico de 02/11: inDrive na frente, bolha da Uber e cartão sem nome de app.
    private val h2 = 2340
    private val inDrive2 = WindowSnapshot("sinet.startup.inDriver", true, true, 0, 0, w, h2)
    private val uberBubble2 = WindowSnapshot("com.ubercab.driver", false, false, 900, 542, w, 721)
    private val anonymousCard = WindowSnapshot(null, false, false, 0, 101, w, 2205)

    @Test
    fun `cartao da Uber sem nome de app e reconhecido (log de 02-11)`() {
        val t = policy.choose(listOf(uberBubble2, anonymousCard, inDrive2), w, h2)!!
        assertEquals(Source.UBER_CARD_OVERLAY, t.source)
        assertEquals("com.ubercab.driver", t.packageName)
        assertEquals((h2 * 0.25).toInt(), t.ocrTopPx) // tela cheia: lê a partir de 25% (valor do Rota 77)
        assertEquals(2205, t.ocrBottomPx)
    }

    @Test
    fun `janela sem nome sem a Uber aberta nao e cartao`() {
        // Com o Rota 77 desligado, a janela sem nome não é lida: vale o app da frente.
        val noRota = setOf(br.com.minhacorrida.core.model.Platform.UBER, br.com.minhacorrida.core.model.Platform.INDRIVE)
        val t = policy.choose(listOf(anonymousCard, inDrive2), w, h2, enabledPlatforms = noRota)!!
        assertEquals(Source.FOREGROUND, t.source)
        // Com o Rota 77 ligado, pode ser a chamada dele (06/12): OCR; ignorada, volta ao app da frente.
        assertEquals(Source.ROTA77_CALL_OCR, policy.choose(listOf(anonymousCard, inDrive2), w, h2)!!.source)
        assertEquals(Source.FOREGROUND, policy.choose(listOf(anonymousCard, inDrive2), w, h2, ignoreRotaCall = true)!!.source)
    }

    @Test
    fun `janela sem nome pequena nao e cartao`() {
        val small = WindowSnapshot(null, false, false, 0, 1500, w, 1800)
        val t = policy.choose(listOf(uberBubble2, small, inDrive2), w, h2)!!
        assertEquals(Source.FOREGROUND, t.source)
    }

    @Test
    fun `janela sem pacote mas com titulo Uber e cartao`() {
        val titled = WindowSnapshot(null, false, false, 0, 1300, w, 2205, title = "Uber Driver")
        val t = policy.choose(listOf(titled, inDrive2), w, h2)!!
        assertEquals(Source.UBER_CARD_OVERLAY, t.source)
    }

    @Test
    fun `Uber desligada nas configuracoes nao le o cartao`() {
        val t = policy.choose(
            listOf(uberBubble, uberCardTop, inDriveFront), w, h,
            enabledPlatforms = setOf(br.com.minhacorrida.core.model.Platform.INDRIVE),
        )!!
        assertEquals(Source.FOREGROUND, t.source)
        assertEquals("sinet.startup.inDriver", t.packageName)
    }

    @Test
    fun `inDrive desligado nao e lido em primeiro plano`() {
        assertNull(
            policy.choose(
                listOf(uberBubble, inDriveFront), w, h,
                enabledPlatforms = setOf(br.com.minhacorrida.core.model.Platform.UBER),
            ),
        )
    }

    @Test
    fun `sem app de corrida na tela nao le nada`() {
        assertNull(policy.choose(listOf(uberBubble, gigu, launcher), w, h))
    }

    @Test
    fun `Uber em primeiro plano segue o modo normal`() {
        val uberFront = WindowSnapshot("com.ubercab.driver", true, true, 0, 0, w, h)
        val t = policy.choose(listOf(uberFront), w, h)!!
        assertEquals(Source.FOREGROUND, t.source)
        assertNull(t.ocrTopPx)
    }
}
