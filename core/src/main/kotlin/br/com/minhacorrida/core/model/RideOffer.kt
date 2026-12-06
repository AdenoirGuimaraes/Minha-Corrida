package br.com.minhacorrida.core.model

import java.math.BigDecimal

/**
 * Oferta de corrida lida da tela.
 *
 * @property fare valor oferecido pela corrida (R$).
 * @property tripKm distância do embarque ao destino.
 * @property pickupKm distância até o passageiro; null quando a tela não informa.
 * @property passengerRating nota do passageiro (1 a 5); null quando não aparece (ex.: novo).
 * @property pickupMinutes minutos até o passageiro ("5 min (1.8 km)"); null quando a tela não mostra.
 * @property tripMinutes minutos da viagem ("6 minutos (2.3 km)"); null quando a tela não mostra.
 * @property destination destino (bairro/cidade) lido na oferta; null quando não deu para ler.
 *   Não entra no [sameRideAs] (a leitura do endereço pode variar entre uma tela e outra).
 * @property rideId número da corrida no app, quando a tela mostra (Rota 77: "OS 801566697").
 *   Com o mesmo número é a mesma corrida, mesmo que a distância de busca mude enquanto o
 *   motorista se aproxima (2,58 → 2,54 km).
 */
data class RideOffer(
    val platform: Platform,
    val fare: BigDecimal,
    val tripKm: BigDecimal,
    val pickupKm: BigDecimal?,
    val passengerRating: BigDecimal? = null,
    val pickupMinutes: Int? = null,
    val tripMinutes: Int? = null,
    val destination: Place? = null,
    val rideId: String? = null,
) {
    init {
        require(fare.signum() > 0) { "Valor da corrida deve ser positivo: $fare" }
        require(tripKm.signum() > 0) { "Distância da viagem deve ser positiva: $tripKm" }
        require(pickupKm == null || pickupKm.signum() >= 0) { "Distância de busca inválida: $pickupKm" }
    }

    /**
     * Mesma corrida (app, valor e distâncias), ignorando a nota — o OCR às vezes
     * lê a nota numa leitura e não na outra, e isso não pode reabrir o card nem repetir a voz.
     */
    fun sameRideAs(other: RideOffer?): Boolean =
        other != null && platform == other.platform && rideId != null && rideId == other.rideId ||
            other != null && platform == other.platform && sameValue(fare, other.fare) &&
            sameValue(tripKm, other.tripKm) && sameValue(pickupKm, other.pickupKm)

    private fun sameValue(a: BigDecimal?, b: BigDecimal?): Boolean =
        if (a == null || b == null) a == b else a.compareTo(b) == 0
}
