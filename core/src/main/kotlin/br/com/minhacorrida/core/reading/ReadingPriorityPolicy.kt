package br.com.minhacorrida.core.reading

import br.com.minhacorrida.core.model.Platform

/** Retrato de uma janela da tela, sem dependência do Android (testável na JVM). */
data class WindowSnapshot(
    val packageName: String?,
    val isActive: Boolean,
    val isApplication: Boolean,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    /** Título da janela (Android 7+), quando o sistema informa. */
    val title: String? = null,
    /** Janela do próprio Minha Corrida (card/leitor), que às vezes chega sem nome de app. */
    val isOwnOverlay: Boolean = false,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** O que deve ser lido agora e, para o cartão da Uber, a faixa da tela do OCR. */
data class ReadingTarget(
    val packageName: String,
    val source: Source,
    val ocrTopPx: Int? = null,
    val ocrBottomPx: Int? = null,
) {
    enum class Source {
        /** Cartão de oferta da Uber aberto por cima de outro app (ex.: inDrive na frente). */
        UBER_CARD_OVERLAY,

        /** App de corrida em primeiro plano (tela inteira). */
        FOREGROUND,

        /**
         * Chamada do Rota 77 que chega sem nome de app (06/12: duas chamadas não apareceram no
         * relatório). Lida por OCR na faixa [ocrTopPx]–[ocrBottomPx].
         */
        ROTA77_CALL_OCR,
    }

    fun describe(): String = when (source) {
        Source.UBER_CARD_OVERLAY -> "cartão Uber sobreposto (OCR y=$ocrTopPx–$ocrBottomPx)"
        Source.FOREGROUND -> "$packageName em primeiro plano"
        Source.ROTA77_CALL_OCR -> "chamada Rota 77 sem nome de app (OCR y=$ocrTopPx–$ocrBottomPx)"
    }
}

/**
 * Decide qual tela ler quando há mais de um app de corrida aberto.
 *
 *  1º  Cartão de oferta da Uber em sobreposição: sempre tem preferência, mesmo
 *      com o inDrive (ou qualquer outro app) em primeiro plano.
 *  2º  Chamada do Rota 77 aberta por cima de outro app (ex.: Waze na frente): janela grande do
 *      Rota 77 que não é a ativa. Lida pela acessibilidade, como em primeiro plano.
 *  3º  App de corrida em primeiro plano (ex.: oferta do inDrive em tela inteira).
 *  4º  Nada a ler.
 *
 * O botão flutuante "Uber →" é pequeno e não conta como cartão; o cartão é uma
 * janela larga e alta da Uber que não é a janela ativa. A faixa do OCR é a área
 * dessas janelas (partes de cima e de baixo do cartão juntas), nunca a tela toda,
 * para não misturar textos do inDrive que está atrás.
 */
class ReadingPriorityPolicy(
    private val minCardHeightRatio: Double = 0.18,
    private val minCardWidthRatio: Double = 0.5,
    private val fullScreenRatio: Double = 0.85,
    /**
     * Sobreposição do tamanho da tela: OCR a partir de 25% da altura (era 40%). 06/12: a chamada do
     * Rota 77 vem na MESMA janela sem nome do cartão da Uber (y=101–2205) e o valor dela fica a ~30%.
     */
    private val lowerScreenStartRatio: Double = 0.25,
    private val minOcrTopRatio: Double = 0.2,
    private val anonymousCardMinHeightRatio: Double = 0.5,
    /** Chamada do Rota 77 por cima de outro app: janela com pelo menos metade da tela. */
    private val overlayCallMinHeightRatio: Double = 0.5,
) {

    /**
     * @param windows janelas visíveis, em qualquer ordem.
     * @param ignoreUberCard true para pular o cartão (ex.: sobreposição da Uber que não é oferta).
     * @param enabledPlatforms apps ligados nas configurações.
     * @return o alvo da leitura, ou null se nenhum app de corrida estiver visível.
     */
    fun choose(
        windows: List<WindowSnapshot>,
        screenWidth: Int,
        screenHeight: Int,
        ignoreUberCard: Boolean = false,
        enabledPlatforms: Set<Platform> = Platform.entries.toSet(),
        /** true para pular a janela sem nome (já lida várias vezes sem chamada). */
        ignoreRotaCall: Boolean = false,
    ): ReadingTarget? {
        // App desligado nas configurações não é lido (nem gasta OCR).
        if (!ignoreUberCard && Platform.UBER in enabledPlatforms) {
            uberCard(windows, screenWidth, screenHeight)?.let { return it }
        }

        if (Platform.ROTA77 in enabledPlatforms && screenHeight > 0) {
            windows.firstOrNull { w ->
                !w.isActive && platformOf(w) == Platform.ROTA77 && w.height >= screenHeight * overlayCallMinHeightRatio
            }?.let { return ReadingTarget(it.packageName!!, ReadingTarget.Source.FOREGROUND) }
            if (!ignoreRotaCall) anonymousRotaCall(windows, screenHeight)?.let { return it }
        }

        return windows
            .firstOrNull { it.isActive && it.isApplication && platformOf(it)?.let { p -> p in enabledPlatforms } == true }
            ?.let { ReadingTarget(it.packageName!!, ReadingTarget.Source.FOREGROUND) }
    }

    private fun uberCard(windows: List<WindowSnapshot>, screenWidth: Int, screenHeight: Int): ReadingTarget? {
        if (screenWidth <= 0 || screenHeight <= 0) return null
        val uberOnScreen = windows.any { platformOf(it) == Platform.UBER }
        // Janelas largas da Uber que não são a ativa: o cartão e suas faixas.
        val wide = windows.filter { w ->
            !w.isActive &&
                w.height > 0 &&
                w.width >= screenWidth * minCardWidthRatio &&
                (platformOf(w) == Platform.UBER || isAnonymousUberCard(w, uberOnScreen, screenHeight))
        }
        // Precisa de ao menos uma janela alta (o corpo do cartão) para ser cartão;
        // a partir dela, faixas baixas (ex.: parte de baixo com o botão Aceitar) também entram.
        if (wide.none { it.height >= screenHeight * minCardHeightRatio }) return null
        val cards = wide

        val top = cards.minOf { it.top }.coerceAtLeast(0)
        val bottom = cards.maxOf { it.bottom }.coerceAtMost(screenHeight)
        // Sobreposição do tamanho da tela: o cartão fica embaixo, como na Uber em primeiro plano.
        val ocrTop = if (bottom - top >= screenHeight * fullScreenRatio) {
            (screenHeight * lowerScreenStartRatio).toInt()
        } else {
            // Nunca sobe até o topo, onde fica o próprio leitor do Minha Corrida.
            top.coerceAtLeast((screenHeight * minOcrTopRatio).toInt())
        }
        if (bottom <= ocrTop) return null
        return ReadingTarget(UBER_PACKAGE, ReadingTarget.Source.UBER_CARD_OVERLAY, ocrTop, bottom)
    }

    /**
     * Cartão da Uber em tela cheia sem nome de app: a Uber bloqueia a acessibilidade e
     * o Android entrega a janela sem pacote (diagnóstico de 02/11: "null y=101–2205").
     * Vale como cartão se o título citar a Uber, ou se for uma sobreposição grande
     * (≥ metade da tela) enquanto a Uber está aberta (bolha na tela). Se não for oferta,
     * o serviço a ignora após algumas leituras sem resultado.
     */
    private fun isAnonymousUberCard(w: WindowSnapshot, uberOnScreen: Boolean, screenHeight: Int): Boolean {
        if (w.packageName != null || w.isApplication) return false
        if (w.title?.contains("uber", ignoreCase = true) == true) return true
        return uberOnScreen && w.height >= screenHeight * anonymousCardMinHeightRatio
    }

    /**
     * Janela grande sem nome de app (sem a Uber na tela): pode ser a chamada do Rota 77 (como o
     * cartão da Uber sem nome, 02/11). Fica de fora a janela do próprio Minha Corrida e as que o
     * título diz ser de outro app. Lê a metade de baixo, onde ficam valor, distâncias e botões.
     */
    private fun anonymousRotaCall(windows: List<WindowSnapshot>, screenHeight: Int): ReadingTarget? {
        // 06/12 20:04: durante a chamada a bolha do Rota 77 SOME da lista de janelas — não dá para exigi-la.
        val call = windows.firstOrNull { w ->
            w.packageName == null && !w.isOwnOverlay && w.height >= screenHeight * overlayCallMinHeightRatio &&
                w.title.let { t -> t.isNullOrBlank() || t.contains("rota", ignoreCase = true) }
        } ?: return null
        val top = call.top.coerceAtLeast((screenHeight * lowerScreenStartRatio).toInt())
        val bottom = call.bottom.coerceAtMost(screenHeight)
        if (bottom <= top) return null
        return ReadingTarget(ROTA77_PACKAGE, ReadingTarget.Source.ROTA77_CALL_OCR, top, bottom)
    }

    private fun platformOf(w: WindowSnapshot): Platform? = w.packageName?.let(Platform::fromPackage)

    private companion object {
        val UBER_PACKAGE: String = Platform.UBER.packageNames.first()
        val ROTA77_PACKAGE: String = Platform.ROTA77.packageNames.first()
    }
}
