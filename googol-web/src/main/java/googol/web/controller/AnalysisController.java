package googol.web.controller;

import googol.common.SearchPage;
import googol.web.service.AiAnalysisService;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * Controller da análise por IA (integração REST).
 * <p>
 * A página de resultados abre logo e, a seguir, o browser pede a análise por
 * AJAX a GET /analysis. Assim a pesquisa não fica à espera do serviço de IA.
 * A resposta é texto simples (não é uma página HTML).
 */
@Controller
public class AnalysisController {

    private final AiAnalysisService aiAnalysisService;

    /** Construtor usado pelo Spring, que lhe passa automaticamente as dependências (injeção de dependências). */
    public AnalysisController(AiAnalysisService aiAnalysisService) {
        this.aiAnalysisService = aiAnalysisService;
    }

    /** GET /analysis?q=termos&amp;page=N — devolve o texto da análise. */
    // Endpoint AJAX: chamado pelo browser depois de a página de resultados abrir.
    @GetMapping(value = "/analysis", produces = "text/plain;charset=UTF-8")
    @ResponseBody
    public String analysis(@RequestParam("q") String query,
                           @RequestParam(name = "page", defaultValue = "0") int page,
                           HttpSession session) {
        String clean = query.trim();
        // Reutiliza os resultados guardados pelo SearchController, se forem desta pesquisa.
        SearchPage results = null;
        if (session.getAttribute(SearchController.LAST_SEARCH) instanceof LastSearch last
                && last.query().equals(clean) && last.page() == page) {
            results = last.results();
        }
        return aiAnalysisService.analyse(clean, results);
    }
}
