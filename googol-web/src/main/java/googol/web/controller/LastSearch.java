package googol.web.controller;

import googol.common.SearchPage;

import java.io.Serializable;

/**
 * Última pesquisa feita por um utilizador, guardada na sessão HTTP dele.
 * <p>
 * Serve para o pedido da análise por IA (feito pelo browser logo a seguir,
 * por AJAX) reutilizar os resultados já obtidos, em vez de pesquisar outra vez
 * na Gateway — o que contaria a mesma pesquisa duas vezes nas estatísticas.
 */
public record LastSearch(String query, int page, SearchPage results) implements Serializable {
}
