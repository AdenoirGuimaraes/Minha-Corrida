package br.com.minhacorrida.core.history

import br.com.minhacorrida.core.port.AppLogger

/**
 * "⏳ Qual destas você aceitou?" (06/12): corrida da Uber aceita DURANTE outra. Várias ofertas
 * chegam enquanto a corrida atual está em andamento e os toques no cartão não chegam ao app;
 * quando aparece "Encontro com …" e não dá para saber qual foi aceita, as candidatas ficam aqui
 * até o motorista escolher na aba Corridas. Só uma escolha pendente por vez (a nova substitui).
 *
 * @param store onde as candidatas ficam guardadas (separado do histórico: não entram em somas
 *   nem no relatório).
 */
class PendingRideChoice(
    private val store: RideHistoryRepository,
    private val logger: AppLogger,
) {
    /** Substitui a escolha pendente pelas [candidates]. */
    @Synchronized
    fun offer(candidates: List<RideRecord>) = try {
        discard()
        candidates.forEach(store::add)
        logger.debug(TAG, "${candidates.size} corridas esperando a escolha do motorista")
    } catch (e: Exception) {
        logger.error(TAG, "Falha ao guardar as corridas a escolher", e)
    }

    /** Candidatas, da mais antiga para a mais nova (vazia = nada a escolher). */
    @Synchronized
    fun candidates(): List<RideRecord> = try {
        store.between(0, Long.MAX_VALUE).sortedBy { it.timestampMillis }
    } catch (e: Exception) {
        logger.error(TAG, "Falha ao ler as corridas a escolher", e)
        emptyList()
    }

    /** A corrida terminou antes da escolha: a escolhida entra já realizada. */
    @Synchronized
    fun markDone() = candidates().forEach { store.setDone(it.id, true) }

    /** Tira a escolhida da lista (e descarta as outras). @return a escolhida, ou null se não existe mais. */
    @Synchronized
    fun take(id: String): RideRecord? {
        val chosen = candidates().firstOrNull { it.id == id } ?: return null
        discard()
        return chosen
    }

    /** "Nenhuma delas": descarta todas. */
    @Synchronized
    fun discard() {
        try {
            candidates().forEach { store.delete(it.id) }
        } catch (e: Exception) {
            logger.error(TAG, "Falha ao descartar as corridas a escolher", e)
        }
    }

    private companion object {
        const val TAG = "PendingRideChoice"
    }
}
