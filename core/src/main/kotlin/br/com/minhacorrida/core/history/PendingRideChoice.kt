package br.com.minhacorrida.core.history

import br.com.minhacorrida.core.port.AppLogger

/**
 * "⏳ Qual destas você aceitou?" (06/12): corrida da Uber aceita DURANTE outra. Várias ofertas
 * chegam enquanto a corrida atual está em andamento e os toques no cartão não chegam ao app;
 * quando aparece "Encontro com …" e não dá para saber qual foi aceita, as candidatas ficam aqui
 * até o motorista escolher na aba Corridas.
 *
 * 13/12: cada empate é um GRUPO separado (antes o novo apagava o anterior e corridas se perdiam).
 * O grupo vai no id guardado ("g<grupo>~<id original>"); a aba mostra o grupo mais antigo primeiro.
 *
 * @param store onde as candidatas ficam guardadas (separado do histórico: não entram em somas
 *   nem no relatório).
 */
class PendingRideChoice(
    private val store: RideHistoryRepository,
    private val logger: AppLogger,
) {
    /** Guarda as [candidates] como um grupo novo. @return o id do grupo. */
    @Synchronized
    fun offer(candidates: List<RideRecord>): String {
        val group = (candidates.minOfOrNull { it.timestampMillis } ?: System.currentTimeMillis()).toString()
        try {
            candidates.forEach { store.add(it.copy(id = "g$group$SEP${it.id}")) }
            logger.debug(TAG, "${candidates.size} corridas esperando a escolha do motorista (grupo $group)")
        } catch (e: Exception) {
            logger.error(TAG, "Falha ao guardar as corridas a escolher", e)
        }
        return group
    }

    /** Candidatas do grupo mais antigo, da mais antiga para a mais nova (vazia = nada a escolher). */
    @Synchronized
    fun candidates(): List<RideRecord> {
        val all = all()
        val first = all.firstOrNull()?.let(::groupOf) ?: return emptyList()
        return all.filter { groupOf(it) == first }
    }

    /** Quantos empates esperam escolha. */
    @Synchronized
    fun groupCount(): Int = all().map(::groupOf).distinct().size

    /** A corrida do [group] terminou antes da escolha: a escolhida entra já realizada. */
    @Synchronized
    fun markDone(group: String) = all().filter { groupOf(it) == group }.forEach { store.setDone(it.id, true) }

    /**
     * Tira a escolhida e descarta as outras do mesmo grupo.
     * @return a escolhida com o id original, ou null se não existe mais.
     */
    @Synchronized
    fun take(id: String): RideRecord? {
        val chosen = all().firstOrNull { it.id == id } ?: return null
        removeGroup(groupOf(chosen))
        return chosen.copy(id = chosen.id.substringAfter(SEP))
    }

    /** "Nenhuma delas": descarta o grupo mostrado (o mais antigo). */
    @Synchronized
    fun discard() {
        all().firstOrNull()?.let { removeGroup(groupOf(it)) }
    }

    /** Grupo de uma candidata guardada. */
    fun groupOf(record: RideRecord): String =
        if (SEP in record.id) record.id.substringBefore(SEP).removePrefix("g") else LEGACY_GROUP

    private fun all(): List<RideRecord> = try {
        store.between(0, Long.MAX_VALUE).sortedWith(compareBy({ groupOf(it).toLongOrNull() ?: 0L }, { it.timestampMillis }))
    } catch (e: Exception) {
        logger.error(TAG, "Falha ao ler as corridas a escolher", e)
        emptyList()
    }

    private fun removeGroup(group: String) {
        try {
            all().filter { groupOf(it) == group }.forEach { store.delete(it.id) }
        } catch (e: Exception) {
            logger.error(TAG, "Falha ao descartar as corridas a escolher", e)
        }
    }

    private companion object {
        const val TAG = "PendingRideChoice"
        const val SEP = "~"

        /** Candidatas gravadas antes dos grupos (até a 0.2.77): ficam todas juntas, mostradas primeiro. */
        const val LEGACY_GROUP = "0"
    }
}
