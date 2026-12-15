package br.com.minhacorrida.core.parser

import br.com.minhacorrida.core.model.Place
import br.com.minhacorrida.core.model.Platform
import br.com.minhacorrida.core.model.RideOffer
import br.com.minhacorrida.core.port.AppLogger
import br.com.minhacorrida.core.port.NoOpLogger
import java.math.BigDecimal

/**
 * Lê a chamada do Rota 77 (calibrado com os prints de 06/12, OS 801566697).
 *
 * Telas com oferta (todas trazem as duas distâncias entre parênteses, busca primeiro):
 * - chamada sobre outro app: "R$ 13,00" · "R$ 2,39/km" · "(2,58 km) R. Donato Caetano Machado, 1123 - Penha"
 *   · "6 min (2,86 km) Paróquia …, Av. Luiz de Camões, 209 - Coral, Lages" · "Recusar" · "Aceitar" · "OS 801566697";
 * - chamada com o app aberto: "Embarque - (2,58 km)" · "Destino - (2,86 km)6 min" · "#801566697";
 * - aba Pendentes ("Pend. (1)") e "Detalhes da corrida" ("Nova Solicitação"): "Embarque (2,54 km)",
 *   "Destino 6 min (2,86 km)", "OS: 801566697".
 *
 * O valor da chamada já é o ganho do motorista: o próprio app calcula R$ 13,00 ÷ 5,44 km = R$ 2,39/km,
 * e o passageiro paga R$ 16,20 ("Total", ~20% a mais). Nada é descontado (como na Uber).
 * As telas da corrida aceita ("Vá até Gisele", "Total R$ 16,20") não têm as distâncias entre
 * parênteses e não viram oferta.
 */
class Rota77OfferParser(private val logger: AppLogger = NoOpLogger) : RideOfferParser {

    override val platform = Platform.ROTA77

    override fun parse(texts: List<String>): RideOffer? = try {
        val lines = texts.map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.none { line -> GATES.any { line.startsWith(it, ignoreCase = true) } }) {
            null
        } else {
            parseOffer(lines)
        }
    } catch (e: Exception) {
        logger.error(TAG, "Falha ao ler chamada do Rota 77", e)
        null
    }

    /**
     * Janela do Rota 77 sem texto na acessibilidade (ou chamada sem nome de app): lê por OCR a
     * metade de baixo da tela, enquanto ela estiver aberta.
     */
    override fun visualReadingMode(texts: List<String>): VisualReadingMode =
        if (texts.none { it.count(Char::isLetter) >= 3 }) VisualReadingMode.LOWER_SCREEN_CONTINUOUS else VisualReadingMode.NONE

    private fun parseOffer(lines: List<String>): RideOffer? {
        val fare = lines.firstNotNullOfOrNull { line ->
            FARE.find(line)?.takeUnless { PER_KM.containsMatchIn(line) }?.groupValues?.get(1)?.let(NumberParser::parse)
        } ?: return null
        // Distâncias entre parênteses, na ordem da tela: 1ª = até o passageiro, 2ª = viagem.
        val legs = lines.flatMapIndexed { index, line -> KM.findAll(line).map { Leg(index, it) }.toList() }
        if (legs.size < 2) return null
        val pickup = legs[0]
        val trip = legs[1]
        val pickupKm = kmOf(pickup.match) ?: return null
        val tripKm = kmOf(trip.match)?.takeIf { it.signum() > 0 } ?: return null
        return RideOffer(
            platform, fare, tripKm = tripKm, pickupKm = pickupKm,
            passengerRating = lines.firstNotNullOfOrNull { RATING.matchEntire(it)?.groupValues?.get(1) }
                ?.let(NumberParser::parse)?.takeIf { it >= BigDecimal.ONE && it <= FIVE },
            tripMinutes = minutesNear(lines, trip.line),
            destination = destination(lines, trip),
            rideId = lines.firstNotNullOfOrNull { RIDE_ID.find(it)?.groupValues?.get(1) },
        )
    }

    private data class Leg(val line: Int, val match: MatchResult)

    /** "(2,58 km)" → 2,58; "(513m)" → 0,513 (busca curta vem em metros, 15/12). */
    private fun kmOf(match: MatchResult): BigDecimal? {
        val value = NumberParser.parse(match.groupValues[1]) ?: return null
        return if (match.groupValues[2].equals("m", ignoreCase = true)) {
            value.divide(THOUSAND, 3, java.math.RoundingMode.HALF_UP)
        } else {
            value
        }
    }

    /** "6 min (2,86 km)" / "Destino - (2,86 km)6 min" na mesma linha, ou "6 min" sozinho ao lado. */
    private fun minutesNear(lines: List<String>, index: Int): Int? =
        listOfNotNull(lines.getOrNull(index), lines.getOrNull(index - 1), lines.getOrNull(index + 1))
            .firstNotNullOfOrNull { MINUTES.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?.takeIf { it in 1..300 }

    /**
     * Endereço do destino: o resto da linha da 2ª distância e as linhas seguintes, até o tipo da corrida,
     * a forma de pagamento ou os botões. "Paróquia …, Av. Luiz de Camões, 209 - Coral, Lages" → Coral, Lages.
     */
    private fun destination(lines: List<String>, trip: Leg): Place? {
        val rest = lines[trip.line].substring(trip.match.range.last + 1)
            .replace(MINUTES_ANYWHERE, "").trim().trimStart('-', ' ')
        val following = lines.drop(trip.line + 1).takeWhile { line -> STOPS.none { line.startsWith(it, ignoreCase = true) } }
        val raw = (listOf(rest) + following)
            .filter { it.count(Char::isLetter) >= 3 && !MINUTES.matches(it) }
            .take(MAX_ADDRESS_LINES)
            .joinToString(" ").replace(Regex("\\s+"), " ").trim()
        if (raw.isEmpty()) return null
        val parts = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val last = parts.last()
        return if (" - " in last || parts.size == 1) {
            // "…, 1123 - Penha": bairro no fim, sem cidade.
            Place(raw, neighborhood(last.substringAfterLast(" - ")), null)
        } else {
            Place(raw, neighborhood(parts[parts.size - 2].substringAfterLast(" - ")), last.substringBefore(" - ").trim())
        }
    }

    private fun neighborhood(text: String): String? =
        br.com.minhacorrida.core.destination.DestinationReader.neighborhoodOrNull(text)

    private companion object {
        const val TAG = "Rota77Parser"
        const val MAX_ADDRESS_LINES = 3
        val FIVE = BigDecimal(5)
        val THOUSAND = BigDecimal(1000)

        /** Só telas de chamada: botões da oferta ou a aba Pendentes / detalhes. */
        val GATES = listOf("Aceitar", "Recusar", "Embarque", "Pend.", "Nova Solicitação")
        val FARE = Regex("""R\$\s*(\d{1,4}(?:\.\d{3})*,\d{2})""")
        val PER_KM = Regex("""(?i)/\s*km|por\s+km""")
        /** "(2,58 km)" ou "(513m)": distância entre parênteses, em km ou metros. */
        val KM = Regex("""\(\s*(\d+(?:[.,]\d+)?)\s*(km|m)\s*\)""", RegexOption.IGNORE_CASE)
        val MINUTES = Regex("""(?i)(\d{1,3})\s*min\b""")
        val MINUTES_ANYWHERE = Regex("""(?i)\d{1,3}\s*min\b""")
        val RATING = Regex("""^([1-5][.,]\d{1,2})$""")
        val RIDE_ID = Regex("""(?:OS:?\s*|#)(\d{6,})""")

        /** Fim do endereço do destino: tipo da corrida, pagamento, botões, número da OS. */
        val STOPS = listOf("77 ", "Dinheiro", "Pix", "Cartão", "Via app", "Recusar", "Aceitar", "OS", "#", "Ver rota")
    }
}
