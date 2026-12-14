package br.com.minhacorrida.core.usecase

import br.com.minhacorrida.core.history.PendingRideChoice
import br.com.minhacorrida.core.history.RecordRideUseCase
import br.com.minhacorrida.core.history.RideHistoryRepository
import br.com.minhacorrida.core.history.RideRecord
import br.com.minhacorrida.core.model.Platform
import br.com.minhacorrida.core.model.RideAnalysis
import br.com.minhacorrida.core.parser.NumberParser
import br.com.minhacorrida.core.port.AppLogger
import br.com.minhacorrida.core.port.SettingsRepository
import java.math.BigDecimal

/** O que uma tela do app de corrida mudou no histórico. */
sealed class RideLifecycleEvent {
    /** Corrida confirmada (o passageiro é seu): guardada na aba Corridas. */
    data class Confirmed(val record: RideRecord) : RideLifecycleEvent()

    /** Confirmação vista, mas sem pedido lido antes (sem km): nada guardado. */
    data class ConfirmedWithoutOffer(val platform: Platform) : RideLifecycleEvent()

    /** Corrida terminou (tela de avaliação): marcada como realizada. */
    data class Completed(val recordId: String) : RideLifecycleEvent()

    /** inDrive: contraproposta enviada, aguardando o passageiro. */
    data class CounterOfferSent(val fare: BigDecimal) : RideLifecycleEvent()

    /** Uber: corrida aceita durante outra, sem saber qual das [count] ofertas: o motorista escolhe. */
    data class NeedsChoice(val count: Int) : RideLifecycleEvent()
}

/**
 * Grava no histórico só as corridas que o motorista REALMENTE pegou, seguindo as telas
 * de cada app (calibrado com os relatórios de 09/11). Nada é gravado pela cor do card
 * nem pelo toque — os toques no cartão da Uber nem chegam ao app.
 *
 * | Etapa       | Uber (textos da tela)                    | inDrive (textos da tela)                                  |
 * |-------------|------------------------------------------|-----------------------------------------------------------|
 * | Pedido      | cartão lido (OCR)                        | "Pedido de viagem" lido                                    |
 * | Aguardando  | —                                        | "Oferecendo sua tarifa R$ 13. Aguarde a resposta"          |
 * | Confirmada  | "Encontro com Fernanda" / "Destino de …" | "R$ 13 · Dinheiro" + "Estou aqui"/"Começar a corrida"/… |
 * | Concluída   | "Como foi a viagem?" / "Avaliar usuário" | "Avalie seu passageiro"                                    |
 *
 * Na confirmação, a corrida guardada é o ÚLTIMO pedido lido daquele app (km da busca e da
 * viagem); no inDrive o valor é o da tela da corrida ("R$ 13 · Dinheiro"), que já inclui
 * contraproposta feita pelo valor pronto ou pelo lápis. Guarda de qualquer cor: foi o
 * motorista que aceitou. Enquanto uma corrida está em andamento, as telas repetidas dela
 * não gravam de novo; ofertas novas durante a corrida não são gravadas.
 *
 * Uber (19/11, corrida das 20:23): a oferta aceita (R$ 14,01) não foi lida e o app gravou uma
 * oferta recusada minutos antes (R$ 18,08, 13,1 km). Na Uber a oferta dura ~15 s e a confirmação
 * vem logo após o aceite, então só vale o pedido lido no último minuto ([offerMaxAge]).
 * Corrida em dinheiro (19/11): a Uber termina em "Quanto você recebeu em dinheiro?" /
 * "Concluir pagamento" e a avaliação só aparece como toque ("Avaliar usuário") — ambos concluem.
 * inDrive (22/11): corrida anterior sem a tela de avaliação ficava "em andamento" e bloqueava a
 * seguinte (R$ 34 · PIX não gravada; a avaliação dela marcou a anterior). Outra linha de valor na
 * tela da corrida, ou contraproposta nova, libera a anterior.
 *
 * Rota 77 (prints de 06/12): confirmada nas telas da corrida aceita ("Vá até Gisele", "Aguarde o
 * passageiro", "Vá até o destino") com "OS: 801566697"; a chamada lida tem o mesmo número, então
 * outra chamada não vira esta corrida. Pode ser aceita pela aba Pendentes minutos depois (15 min).
 * Concluída em "Valor a ser cobrado" (depois de "Finalizar e cobrar") ou "Avalie o passageiro".
 */
class RideLifecycleUseCase(
    private val evaluate: EvaluateRideUseCase,
    private val settings: SettingsRepository,
    private val record: RecordRideUseCase,
    private val repository: RideHistoryRepository,
    private val logger: AppLogger,
    /** Escolha "Qual destas você aceitou?"; null = sem escolha (empate não grava nada). */
    private val pending: PendingRideChoice? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** @property duringRide lida com outra corrida da Uber em andamento (pode ser a próxima, em sequência). */
    private data class Seen(val analysis: RideAnalysis, val atMillis: Long, val duringRide: Boolean = false)
    private data class Active(val recordId: String?, val key: String, val sinceMillis: Long)

    private val lastOffer = mutableMapOf<Platform, Seen>()

    /** Ofertas da Uber lidas durante uma corrida em andamento: uma delas pode ter sido aceita em sequência. */
    private val duringRide = mutableListOf<Seen>()

    /** Passageiro e grupo da corrida esperando a escolha na aba Corridas. */
    private var pendingKey: String? = null
    private var pendingGroup: String? = null
    private val active = mutableMapOf<Platform, Active>()

    /** Última contraproposta avisada por app: a tela "aguardando" se repete a cada segundo. */
    private val lastCounter = mutableMapOf<Platform, BigDecimal>()

    /** Pedido lido na tela (card mostrado). Durante uma corrida, também é guardado: pode ser a próxima. */
    @Synchronized
    fun onOffer(analysis: RideAnalysis) {
        val inRide = analysis.offer.platform == Platform.UBER && active[Platform.UBER] != null
        val seen = Seen(analysis, clock(), duringRide = inRide)
        lastOffer[analysis.offer.platform] = seen
        if (inRide) {
            // A mesma oferta é lida várias vezes por segundo: guarda uma vez (a leitura mais nova).
            duringRide.removeAll { it.analysis.offer.sameRideAs(analysis.offer) }
            duringRide += seen
            while (duringRide.size > MAX_QUEUED) duringRide.removeAt(0)
        }
    }

    /**
     * Uma leitura da tela do app (acessibilidade + OCR).
     * @return o que mudou no histórico, ou null se nada.
     */
    @Synchronized
    fun onScreen(platform: Platform, texts: List<String>): RideLifecycleEvent? = try {
        expireStaleRide(platform)
        val lines = texts.map { it.trim() }.filter { it.isNotEmpty() }
        when (platform) {
            Platform.UBER -> uberScreen(lines)
            Platform.INDRIVE -> inDriveScreen(lines)
            Platform.ROTA77 -> rota77Screen(lines)
            else -> null
        }
    } catch (e: Exception) {
        logger.error(TAG, "Falha ao acompanhar a corrida ($platform)", e)
        null
    }

    /**
     * Toque num botão do app (ex.: "Avaliar usuário" na Uber, que não aparece como tela na corrida
     * em dinheiro). Só serve para concluir a corrida em andamento; nunca grava corrida nova.
     * @return [RideLifecycleEvent.Completed] se o toque encerrou a corrida, ou null.
     */
    @Synchronized
    fun onTap(platform: Platform, text: String): RideLifecycleEvent? = try {
        val t = text.trim()
        val done = when (platform) {
            Platform.UBER -> isUberEnd(t)
            Platform.INDRIVE -> INDRIVE_DONE.containsMatchIn(t)
            Platform.ROTA77 -> ROTA77_DONE.matches(t)
            else -> false
        }
        if (done && t.isNotEmpty()) complete(platform) else null
    } catch (e: Exception) {
        logger.error(TAG, "Falha ao tratar toque ($platform)", e)
        null
    }

    // ---- Uber ----

    private fun isUberEnd(line: String) = UBER_DONE.containsMatchIn(line) || UBER_CASH_DONE.containsMatchIn(line)

    private fun uberScreen(lines: List<String>): RideLifecycleEvent? {
        if (lines.any { isUberEnd(it) }) return complete(Platform.UBER)
        // "Procurando viagens" = Uber livre: a corrida "em andamento" acabou sem o fim visto (13/12).
        // Sem isso, as ofertas seguintes contavam como "durante a corrida" e viravam empate.
        if (lines.any { UBER_IDLE.matches(it.trim()) } && lines.none { UBER_RIDE.containsMatchIn(it) }) {
            releaseUnfinished(Platform.UBER, "Uber procurando viagens")
            return null
        }
        // "Encontro com Fernanda" (indo buscar) ou "Destino de Fernanda" (em viagem).
        val passenger = lines.firstNotNullOfOrNull { UBER_RIDE.find(it)?.groupValues?.get(2)?.trim() }
            ?: return null
        val current = active[Platform.UBER]
        if (current != null && current.key.equals(passenger, ignoreCase = true)) return null
        return confirmUber(passenger, lines)
    }

    /**
     * Corrida da Uber confirmada. Candidatas: a oferta lida no último minuto e as lidas durante a
     * corrida anterior (corrida aceita em sequência, 06/12: o "Encontro com" só aparece quando a
     * atual termina, minutos depois). Uma só → grava. Várias → a de distância de busca igual à da
     * tela (até 0,5 km); se ainda empatar, o motorista escolhe na aba Corridas ([PendingRideChoice]).
     */
    private fun confirmUber(passenger: String, lines: List<String>): RideLifecycleEvent {
        val now = clock()
        val recent = lastOffer[Platform.UBER]?.takeIf { now - it.atMillis <= UBER_OFFER_MAX_AGE_MS }
        val queued = duringRide.filter { now - it.atMillis <= QUEUED_MAX_AGE_MS }
        duringRide.clear()
        // Oferta lida no último minuto, SEM corrida em andamento: é a aceita (caso normal). 13/12: a
        // R$ 24,00 das 21:43 foi lida logo antes do "Encontro com" e mesmo assim virou empate com 8.
        if (recent != null && !recent.duringRide) {
            return confirm(Platform.UBER, key = passenger, fare = null, chosen = recent)
        }
        val candidates = (queued + listOfNotNull(recent))
            .fold(mutableListOf<Seen>()) { acc, seen ->
                acc.apply { if (none { it.analysis.offer.sameRideAs(seen.analysis.offer) }) add(seen) }
            }
        if (candidates.size <= 1) return confirm(Platform.UBER, key = passenger, fare = null, chosen = candidates.firstOrNull())

        val screenKm = lines.firstNotNullOfOrNull { UBER_PICKUP_KM.matchEntire(it)?.groupValues?.get(1) }
            ?.let(NumberParser::parse)
        val byKm = screenKm?.let { km ->
            candidates.filter { c -> c.analysis.offer.pickupKm?.let { (it - km).abs() <= PICKUP_MATCH_KM } == true }
        }.orEmpty()
        if (byKm.size == 1) {
            logger.debug(TAG, "UBER: corrida em sequência escolhida pela busca ($screenKm km) entre ${candidates.size}")
            return confirm(Platform.UBER, key = passenger, fare = null, chosen = byKm.single())
        }
        val store = pending
        if (store == null) {
            active[Platform.UBER] = Active(null, passenger, now)
            return RideLifecycleEvent.ConfirmedWithoutOffer(Platform.UBER)
        }
        pendingGroup = store.offer(candidates.map { record.build(it.analysis, now = it.atMillis) })
        lastOffer.remove(Platform.UBER)
        active[Platform.UBER] = Active(null, passenger, now)
        pendingKey = passenger
        logger.warn(TAG, "UBER: ${candidates.size} ofertas possíveis para $passenger; motorista escolhe na aba Corridas")
        return RideLifecycleEvent.NeedsChoice(candidates.size)
    }

    /**
     * O motorista escolheu na aba Corridas qual corrida aceitou: entra no histórico (realizada, se a
     * corrida já terminou) e, se ainda está em andamento, a avaliação no fim a marca como realizada.
     * @return a corrida guardada, ou null se a escolha não existe mais.
     */
    @Synchronized
    fun choosePending(id: String): RideRecord? = try {
        val store = pending
        val group = store?.candidates()?.firstOrNull { it.id == id }?.let(store::groupOf)
        store?.take(id)?.also { chosen ->
            repository.add(chosen)
            // Só o empate da corrida atual liga a escolhida à corrida em andamento.
            if (group != null && group == pendingGroup) {
                val current = active[Platform.UBER]
                if (current != null && current.recordId == null && current.key == pendingKey) {
                    active[Platform.UBER] = current.copy(recordId = chosen.id)
                }
                pendingKey = null
                pendingGroup = null
            }
            logger.debug(TAG, "UBER: motorista escolheu ${chosen.id}")
        }
    } catch (e: Exception) {
        logger.error(TAG, "Falha ao guardar a corrida escolhida", e)
        null
    }

    /** "Nenhuma delas": descarta o empate mostrado (o mais antigo). */
    @Synchronized
    fun discardPending() {
        val store = pending ?: return
        val group = store.candidates().firstOrNull()?.let(store::groupOf)
        store.discard()
        if (group != null && group == pendingGroup) {
            pendingKey = null
            pendingGroup = null
        }
    }

    // ---- inDrive ----

    private fun inDriveScreen(lines: List<String>): RideLifecycleEvent? {
        if (lines.any { INDRIVE_DONE.containsMatchIn(it) }) return complete(Platform.INDRIVE)

        lines.firstNotNullOfOrNull { INDRIVE_WAITING.find(it) }?.let { match ->
            val fare = NumberParser.parse(match.groupValues[1]) ?: return null
            // Contraproposta nova só existe fora de corrida: a anterior acabou sem a tela de avaliação.
            releaseUnfinished(Platform.INDRIVE, "contraproposta nova")
            // Mesma contraproposta na tela de novo: já avisada (o relatório enchia de repetições).
            if (lastCounter[Platform.INDRIVE]?.compareTo(fare) == 0) return null
            lastCounter[Platform.INDRIVE] = fare
            return RideLifecycleEvent.CounterOfferSent(fare)
        }

        val inRide = lines.any { line -> INDRIVE_RIDE_MARKERS.any { line.startsWith(it, ignoreCase = true) } }
        val fareLine = lines.firstOrNull { INDRIVE_RIDE_FARE.containsMatchIn(it) }
        if (!inRide || fareLine == null) return null
        val current = active[Platform.INDRIVE]
        if (current != null) {
            if (current.key == fareLine) return null // mesma corrida em andamento
            // 22/11: "R$ 34 · PIX" não foi gravada porque uma corrida anterior ficou "em andamento".
            releaseUnfinished(Platform.INDRIVE, "outra corrida na tela ($fareLine)")
        }
        val fare = NumberParser.parse(INDRIVE_RIDE_FARE.find(fareLine)!!.groupValues[1]) ?: return null
        return confirm(Platform.INDRIVE, key = fareLine, fare = fare)
    }

    // ---- Rota 77 ----

    private fun rota77Screen(lines: List<String>): RideLifecycleEvent? {
        if (lines.any { ROTA77_DONE.matches(it) }) return complete(Platform.ROTA77)
        val inRide = lines.any { line -> ROTA77_RIDE_MARKERS.any { line.startsWith(it, ignoreCase = true) } }
        val os = lines.firstNotNullOfOrNull { ROTA77_OS.find(it)?.groupValues?.get(1) }
        if (!inRide || os == null) return null
        val current = active[Platform.ROTA77]
        if (current != null) {
            if (current.key == os) return null // mesma corrida em andamento
            releaseUnfinished(Platform.ROTA77, "outra corrida na tela (OS $os)")
        }
        // A chamada lida tem o número da OS: outra chamada (recusada) não vira esta corrida.
        val seenId = lastOffer[Platform.ROTA77]?.analysis?.offer?.rideId
        if (seenId != null && seenId != os) {
            logger.warn(TAG, "ROTA77: OS $os confirmada, mas a última chamada lida foi a OS $seenId")
            lastOffer.remove(Platform.ROTA77)
        }
        return confirm(Platform.ROTA77, key = os, fare = null)
    }

    // ---- Comum ----

    /**
     * Guarda o último pedido daquele app (com o valor final, no inDrive) como corrida aceita.
     * @param chosen pedido já escolhido (Uber em sequência); null = o último lido, dentro do prazo.
     */
    private fun confirm(platform: Platform, key: String, fare: BigDecimal?, chosen: Seen? = null): RideLifecycleEvent {
        val now = clock()
        lastCounter.remove(platform)
        val seen = chosen ?: lastOffer[platform]?.takeIf { now - it.atMillis <= offerMaxAge(platform) }
        if (seen == null) {
            // Sem km não há como calcular: marca como ativa para não insistir a cada leitura.
            active[platform] = Active(null, key, now)
            logger.warn(TAG, "$platform: corrida confirmada sem pedido lido no prazo; não guardada")
            return RideLifecycleEvent.ConfirmedWithoutOffer(platform)
        }
        val original = seen.analysis
        val analysis = if (fare != null && fare.compareTo(original.offer.fare) != 0) {
            evaluate(original.offer.copy(fare = fare), currentRules())
        } else {
            original
        }
        val saved = record(
            analysis,
            originalFare = original.offer.fare.takeIf { fare != null && fare.compareTo(it) != 0 },
            acceptedByDriver = true,
        )
        lastOffer.remove(platform)
        active[platform] = Active(saved?.id, key, now)
        logger.debug(TAG, "$platform: corrida confirmada ($key) R$ ${analysis.offer.fare}")
        return if (saved != null) RideLifecycleEvent.Confirmed(saved) else RideLifecycleEvent.ConfirmedWithoutOffer(platform)
    }

    /** Tela de avaliação: a corrida em andamento vira realizada. */
    private fun complete(platform: Platform): RideLifecycleEvent? {
        val ride = active.remove(platform) ?: return null
        // Terminou antes de o motorista escolher qual aceitou: a escolhida entra realizada.
        if (ride.recordId == null && ride.key == pendingKey) pendingGroup?.let { pending?.markDone(it) }
        val id = ride.recordId ?: return null
        repository.setDone(id, true)
        logger.debug(TAG, "$platform: corrida concluída ($id)")
        return RideLifecycleEvent.Completed(id)
    }

    /**
     * Corrida em andamento cujo fim não foi visto (avaliação perdida ou cancelada): libera para a
     * próxima sem marcar como realizada — não dá para saber se foi feita.
     */
    private fun releaseUnfinished(platform: Platform, reason: String) {
        if (active.remove(platform) != null) {
            logger.warn(TAG, "$platform: corrida anterior sem fim visto liberada ($reason)")
        }
    }

    /** Corrida "em andamento" há horas (fim não visto): libera para a próxima. */
    private fun expireStaleRide(platform: Platform) {
        val ride = active[platform] ?: return
        if (clock() - ride.sinceMillis > ACTIVE_MAX_AGE_MS) active.remove(platform)
    }

    private fun currentRules() = RideRules.from(settings)

    /** Prazo entre o pedido lido e a confirmação: Uber 1 min; inDrive 10 min (o passageiro demora). */
    private fun offerMaxAge(platform: Platform): Long = when (platform) {
        Platform.UBER -> UBER_OFFER_MAX_AGE_MS
        Platform.ROTA77 -> ROTA77_OFFER_MAX_AGE_MS
        else -> OFFER_MAX_AGE_MS
    }

    private companion object {
        const val TAG = "RideLifecycle"

        /** Pedido lido até 10 min antes da confirmação (inDrive: o passageiro pode demorar). */
        const val OFFER_MAX_AGE_MS = 10 * 60_000L

        /** Uber: a oferta dura ~15 s e "Encontro com" vem logo após o aceite (corrida de 19/11 20:23). */
        const val UBER_OFFER_MAX_AGE_MS = 60_000L
        const val ACTIVE_MAX_AGE_MS = 3 * 60 * 60_000L

        /** Rota 77: a chamada pode ficar nos Pendentes e ser aceita depois (a OS confere a corrida). */
        const val ROTA77_OFFER_MAX_AGE_MS = 15 * 60_000L

        /** Ofertas lidas durante a corrida valem por 30 min (a atual pode demorar a terminar). */
        const val QUEUED_MAX_AGE_MS = 30 * 60_000L

        /** Uber livre, sem corrida: "Procurando viagens" (linha inteira). */
        val UBER_IDLE = Regex("""(?i)procurando viagens\.*""")
        const val MAX_QUEUED = 8

        /** Busca da tela "Encontro com" × busca da oferta: até 0,5 km de diferença é a mesma. */
        val PICKUP_MATCH_KM = BigDecimal("0.5")

        /** Distância até o passageiro na tela "Encontro com" ("1,5 km"). */
        val UBER_PICKUP_KM = Regex("""^(\d+(?:[.,]\d+)?)\s*km$""")

        // Rota 77 (prints de 06/12). "Finalize para ver o valor a ser cobrado" (em viagem) não conta:
        // só a linha inteira "Valor a ser cobrado" (resumo depois de finalizar) ou a avaliação.
        val ROTA77_DONE = Regex("""(?i)^(valor a ser cobrado|avalie o passageiro)$""")
        val ROTA77_OS = Regex("""OS:\s*(\d{6,})""")
        val ROTA77_RIDE_MARKERS = listOf(
            "Vá até", "Aguarde o passageiro", "Cheguei ao local", "Iniciar corrida", "Finalizar e cobrar",
        )

        // Uber (relatório de 09/11 18:49–19:00). OCR às vezes junta lixo antes ("Oo Encontro com").
        val UBER_RIDE = Regex("""(?i)(^|\s)(?:encontro com|destino de)\s+(\p{L}[\p{L} .'-]{0,40})$""")
        // Fim da corrida na Uber. Sem âncoras (pedido de 16/11): o OCR junta lixo antes/depois e a
        // frase pode vir completa ("Como foi a viagem com Fernanda?"), e aí a voz da meta não falava.
        // Corrida em dinheiro (19/11 21:00): "Quanto você recebeu em dinheiro?" → "Concluir pagamento".
        // "Coletar pagamento" aparece DURANTE a viagem e não conta.
        val UBER_CASH_DONE = Regex("""(?i)(concluir pagamento|quanto voc[eê] recebeu|recolher o pagamento em dinheiro)""")
        val UBER_DONE = Regex("""(?i)(como foi (a |sua )?viagem|avalia?r? (o |a )?(usu[aá]rio|passageir[oa])|avalie (o |a )?(usu[aá]rio|passageir[oa]))""")

        // inDrive (relatório de 09/11 18:26–18:43).
        val INDRIVE_WAITING = Regex("""(?i)oferecendo sua tarifa\s*R\$\s*(\d+(?:[.,]\d{1,2})?)""")
        val INDRIVE_RIDE_FARE = Regex("""^R\$\s*(\d+(?:[.,]\d{1,2})?)\s*·""")
        val INDRIVE_RIDE_MARKERS = listOf("Estou aqui", "Começar a corrida", "Concluir corrida", "Embarque em", "Chegada em")
        val INDRIVE_DONE = Regex("""(?i)^avalie seu passageiro$""")
    }
}
