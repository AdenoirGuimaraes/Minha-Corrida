package br.com.minhacorrida.service

import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import br.com.minhacorrida.core.port.AppLogger

/** Texto visível e a posição vertical (px) do seu topo na tela. */
data class ScreenText(val text: String, val topPx: Int)

/**
 * Percorre a árvore de acessibilidade e devolve os textos visíveis na ordem de leitura.
 */
class ScreenTextExtractor(
    private val logger: AppLogger,
    private val maxNodes: Int = DEFAULT_MAX_NODES,
) {

    /**
     * @param root nó raiz da janela do app de corrida.
     * @return textos e descrições de conteúdo não vazios, com a posição na tela.
     */
    fun extract(root: AccessibilityNodeInfo): List<ScreenText> {
        val result = ArrayList<ScreenText>(64)
        val stack = ArrayDeque<AccessibilityNodeInfo>().apply { addLast(root) }
        val bounds = Rect()
        var visited = 0

        try {
            // DFS iterativa (evita estouro de pilha); filhos empilhados ao contrário
            // para que a ordem final seja de cima para baixo.
            while (stack.isNotEmpty() && visited < maxNodes) {
                val node = stack.removeLast()
                visited++
                node.getBoundsInScreen(bounds)

                // Campos de digitação (login, senha, busca) nunca são lidos: não têm oferta e podem
                // ter dados pessoais (15/12: senha do Rota 77 com "Exibir senha" ligado).
                val typing = node.isPassword || node.isEditable
                val text = if (typing) null else node.text?.toString()?.trim()
                if (!text.isNullOrEmpty()) result.add(ScreenText(text, bounds.top))

                val description = node.contentDescription?.toString()?.trim()
                if (!typing && !description.isNullOrEmpty() && description != text) {
                    result.add(ScreenText(description, bounds.top))
                }

                for (i in node.childCount - 1 downTo 0) {
                    node.getChild(i)?.let(stack::addLast)
                }
                if (node !== root) recycleCompat(node)
            }
        } catch (e: Exception) {
            logger.warn(TAG, "Leitura parcial da tela ($visited nós)", e)
        } finally {
            stack.forEach { if (it !== root) recycleCompat(it) }
        }
        return result
    }

    @Suppress("DEPRECATION")
    private fun recycleCompat(node: AccessibilityNodeInfo) {
        // A partir do Android 13 a reciclagem é automática.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            runCatching { node.recycle() }
        }
    }

    private companion object {
        const val TAG = "ScreenTextExtractor"
        const val DEFAULT_MAX_NODES = 600
    }
}
