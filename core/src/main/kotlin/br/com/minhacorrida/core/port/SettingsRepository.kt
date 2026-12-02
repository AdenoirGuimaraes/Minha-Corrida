package br.com.minhacorrida.core.port

import br.com.minhacorrida.core.model.OperatingCost
import br.com.minhacorrida.core.model.Platform
import java.math.BigDecimal

/** Preferências do motorista usadas na avaliação e exibição das corridas. */
interface SettingsRepository {
    /** Valor mínimo aceitável por km rodado (R$/km). */
    fun getMinValuePerKm(): BigDecimal

    /** @throws IllegalArgumentException se o valor não for positivo. */
    fun setMinValuePerKm(value: BigDecimal)

    /** Segundos até o leitor fechar sozinho. */
    fun getOverlayTimeoutSeconds(): Int

    /** @throws IllegalArgumentException fora de [br.com.minhacorrida.core.model.OverlayTimeout]. */
    fun setOverlayTimeoutSeconds(seconds: Int)

    /** Custos do carro para o lucro real líquido; null enquanto não informados. */
    fun getOperatingCost(): OperatingCost?

    fun setOperatingCost(cost: OperatingCost?)

    /** Nota mínima do passageiro; null = sem filtro de nota. */
    fun getMinPassengerRating(): BigDecimal?

    /** @throws IllegalArgumentException fora de 1 a 5. */
    fun setMinPassengerRating(rating: BigDecimal?)

    /** Apps que o Minha Corrida lê e informa (padrão: todos). */
    fun getEnabledPlatforms(): Set<Platform>

    fun setEnabledPlatforms(platforms: Set<Platform>)

    /** Taxa que o inDrive desconta depois de cada corrida (%, padrão 10). */
    fun getInDriveFeePercent(): BigDecimal

    /** @throws IllegalArgumentException fora de 0 a 50. */
    fun setInDriveFeePercent(percent: BigDecimal)

    /** Lucro líquido mínimo por corrida (R$): abaixo dele, com R$/km ok, o card fica amarelo. null = sem filtro. */
    fun getMinNetProfit(): BigDecimal?

    /** @throws IllegalArgumentException se negativo. */
    fun setMinNetProfit(value: BigDecimal?)

    /**
     * Lucro mínimo por faixa de km, quando ligado; null = desligado (vale [getMinNetProfit]).
     * Padrão da interface: desligado (repositórios de teste antigos não mudam de regra).
     */
    fun getProfitBands(): br.com.minhacorrida.core.usecase.ProfitBands? = null

    /** Faixas guardadas, mesmo com a regra desligada (para editar); padrão [ProfitBands.DEFAULT]. */
    fun getSavedProfitBands(): br.com.minhacorrida.core.usecase.ProfitBands =
        br.com.minhacorrida.core.usecase.ProfitBands.DEFAULT

    fun setProfitBands(enabled: Boolean, bands: br.com.minhacorrida.core.usecase.ProfitBands) {}

    /** Lucro mínimo por minuto de corrida (R$/min); null = sem esse filtro. */
    fun getMinProfitPerMinute(): BigDecimal?

    /** @throws IllegalArgumentException se for negativo. */
    fun setMinProfitPerMinute(value: BigDecimal?)

    /** Voz "Aceitar corrida…" para corridas verdes (padrão: ligada). */
    fun isVoiceEnabled(): Boolean

    fun setVoiceEnabled(enabled: Boolean)

    /** Bairros marcados (bom/longe/não vou) para avaliar o destino; null = sem cidade escolhida. */
    fun getDestinationPolicy(): br.com.minhacorrida.core.neighborhood.DestinationPolicy? = null

    /** Limite da busca (km até o passageiro) para o destaque no card; null = desligado. */
    fun getMaxPickupKm(): java.math.BigDecimal? = null

    /** Voz "Faltam R$ … para a meta do dia" depois de cada corrida concluída (padrão: ligada). */
    fun isGoalVoiceEnabled(): Boolean = false

    fun setGoalVoiceEnabled(enabled: Boolean) = Unit
}

/**
 * Lucro mínimo que vale para uma corrida de [totalKm] (busca + viagem): o da faixa, com as faixas
 * ligadas e uma faixa cobrindo esse km; senão o lucro mínimo único.
 */
fun SettingsRepository.minNetProfitFor(totalKm: BigDecimal): BigDecimal? =
    getProfitBands()?.forKm(totalKm)?.minProfit ?: getMinNetProfit()
