package br.com.minhacorrida.core

import br.com.minhacorrida.core.diagnostics.SensitiveTextFilter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Tela de login gravada no diagnóstico (15/12): e-mail e senha não podem ficar no relatório. */
class SensitiveTextFilterTest {

    @Test
    fun `senha e e-mail da tela de login saem do relatorio`() {
        val login = listOf("Rota77", "Email", "fulano@exemplo.com", "Senha", "Segredo@123", "Exibir senha", "Entrar")
        val clean = SensitiveTextFilter.redact(login)
        assertEquals(listOf("Rota77", "Email", "[e-mail]", "Senha", "[oculto]", "Exibir senha", "Entrar"), clean)
        assertFalse(clean.any { "Segredo" in it || "@exemplo" in it })
    }

    @Test
    fun `telas de corrida nao mudam`() {
        val offer = listOf("R$ 21,66", "R$ 3,16 por km", "Embarque", "- (513m)", "Aceitar", "#806438102")
        assertEquals(offer, SensitiveTextFilter.redact(offer))
    }

    @Test
    fun `rotulo de senha seguido de botao nao esconde o botao`() {
        assertEquals(listOf("Senha", "Exibir senha"), SensitiveTextFilter.redact(listOf("Senha", "Exibir senha")))
    }
}
