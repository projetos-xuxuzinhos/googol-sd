package googol.web.controller;

import googol.common.SearchPage;
import googol.web.service.GatewayService;
import googol.web.service.GatewayUnavailableException;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Controller das funcionalidades 3, 4 e 5 — pesquisa e backlinks.
 * <ul>
 *   <li>GET /search?q=termos&amp;page=N — resultados de 10 em 10, ordenados por
 *       relevância (a ordenação e a divisão em páginas são feitas pela Gateway
 *       e pelos Barrels; aqui só se mostram).</li>
 *   <li>GET /backlinks?url=... — páginas que têm ligação para um resultado.</li>
 * </ul>
 */
@Controller
public class SearchController {

    /** Nome do atributo da sessão onde fica a última pesquisa (usado pelo {@link AnalysisController}). */
    static final String LAST_SEARCH = "googol.lastSearch";

    /**
     * Atributo "flash" posto por quem redireciona de volta para os resultados
     * (por exemplo, o {@link GitHubController}) para pedir que se mostrem os
     * resultados já obtidos, sem voltar a pesquisar na Gateway — caso contrário
     * a mesma pesquisa contaria duas vezes nas "pesquisas mais comuns".
     */
    static final String REUSE_RESULTS = "reutilizarResultados";

    private final GatewayService gatewayService;

    /** Construtor usado pelo Spring, que lhe passa automaticamente as dependências (injeção de dependências). */
    public SearchController(GatewayService gatewayService) {
        this.gatewayService = gatewayService;
    }

    /** GET /search — página de resultados. */
    // Funcionalidades 3 e 4: a ordem por relevância e os 10 por página vêm da Gateway/Barrels.
    @GetMapping("/search")
    public String search(@RequestParam(name = "q", defaultValue = "") String query,
                         @RequestParam(name = "page", defaultValue = "0") int page,
                         Model model,
                         HttpSession session) {
        if (query.isBlank()) {
            return "redirect:/";
        }
        int pageNumber = Math.max(page, 0);
        model.addAttribute("q", query.trim());
        model.addAttribute("pagina", pageNumber);
        try {
            SearchPage results = null;
            // Ao voltar de outra ação (ex.: indexar ficheiros do GitHub), reutiliza os
            // resultados guardados na sessão, se forem desta pesquisa e desta página.
            // Ao voltar do GitHub reutiliza os resultados, para a pesquisa não contar 2 vezes.
            if (model.containsAttribute(REUSE_RESULTS)
                    && session.getAttribute(LAST_SEARCH) instanceof LastSearch last
                    && last.query().equals(query.trim()) && last.page() == pageNumber) {
                results = last.results();
            }
            if (results == null) {
                results = gatewayService.search(query, pageNumber); // pesquisa normal (conta nas estatísticas)
                session.setAttribute(LAST_SEARCH, new LastSearch(query.trim(), pageNumber, results));
            }
            model.addAttribute("resultados", results);
        } catch (GatewayUnavailableException e) {
            model.addAttribute("erro", e.getMessage());
        }
        return "search";
    }

    /**
     * GET /backlinks — lista das páginas que apontam para {@code url}.
     * Os parâmetros {@code q} e {@code page} só servem para o link "voltar à pesquisa".
     */
    // Funcionalidade 5: páginas com ligação para um resultado.
    @GetMapping("/backlinks")
    public String backlinks(@RequestParam("url") String url,
                            @RequestParam(name = "q", defaultValue = "") String query,
                            @RequestParam(name = "page", defaultValue = "0") int page,
                            Model model) {
        model.addAttribute("url", url);
        model.addAttribute("q", query);
        model.addAttribute("pagina", page);
        try {
            model.addAttribute("backlinks", gatewayService.getBacklinks(url));
        } catch (GatewayUnavailableException e) {
            model.addAttribute("erro", e.getMessage());
        }
        return "backlinks";
    }
}
