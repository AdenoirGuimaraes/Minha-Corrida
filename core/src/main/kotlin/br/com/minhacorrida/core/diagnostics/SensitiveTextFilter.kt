package br.com.minhacorrida.core.diagnostics

/**
 * Tira dados de login do que vai para o relatório de diagnóstico (15/12: a tela de login do
 * Rota 77 com "Exibir senha" ligado foi gravada com e-mail e senha).
 *
 * - linha logo depois de um rótulo "Senha"/"Password" → [HIDDEN];
 * - endereço de e-mail em qualquer linha → [EMAIL].
 *
 * Os campos de digitação já não são lidos (ScreenTextExtractor); este filtro protege também o OCR
 * e os relatórios gravados antes da correção.
 */
object SensitiveTextFilter {

    const val HIDDEN = "[oculto]"
    const val EMAIL = "[e-mail]"

    private val PASSWORD_LABEL = Regex("""(?i)^(senha|password|digite sua senha|senha atual)\s*:?$""")
    private val EMAIL_ADDRESS = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")

    /** Rótulos da própria tela de login que podem vir logo depois de "Senha" e não são a senha. */
    private val SAFE_AFTER_LABEL = Regex("""(?i)^(exibir senha|mostrar senha|esqueci a senha|salvar senha|entrar)$""")

    /** @return as mesmas linhas, com senha e e-mail trocados por marcadores. */
    fun redact(lines: List<String>): List<String> = lines.mapIndexed { index, line ->
        val previous = lines.getOrNull(index - 1)?.trim()
        when {
            previous != null && PASSWORD_LABEL.matches(previous) && !SAFE_AFTER_LABEL.matches(line.trim()) -> HIDDEN
            else -> EMAIL_ADDRESS.replace(line, EMAIL)
        }
    }
}
