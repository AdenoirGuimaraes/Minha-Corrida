package br.com.minhacorrida.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import br.com.minhacorrida.MinhaCorridaApp
import br.com.minhacorrida.core.model.Platform
import br.com.minhacorrida.core.model.RideAnalysis
import br.com.minhacorrida.core.overlay.OverlayVisibilityPolicy
import br.com.minhacorrida.core.parser.VisualReadingMode
import br.com.minhacorrida.core.reading.ReadingPriorityPolicy
import br.com.minhacorrida.core.reading.ReadingTarget
import br.com.minhacorrida.core.reading.WindowSnapshot
import br.com.minhacorrida.di.AppContainer

/**
 * Serviço de acessibilidade: escuta mudanças de tela dos apps de corrida,
 * extrai os textos (e, quando preciso, lê a tela com OCR), calcula o R$/km
 * e mostra o leitor.
 *
 * Prioridade de leitura (ver [ReadingPriorityPolicy]):
 *  1º  cartão de oferta da Uber em sobreposição, mesmo com o inDrive na frente;
 *  2º  app de corrida em primeiro plano (oferta do inDrive em tela inteira);
 *  3º  nada.
 * Só um alvo é lido por vez; quando o cartão da Uber some, o inDrive recomeça
 * a leitura do mapa do zero.
 */
class RideReaderService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private val visibility = OverlayVisibilityPolicy()
    private val priority = ReadingPriorityPolicy()
    private lateinit var container: AppContainer
    private lateinit var extractor: ScreenTextExtractor
    private lateinit var ocrReader: ScreenOcrReader
    private lateinit var overlay: RideOverlayController
    /** Frase da meta ainda não falada até o fim (repetida se uma oferta interromper). */
    @Volatile private var pendingGoal: String? = null
    @Volatile private var pendingGoalAt = 0L
    private var voice: VoiceAnnouncer? = null


    // Pedido do inDrive na tela (para a contraproposta) e o que ele já guardou no histórico.
    private var pendingInDrive: RideAnalysis? = null

    /** Até quando o card refeito pela contraproposta fica na tela, sem ser trocado pela leitura da tela. */
    private var counterOfferHoldUntil = 0L
    private val historyExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** Última corrida anunciada por voz: a mesma oferta não é falada duas vezes. */
    private var lastSpokenOffer: br.com.minhacorrida.core.model.RideOffer? = null

    private var currentTarget: ReadingTarget? = null
    private var paused = false
    private var lastAnalysis: RideAnalysis? = null
    private val analyzeTask = Runnable { evaluate() }
    private val pollTask = Runnable { evaluate() }

    // Estado da leitura visual (OCR) — pertence sempre a um único alvo.
    private var ocrOfferKey: String? = null
    private var ocrPackage: String? = null
    private var ocrTexts: List<String> = emptyList()
    private var ocrTakenAtMs = 0L
    private var ocrAttempts = 0
    private var ocrInFlight = false
    private var lastContinuousOcrMs = 0L

    // Sobreposição grande da Uber que não é oferta (ex.: aviso): após algumas
    // leituras sem oferta, é ignorada para não travar o inDrive.
    private var uberCardKey: String? = null
    private var uberCardMisses = 0
    private var uberCardCountedOcrAt = 0L
    private var ignoredUberCardKey: String? = null

    /** Quando a sobreposição sem nome foi ignorada: depois de [IGNORE_CARD_MS] volta a ser lida. */
    private var ignoredUberCardAtMs = 0L

    /** Janela sem nome lida como chamada do Rota 77: posição, leituras sem chamada e a ignorada. */
    private var rotaCallKey: String? = null
    private var rotaCallMisses = 0
    private var rotaCallCountedOcrAt = 0L
    private var ignoredRotaCallKey: String? = null

    /** Janelas grandes da última vez que nada foi lido (para o diagnóstico só registrar mudanças). */
    private var unreadWindowsKey: String? = null

    // Cartão da Uber lido pela metade (valor + 1 distância): insiste mais rápido e,
    // depois de algumas leituras, amplia o OCR até o fim da tela para pegar a parte de baixo.
    private var uberPartialReads = 0
    private var uberPartialCountedOcrAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            container = (application as MinhaCorridaApp).container
            extractor = ScreenTextExtractor(container.logger)
            ocrReader = ScreenOcrReader(this, container.logger)
            overlay = RideOverlayController(this, container.formatter, container.logger) { dismissed ->
                visibility.onDismissed(dismissed.offer)
            }
            // Motor de voz preparado já na conexão, para não atrasar o primeiro card.
            voice = runCatching { VoiceAnnouncer(this, container.logger) }
                .onFailure { container.logger.error(TAG, "Voz indisponível", it) }
                .getOrNull()
            container.logger.debug(TAG, "Serviço conectado")
        } catch (e: Exception) {
            android.util.Log.e("MC/$TAG", "Falha ao iniciar o serviço", e)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!::overlay.isInitialized || event == null) return
        val pkg = event.packageName?.toString()
        if (pkg == packageName) return // o próprio leitor

        // Motorista tocou em Encerrar: serviço fica ocioso até o app ser aberto de novo.
        if (!container.readingSession.isActive()) {
            pauseReading()
            return
        }
        paused = false

        // Toque do motorista num botão (aceite/recusa/contraproposta): não é mudança de tela.
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            when {
                pkg != null && Platform.fromPackage(pkg) == Platform.INDRIVE -> onInDriveButtonTapped(event, pkg)
                pkg != null && Platform.fromPackage(pkg) == Platform.UBER -> onUberButtonTapped(event, pkg)
                // Cartão da Uber sem nome de app (log de 02/11): o toque pode chegar sem pacote.
                pkg == null && currentTarget?.source == ReadingTarget.Source.UBER_CARD_OVERLAY ->
                    onUberButtonTapped(event, UBER_PACKAGE)
            }
            return
        }

        // Abertura/fechamento de janelas (ex.: cartão da Uber surgindo sobre o inDrive).
        val windowsChanged = event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        if (pkg != null && !windowsChanged && !container.parserRegistry.supports(pkg)) {
            handleForeignPackage(event, pkg)
            return
        }

        // Debounce: a tela dispara dezenas de eventos por segundo; avaliamos só o último.
        handler.removeCallbacks(analyzeTask)
        handler.postDelayed(analyzeTask, DEBOUNCE_MS)
    }

    /**
     * Para tudo de uma vez (uma só vez por pausa): leituras agendadas, OCR em andamento
     * e o leitor na tela. O estado volta limpo quando a leitura for retomada.
     */
    private fun pauseReading() {
        if (paused) return
        paused = true
        try {
            handler.removeCallbacksAndMessages(null)
            overlay.hideNow()
            voice?.stop()
            currentTarget = null
            lastAnalysis = null
            ocrPackage = null
            ocrOfferKey = null
            ocrTexts = emptyList()
            ocrAttempts = 0
            // ocrInFlight fica como está: o OCR em curso termina e se descarta sozinho.
            uberCardKey = null
            uberPartialReads = 0
            container.logger.debug(TAG, "Leitura encerrada pelo motorista")
        } catch (e: Exception) {
            container.logger.error(TAG, "Falha ao pausar a leitura", e)
        }
    }

    /**
     * Toque do motorista no pedido do inDrive:
     * - valor ("Aceitar por R$ 15", contraproposta "R$ 17,50") → card refeito com esse valor (voz se verde);
     * - "Pular"/"Fechar" → pedido recusado: o card some.
     * O toque não grava: a corrida entra no histórico quando a tela confirma (RideLifecycleUseCase).
     * Todo toque fica no diagnóstico ("toque no inDrive").
     */
    private fun onInDriveButtonTapped(event: AccessibilityEvent, pkg: String) {
        try {
            val text = tappedText(event)
            if (text.isEmpty()) {
                // Ex.: lápis da contraproposta (ícone sem texto): registrado para calibrar.
                container.diagnostics.record(pkg, "toque no inDrive", tapDetails(event), emptyList(), "toque sem texto", force = true)
                return
            }
            val pending = pendingInDrive
            historyExecutor.execute {
                val result = container.inDriveTap.onTap(text, pending)
                container.diagnostics.record(pkg, "toque no inDrive", listOf(text) + tapDetails(event), emptyList(), describe(result), force = true)
                handler.post { applyInDriveTap(result) }
            }
        } catch (e: Exception) {
            container.logger.error(TAG, "Falha ao tratar toque no inDrive", e)
        }
    }

    /**
     * Toque na Uber: vai para o diagnóstico. O relatório de 09/11 mostrou que os toques no
     * cartão da oferta ("Tenho interesse", X) não chegam ao app; a corrida é gravada quando
     * aparece "Encontro com <passageiro>" (RideLifecycleUseCase). O toque em "Avaliar usuário"
     * conclui a corrida (19/11: na corrida em dinheiro a avaliação não aparece como tela).
     */
    private fun onUberButtonTapped(event: AccessibilityEvent, pkg: String) {
        try {
            val text = tappedText(event)
            val texts = (if (text.isEmpty()) listOf("(sem texto)") else listOf(text)) + tapDetails(event)
            container.diagnostics.record(pkg, "toque na Uber", texts, emptyList(), "toque registrado", force = true)
            if (text.isNotEmpty()) {
                historyExecutor.execute {
                    val event = container.rideLifecycle.onTap(Platform.UBER, text) ?: return@execute
                    reportLifecycle(pkg, listOf(text), event)
                }
            }
        } catch (e: Exception) {
            container.logger.error(TAG, "Falha ao registrar toque na Uber", e)
        }
    }

    /** Texto do botão tocado: texto do evento, descrição (ícones como o X) ou texto do nó. */
    private fun tappedText(event: AccessibilityEvent): String =
        if (event.isPassword || runCatching { event.source?.isEditable == true }.getOrDefault(false)) "" else
        (event.text.joinToString(" ").ifBlank { null }
            ?: event.contentDescription?.toString()?.ifBlank { null }
            ?: runCatching { event.source?.text?.toString()?.ifBlank { null } }.getOrNull()
            ?: runCatching { event.source?.contentDescription?.toString() }.getOrNull())
            .orEmpty().trim()

    /** Detalhes técnicos do toque (classe e id do botão) para o relatório de calibração. */
    private fun tapDetails(event: AccessibilityEvent): List<String> = runCatching {
        val source = event.source
        listOfNotNull(
            event.className?.let { "classe: $it" },
            source?.viewIdResourceName?.let { "id: $it" },
            source?.contentDescription?.takeIf { it.isNotBlank() }?.let { "descrição: $it" },
            source?.let { node ->
                val r = Rect().also(node::getBoundsInScreen)
                "posição: x=${r.left}–${r.right} y=${r.top}–${r.bottom}"
            },
        )
    }.getOrDefault(emptyList())

    private fun describe(result: br.com.minhacorrida.core.usecase.InDriveTap): String = when (result) {
        is br.com.minhacorrida.core.usecase.InDriveTap.NewFare ->
            "card refeito: ${container.formatter.headline(result.analysis)} (grava quando o passageiro confirmar)"
        br.com.minhacorrida.core.usecase.InDriveTap.Skipped -> "pedido recusado"
        br.com.minhacorrida.core.usecase.InDriveTap.Ignored -> "toque ignorado"
    }

    /** Aplica na tela o resultado do toque (thread principal). */
    private fun applyInDriveTap(result: br.com.minhacorrida.core.usecase.InDriveTap) {
        try {
            when (result) {
                is br.com.minhacorrida.core.usecase.InDriveTap.NewFare -> {
                    val seconds = container.settings.getOverlayTimeoutSeconds()
                    counterOfferHoldUntil = SystemClock.elapsedRealtime() + seconds * 1_000L
                    lastAnalysis = result.analysis
                    overlay.show(result.analysis, seconds)
                    noteDestination(result.analysis)
                    announceIfGood(result.analysis)
                }
                br.com.minhacorrida.core.usecase.InDriveTap.Skipped -> {
                    pendingInDrive = null
                    counterOfferHoldUntil = 0L
                    lastAnalysis = null
                    overlay.hideNow()
                    voice?.stop()
                }
                br.com.minhacorrida.core.usecase.InDriveTap.Ignored -> Unit
            }
        } catch (e: Exception) {
            container.logger.error(TAG, "Falha ao aplicar toque no inDrive", e)
        }
    }

    /** Esconde o leitor quando o motorista troca para outro app (sem cartão da Uber na tela). */
    private fun handleForeignPackage(event: AccessibilityEvent, pkg: String) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (foregroundPackage() == pkg && currentTarget?.source != ReadingTarget.Source.UBER_CARD_OVERLAY) {
            lastAnalysis = null
            overlay.scheduleHide()
        }
    }

    // ---- Escolha do alvo ----

    private fun evaluate() {
        handler.removeCallbacks(pollTask)
        // Um OCR que terminou depois do Encerrar não pode reabrir a leitura.
        if (!container.readingSession.isActive()) {
            pauseReading()
            return
        }
        try {
            val target = chooseTarget()
            if (target == null) {
                recordUnreadWindows()
                if (currentTarget != null) {
                    container.logger.debug(TAG, "Nenhum app de corrida para ler")
                    currentTarget = null
                    lastAnalysis = null
                    overlay.scheduleHide()
                }
                return
            }
            if (target.packageName != currentTarget?.packageName || target.source != currentTarget?.source) {
                container.logger.debug(TAG, "Leitura assumida por: ${target.describe()}")
            }
            currentTarget = target
            analyzeScreen(target)
        } catch (e: Exception) {
            container.logger.error(TAG, "Erro ao escolher a tela a ler", e)
        }
    }

    private fun chooseTarget(): ReadingTarget? {
        val list = runCatching { windows }.getOrNull() ?: return null
        val bounds = Rect()
        val snapshots = list.map { w ->
            w.getBoundsInScreen(bounds)
            WindowSnapshot(
                packageName = runCatching { w.root?.packageName?.toString() }.getOrNull(),
                isActive = w.isActive,
                isApplication = w.type == AccessibilityWindowInfo.TYPE_APPLICATION,
                left = bounds.left, top = bounds.top, right = bounds.right, bottom = bounds.bottom,
                title = runCatching { w.title?.toString() }.getOrNull(),
                isOwnOverlay = w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
            )
        }
        val dm = resources.displayMetrics
        val enabled = container.settings.getEnabledPlatforms()
        val withCard = priority.choose(snapshots, dm.widthPixels, dm.heightPixels, enabledPlatforms = enabled)
        val cardKey = withCard?.takeIf { it.source == ReadingTarget.Source.UBER_CARD_OVERLAY }
            ?.let { "${it.ocrTopPx}-${it.ocrBottomPx}" }

        if (cardKey != uberCardKey) {
            // Cartão novo (ou sumiu): zera a contagem e volta a confiar nele.
            uberCardKey = cardKey
            uberCardMisses = 0
            uberCardCountedOcrAt = 0L
            ignoredUberCardKey = null
            uberPartialReads = 0
            uberPartialCountedOcrAt = 0L
        }
        // 06/12 20:04: a chamada do Rota 77 usa a mesma janela sem nome (mesmo tamanho) do cartão da Uber.
        // Ignorada para sempre, a chamada seguinte nem era lida: a decisão vale só por alguns segundos.
        if (ignoredUberCardKey != null && System.currentTimeMillis() - ignoredUberCardAtMs > IGNORE_CARD_MS) {
            ignoredUberCardKey = null
            uberCardMisses = 0
        }
        val ignoreCard = cardKey != null && cardKey == ignoredUberCardKey
        val chosen = if (ignoreCard) {
            priority.choose(snapshots, dm.widthPixels, dm.heightPixels, ignoreUberCard = true, enabledPlatforms = enabled)
        } else {
            withCard
        }
        // Chamada do Rota 77 sem nome de app: nova posição zera a contagem; janela ignorada devolve a vez.
        val rotaKey = chosen?.takeIf { it.source == ReadingTarget.Source.ROTA77_CALL_OCR }?.let { "${it.ocrTopPx}-${it.ocrBottomPx}" }
        if (rotaKey != rotaCallKey) {
            rotaCallKey = rotaKey
            rotaCallMisses = 0
            rotaCallCountedOcrAt = 0L
            if (rotaKey == null) ignoredRotaCallKey = null
        }
        return if (rotaKey != null && rotaKey == ignoredRotaCallKey) {
            priority.choose(
                snapshots, dm.widthPixels, dm.heightPixels,
                ignoreUberCard = ignoreCard, enabledPlatforms = enabled, ignoreRotaCall = true,
            )
        } else {
            chosen
        }
    }

    /**
     * Nada a ler, mas há janela grande na tela: registra no diagnóstico (uma vez por mudança) o
     * pacote, o título e o tamanho de cada janela. 06/12: duas chamadas do Rota 77 não deixaram
     * nenhum rastro no relatório.
     */
    private fun recordUnreadWindows() {
        try {
            val list = runCatching { windows }.getOrNull() ?: return
            val height = resources.displayMetrics.heightPixels
            val bounds = Rect()
            val big = list.filter { w ->
                w.getBoundsInScreen(bounds)
                w.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && bounds.height() >= height / 3
            }
            val describe = big.map { w ->
                w.getBoundsInScreen(bounds)
                val pkg = runCatching { w.root?.packageName?.toString() }.getOrNull()
                val title = runCatching { w.title?.toString() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { " \"$it\"" }.orEmpty()
                "$pkg$title(${windowTypeName(w.type)} y=${bounds.top}–${bounds.bottom})"
            }
            val key = describe.joinToString()
            if (key == unreadWindowsKey) return
            unreadWindowsKey = key
            val apps = big.mapNotNull { runCatching { it.root?.packageName?.toString() }.getOrNull() }
            // Só interessa quando aparece janela sem nome ou de um app de corrida (que não foi lido).
            val relevant = apps.size < big.size || apps.any { Platform.fromPackage(it) != null }
            if (!relevant) return
            container.diagnostics.record(
                apps.firstOrNull { Platform.fromPackage(it) != null } ?: "desconhecido",
                "janelas sem leitura: $key",
                emptyList(), emptyList(), "janela na tela, nada lido", force = true,
            )
        } catch (e: Exception) {
            container.logger.error(TAG, "Falha ao registrar janelas no diagnóstico", e)
        }
    }

    /** Chamada do Rota 77 sem nome: depois de várias leituras sem chamada, a janela é ignorada. */
    private fun countRotaCallResult(analysis: RideAnalysis?) {
        if (analysis != null) {
            rotaCallMisses = 0
            return
        }
        if (ocrTakenAtMs == 0L || ocrTakenAtMs == rotaCallCountedOcrAt) return
        rotaCallCountedOcrAt = ocrTakenAtMs
        rotaCallMisses++
        if (rotaCallMisses >= MAX_UBER_CARD_MISSES) {
            container.logger.debug(TAG, "Janela sem nome não é chamada do Rota 77: ignorada")
            ignoredRotaCallKey = rotaCallKey
        }
    }

    // ---- Leitura do alvo ----

    private fun analyzeScreen(target: ReadingTarget) {
        val pkg = target.packageName
        val isCard = target.source == ReadingTarget.Source.UBER_CARD_OVERLAY
        val isRotaCall = target.source == ReadingTarget.Source.ROTA77_CALL_OCR
        try {
            val screenTexts = if (isCard) {
                uberCardTexts()
            } else if (isRotaCall) {
                emptyList()
            } else {
                onlyCardArea(pkg, extractor.extract(foregroundRootOf(pkg) ?: return))
            }
            val texts = screenTexts.map { it.text }
            resetOcrIfNewScreen(pkg, target.source.name + "|" + offerKeyOf(texts))

            val mode = container.analyzeScreen.visualReadingMode(pkg, texts)
            val ocr = freshOcrTexts(pkg, mode)
            // Uber: o cartão vem do OCR e deve vir antes dos textos da tela inicial
            // (ganhos do dia, ex. "R$ 13,92"), para o valor da oferta ser o lido primeiro.
            val combined = if (mode == VisualReadingMode.LOWER_SCREEN_CONTINUOUS) ocr + texts else texts + ocr

            when (mode) {
                VisualReadingMode.MAP_ONCE_PER_OFFER ->
                    if (container.analyzeScreen.needsVisualReading(pkg, combined)) {
                        recordDiagnostics(target, texts, mapWaitingMessage())
                        requestMapReading(mapBottomOf(screenTexts))
                        return
                    }
                VisualReadingMode.LOWER_SCREEN_CONTINUOUS -> {
                    val height = resources.displayMetrics.heightPixels
                    val top = target.ocrTopPx ?: (height * LOWER_SCREEN_START_RATIO).toInt()
                    // Cartão lido pela metade: a parte de baixo pode estar fora das janelas da Uber.
                    val expand = isCard && uberPartialReads >= PARTIAL_EXPAND_AFTER
                    val bottom = if (expand) height else target.ocrBottomPx ?: height
                    requestLowerScreenReading(pkg, top, bottom)
                    // O cartão sobreposto pode não gerar eventos: relê enquanto ele estiver na tela.
                    if (isCard || isRotaCall) handler.postDelayed(pollTask, continuousOcrIntervalMs())
                }
                VisualReadingMode.NONE -> Unit
            }

            // Sobreposição sem nome: pode ser o cartão da Uber OU a chamada do Rota 77 (mesma janela, 06/12).
            val analysis = container.analyzeScreen.analyze(pkg, combined)
                ?: if (isCard) container.analyzeScreen.analyze(ROTA77_PACKAGE, combined) else null
            val partial = analysis == null && mode == VisualReadingMode.LOWER_SCREEN_CONTINUOUS &&
                container.analyzeScreen.isPartialOffer(pkg, combined)
            if (isCard) countUberCardResult(analysis, partial)
            if (isRotaCall) countRotaCallResult(analysis)
            val result = when {
                analysis != null -> container.formatter.headline(analysis)
                partial -> "cartão Uber incompleto: falta a parte de baixo (leitura ${uberPartialReads.coerceAtLeast(1)})"
                else -> "nenhuma oferta reconhecida"
            }
            recordDiagnostics(target, texts, result)
            // Chamada do Rota 77 lida na sobreposição: o acompanhamento é do Rota 77.
            val ridePkg = if (analysis?.offer?.platform == Platform.ROTA77) ROTA77_PACKAGE else pkg
            followRide(ridePkg, analysis, combined)
            showOrHide(analysis)
        } catch (e: Exception) {
            container.logger.error(TAG, "Erro ao analisar a tela de $pkg", e)
        }
    }

    /**
     * Acompanha a corrida pelas telas do app: guarda o último pedido lido e, quando a tela
     * confirma a corrida ("Encontro com…" na Uber, "R$ 13 · Dinheiro" + "Estou aqui" no inDrive),
     * grava no histórico; na tela de avaliação marca como realizada. Fora da thread principal.
     */
    private fun followRide(pkg: String, analysis: RideAnalysis?, texts: List<String>) {
        val platform = Platform.fromPackage(pkg) ?: return
        try {
            analysis?.let { container.rideLifecycle.onOffer(it) }
            historyExecutor.execute {
                val event = container.rideLifecycle.onScreen(platform, texts) ?: return@execute
                reportLifecycle(pkg, texts, event)
            }
        } catch (e: Exception) {
            container.logger.error(TAG, "Falha ao acompanhar a corrida", e)
        }
    }

    /**
     * Registra no diagnóstico o que mudou na corrida e, se ela terminou, fala a meta.
     * Roda na thread do histórico (chamado por [followRide] e pelo toque na Uber).
     */
    private fun reportLifecycle(
        pkg: String,
        texts: List<String>,
        event: br.com.minhacorrida.core.usecase.RideLifecycleEvent,
    ) {
        try {
            val summary = when (event) {
                is br.com.minhacorrida.core.usecase.RideLifecycleEvent.Confirmed ->
                    "corrida confirmada: R$ ${event.record.fare.toPlainString().replace('.', ',')} " +
                        "· ${event.record.totalKm.toPlainString().replace('.', ',')} km (guardada na aba Corridas)"
                is br.com.minhacorrida.core.usecase.RideLifecycleEvent.ConfirmedWithoutOffer ->
                    "corrida confirmada sem pedido lido antes: não guardada (use Registrar Corrida)"
                is br.com.minhacorrida.core.usecase.RideLifecycleEvent.Completed ->
                    "corrida concluída: marcada como realizada"
                is br.com.minhacorrida.core.usecase.RideLifecycleEvent.CounterOfferSent ->
                    "contraproposta de R$ ${event.fare.toPlainString().replace('.', ',')} enviada: aguardando o passageiro"
                is br.com.minhacorrida.core.usecase.RideLifecycleEvent.NeedsChoice ->
                    "corrida em sequência: ${event.count} ofertas possíveis — escolha na aba Corridas"
            }
            container.diagnostics.record(pkg, "acompanhamento da corrida", texts.take(20), emptyList(), summary, force = true)
            if (event is br.com.minhacorrida.core.usecase.RideLifecycleEvent.Completed) announceGoal()
        } catch (e: Exception) {
            container.logger.error(TAG, "Falha ao registrar o acompanhamento da corrida", e)
        }
    }

    /**
     * Conta leituras de OCR do cartão que não formaram oferta (uma vez por OCR novo).
     * Cartão parcial (valor + 1 distância) é oferta de verdade: não conta como "não é oferta"
     * até esgotar [MAX_PARTIAL_READS], para o inDrive não roubar a vez da Uber.
     */
    private fun countUberCardResult(analysis: RideAnalysis?, partial: Boolean) {
        if (analysis != null) {
            uberCardMisses = 0
            uberPartialReads = 0
            return
        }
        if (ocrTakenAtMs == 0L || ocrPackage != currentTarget?.packageName) return
        if (partial && uberPartialReads < MAX_PARTIAL_READS) {
            if (ocrTakenAtMs != uberPartialCountedOcrAt) {
                uberPartialCountedOcrAt = ocrTakenAtMs
                uberPartialReads++
                container.logger.debug(TAG, "Cartão da Uber incompleto, leitura $uberPartialReads")
            }
            return
        }
        if (ocrTakenAtMs == uberCardCountedOcrAt) return
        uberCardCountedOcrAt = ocrTakenAtMs
        uberCardMisses++
        if (uberCardMisses >= MAX_UBER_CARD_MISSES) {
            container.logger.debug(TAG, "Sobreposição da Uber sem oferta: devolvendo a leitura ao app da frente")
            ignoredUberCardKey = uberCardKey
            ignoredUberCardAtMs = System.currentTimeMillis()
            handler.removeCallbacks(analyzeTask)
            handler.post(analyzeTask)
        }
    }

    private fun showOrHide(analysis: RideAnalysis?) {
        // Card refeito pela contraproposta: a tela do inDrive muda (aguardando o passageiro)
        // ou ainda mostra o valor antigo; nenhuma das duas deve apagar/trocar o card novo.
        if (SystemClock.elapsedRealtime() < counterOfferHoldUntil &&
            (analysis == null || analysis.offer.platform == Platform.INDRIVE)
        ) return
        if (analysis != null && analysis.offer.platform == Platform.INDRIVE &&
            !analysis.offer.sameRideAs(pendingInDrive?.offer)
        ) {
            // Pedido novo do inDrive na tela: é ele que recebe os toques a partir de agora.
            pendingInDrive = analysis
        }
        if (analysis == null) {
            lastAnalysis = null
            visibility.onOfferGone(SystemClock.elapsedRealtime())
            overlay.scheduleHide()
            return
        }
        if (analysis != lastAnalysis) {
            lastAnalysis = analysis
            container.logger.debug(TAG, "Oferta: $analysis")
            // Só números, uma vez por oferta, em arquivo separado: mínimos × município (Análises).
            container.offerLog.seen(analysis, System.currentTimeMillis())
        }
        // Nada é guardado só por aparecer: a corrida entra no histórico quando a tela do app
        // confirma que ela é sua (followRide / RideLifecycleUseCase).
        // Oferta fechada (toque ou tempo) não reabre enquanto está na tela; reaberta, volta a aparecer.
        if (visibility.shouldShow(analysis.offer, SystemClock.elapsedRealtime())) {
            overlay.show(analysis, container.settings.getOverlayTimeoutSeconds())
            noteDestination(analysis)
            announceIfGood(analysis)
        }
    }

    /**
     * Bairro do destino que ainda não está na lista da cidade entra como "novo" (aviso nas
     * Configurações para marcar). Destino em outra cidade não entra.
     */
    private fun noteDestination(analysis: RideAnalysis) {
        try {
            val info = analysis.destination ?: return
            if (info.outsideCity != null) return
            if (container.neighborhoods.noteSeen(info.neighborhood)) {
                container.logger.debug(TAG, "Bairro novo lido numa oferta: ${info.neighborhood}")
            }
        } catch (e: Exception) {
            container.logger.error(TAG, "Falha ao anotar o bairro", e)
        }
    }

    /**
     * Corrida concluída: fala quanto falta para a meta do dia (ou que bateu), se ligado nas
     * Configurações e houver meta. Roda na thread do histórico; a fala vai para a principal.
     */
    private fun announceGoal() {
        try {
            if (!container.settings.isGoalVoiceEnabled()) return
            val text = container.goalVoice.announcement() ?: return
            container.logger.debug(TAG, "Meta: $text")
            // Pequena espera: o app de corrida toca os próprios sons ao fechar a viagem.
            handler.postDelayed({ speakGoal(text) }, GOAL_VOICE_DELAY_MS)
        } catch (e: Exception) {
            container.logger.error(TAG, "Falha ao falar a meta", e)
        }
    }

    /**
     * Fala a meta na fila (sem cortar outra fala). Se uma oferta verde interromper antes de
     * terminar, a frase da meta é repetida depois do anúncio da oferta ([announceIfGood]).
     */
    private fun speakGoal(text: String) {
        pendingGoal = text
        pendingGoalAt = SystemClock.elapsedRealtime()
        voice?.queue(text) { pendingGoal = null }
    }

    /**
     * Voz só para corrida verde, uma vez por oferta e sempre DEPOIS do card na tela.
     * A fala é assíncrona: não segura a leitura das próximas telas.
     */
    private fun announceIfGood(analysis: RideAnalysis) {
        try {
            if (analysis.rating != br.com.minhacorrida.core.model.RideRating.GOOD) return
            if (!container.settings.isVoiceEnabled()) return
            if (analysis.offer.sameRideAs(lastSpokenOffer)) return
            lastSpokenOffer = analysis.offer
            voice?.speak(container.formatter.speech(analysis))
            // A oferta cortou a frase da meta? Ela volta logo depois.
            pendingGoal?.takeIf { SystemClock.elapsedRealtime() - pendingGoalAt < GOAL_VOICE_MAX_AGE_MS }
                ?.let { goal -> voice?.queue(goal) { pendingGoal = null } }
        } catch (e: Exception) {
            container.logger.error(TAG, "Falha ao anunciar a corrida", e)
        }
    }

    // ---- OCR ----

    /** Nova oferta (ou outro alvo): descarta o OCR anterior e as tentativas do mapa. */
    private fun resetOcrIfNewScreen(pkg: String, offerKey: String) {
        if (pkg == ocrPackage && offerKey == ocrOfferKey) return
        ocrPackage = pkg
        ocrOfferKey = offerKey
        ocrTexts = emptyList()
        ocrAttempts = 0
    }

    /** No modo contínuo (Uber), um OCR antigo não representa mais a tela. */
    private fun freshOcrTexts(pkg: String, mode: VisualReadingMode): List<String> {
        if (pkg != ocrPackage) return emptyList()
        val stale = mode == VisualReadingMode.LOWER_SCREEN_CONTINUOUS &&
            SystemClock.elapsedRealtime() - ocrTakenAtMs > CONTINUOUS_OCR_MAX_AGE_MS
        return if (stale) emptyList() else ocrTexts
    }

    /**
     * inDrive: lê o mapa uma vez por oferta. O leitor é escondido antes para não
     * aparecer no print; há algumas tentativas porque o mapa pode estar desenhando.
     */
    private fun requestMapReading(mapBottomPx: Int) {
        if (ocrInFlight || ocrAttempts >= MAX_MAP_OCR_ATTEMPTS || !ocrReader.isSupported) return
        ocrAttempts++
        overlay.hideNow()
        // 3 tentativas rápidas; depois, a cada 1,5 s enquanto a oferta estiver aberta
        // (as bolhas podem demorar a aparecer ou surgir só depois de mexer no zoom).
        val delay = when {
            ocrAttempts == 1 -> MAP_SETTLE_MS
            ocrAttempts <= MAP_FAST_ATTEMPTS -> MAP_RETRY_MS
            else -> MAP_SLOW_RETRY_MS
        }
        runOcr(topPx = 0, bottomPx = mapBottomPx, delayMs = delay)
    }

    /**
     * Uber: o cartão bloqueia a acessibilidade, então lemos por OCR a faixa do cartão
     * (ou a metade de baixo, com a Uber em tela inteira) em intervalos.
     * O leitor fica no topo, fora da área lida.
     */
    private fun requestLowerScreenReading(pkg: String, topPx: Int, bottomPx: Int) {
        if (ocrInFlight || !ocrReader.isSupported) return
        // Intervalo próprio: um OCR do mapa do inDrive não atrasa a leitura do cartão.
        val now = SystemClock.elapsedRealtime()
        if (now - lastContinuousOcrMs < continuousOcrIntervalMs()) return
        lastContinuousOcrMs = now
        ocrPackage = pkg
        runOcr(topPx = topPx, bottomPx = bottomPx, delayMs = 0)
    }

    /** Cartão pela metade: relê mais rápido, a parte de baixo costuma chegar logo depois. */
    private fun continuousOcrIntervalMs(): Long =
        if (uberPartialReads > 0) PARTIAL_OCR_INTERVAL_MS else CONTINUOUS_OCR_INTERVAL_MS

    private fun mapWaitingMessage(): String =
        if (ocrAttempts < MAP_FAST_ATTEMPTS) {
            "aguardando leitura do mapa (tentativa ${ocrAttempts + 1})"
        } else {
            "mapa sem distâncias ainda: relendo a cada 1,5 s (tentativa ${ocrAttempts + 1})"
        }

    private fun runOcr(topPx: Int, bottomPx: Int, delayMs: Long) {
        ocrInFlight = true
        val requestedFor = ocrPackage to ocrOfferKey
        handler.postDelayed({
            ocrReader.read(topPx, bottomPx, overlay.screenBounds()) { lines ->
                ocrInFlight = false
                ocrTakenAtMs = SystemClock.elapsedRealtime()
                // Resultado de um alvo que já perdeu a vez (ex.: mapa do inDrive quando
                // o cartão da Uber apareceu) é descartado.
                if (requestedFor == (ocrPackage to ocrOfferKey)) {
                    ocrTexts = br.com.minhacorrida.core.parser.OwnCardText.strip(lines)
                }
                handler.removeCallbacks(analyzeTask)
                handler.post(analyzeTask)
            }
        }, delayMs)
    }

    /**
     * Uber em primeiro plano: o cartão de oferta sempre aparece da metade da tela para
     * baixo, inclusive durante uma corrida. O topo (ganhos do dia, navegação) é descartado
     * para não virar "oferta" falsa (log de 03/11: card em loop durante a corrida).
     * inDrive não precisa: a leitura dele exige o botão "Aceitar por R$", que só existe no pedido.
     */
    private fun onlyCardArea(pkg: String, texts: List<ScreenText>): List<ScreenText> {
        if (Platform.fromPackage(pkg) != Platform.UBER) return texts
        val top = (resources.displayMetrics.heightPixels * LOWER_SCREEN_START_RATIO).toInt()
        return texts.filter { it.topPx >= top }
    }

    /** Identifica a oferta pelos textos de valor e distância do cartão. */
    private fun offerKeyOf(texts: List<String>): String =
        texts.filter { it.contains("R$") || it.contains("~") }.joinToString("|")

    /** O mapa termina onde começa o cartão da oferta ("R$ x/km ~y km"). */
    private fun mapBottomOf(screenTexts: List<ScreenText>): Int {
        val cardTop = screenTexts
            .firstOrNull { it.text.contains("~") && it.text.contains("km") }
            ?.topPx
        val fallback = (resources.displayMetrics.heightPixels * MAP_FALLBACK_RATIO).toInt()
        return cardTop?.takeIf { it > 0 } ?: fallback
    }

    // ---- Janelas ----

    private fun foregroundPackage(): String? =
        runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()

    /**
     * Raiz da janela principal do app, apenas se ele estiver em primeiro plano.
     * Aceita também uma janela de aplicativo do mesmo pacote (cartão de oferta separado).
     */
    private fun foregroundRootOf(pkg: String): AccessibilityNodeInfo? {
        rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }?.let { return it }
        return runCatching {
            windows.firstOrNull { window ->
                window.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    window.isActive &&
                    window.root?.packageName?.toString() == pkg
            }?.root ?: overlayCallRootOf(pkg)
        }.getOrNull()
    }

    /**
     * Rota 77 (06/12): a chamada abre por cima de outro app (Waze) sem ser a janela ativa.
     * Pega a maior janela do Rota 77 na tela.
     */
    private fun overlayCallRootOf(pkg: String): AccessibilityNodeInfo? {
        if (Platform.fromPackage(pkg) != Platform.ROTA77) return null
        val bounds = Rect()
        return windows
            .filter { it.root?.packageName?.toString() == pkg }
            .maxByOrNull { it.getBoundsInScreen(bounds); bounds.height() }
            ?.root
    }

    /**
     * Textos de TODAS as janelas da Uber que não são a ativa (cartão sobreposto),
     * de cima para baixo: o cartão pode vir dividido em janelas (parte de cima e de baixo).
     */
    private fun uberCardTexts(): List<ScreenText> = runCatching {
        val bounds = Rect()
        windows
            .filter { !it.isActive && Platform.fromPackage(it.root?.packageName?.toString().orEmpty()) == Platform.UBER }
            .sortedBy { it.getBoundsInScreen(bounds); bounds.top }
            .flatMap { w -> w.root?.let(extractor::extract).orEmpty() }
    }.getOrDefault(emptyList())

    private fun recordDiagnostics(target: ReadingTarget, texts: List<String>, result: String) {
        val pkg = target.packageName
        val source = runCatching {
            "alvo: ${target.describe()} | app em primeiro plano: ${foregroundPackage()} | janelas: " +
                windows.joinToString { w ->
                    val r = Rect().also(w::getBoundsInScreen)
                    val title = w.title?.toString()?.takeIf { it.isNotBlank() }?.let { " \"$it\"" }.orEmpty()
                    "${w.root?.packageName}$title(${windowTypeName(w.type)} y=${r.top}–${r.bottom})"
                }
        }.getOrDefault("desconhecida")
        container.diagnostics.record(pkg, source, texts, if (pkg == ocrPackage) ocrTexts else emptyList(), result)
    }

    private fun windowTypeName(type: Int) = when (type) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "app"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "sistema/flutuante"
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "teclado"
        AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY -> "leitor"
        else -> "outro"
    }

    override fun onInterrupt() {
        if (::overlay.isInitialized) overlay.hideNow()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::overlay.isInitialized) overlay.hideNow()
        if (::ocrReader.isInitialized) ocrReader.close()
        voice?.shutdown()
        historyExecutor.shutdown()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "RideReaderService"
        val UBER_PACKAGE: String = Platform.UBER.packageNames.first()
        const val DEBOUNCE_MS = 120L
        const val GOAL_VOICE_DELAY_MS = 2_000L
        /** Meta não falada há mais que isso não é mais repetida (ficou velha). */
        const val GOAL_VOICE_MAX_AGE_MS = 60_000L
        const val MAP_SETTLE_MS = 300L
        const val MAP_RETRY_MS = 500L
        const val MAP_FAST_ATTEMPTS = 3
        const val MAP_SLOW_RETRY_MS = 1_500L
        /** ~60 s de oferta aberta: 3 rápidas + ~38 lentas. */
        const val MAX_MAP_OCR_ATTEMPTS = 40
        const val MAP_FALLBACK_RATIO = 0.4
        const val CONTINUOUS_OCR_INTERVAL_MS = 1_200L
        const val CONTINUOUS_OCR_MAX_AGE_MS = 3_000L
        const val LOWER_SCREEN_START_RATIO = 0.4
        const val MAX_UBER_CARD_MISSES = 4

        /** Sobreposição sem nome ignorada volta a ser lida depois disso (pode ser outra chamada). */
        const val IGNORE_CARD_MS = 12_000L
        val ROTA77_PACKAGE: String = Platform.ROTA77.packageNames.first()
        const val PARTIAL_OCR_INTERVAL_MS = 500L
        const val PARTIAL_EXPAND_AFTER = 2
        const val MAX_PARTIAL_READS = 10
    }
}
