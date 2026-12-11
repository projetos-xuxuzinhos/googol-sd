package googol.web.controller;

import googol.web.service.GatewayService;
import googol.web.service.GatewayUnavailableException;
import googol.web.service.GitHubService;
import googol.web.service.GitHubService.GitHubException;
import googol.web.service.GitHubService.GitHubTokenExpiredException;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;
import java.util.UUID;

/**
 * Controller da integração com o GitHub: indexar os URLs de 5 ficheiros de
 * código que contenham os termos da pesquisa.
 * <ul>
 *   <li>POST /github/index — botão na página de resultados. Se o utilizador ainda
 *       não autorizou o Googol no GitHub, guarda a pesquisa na sessão e envia-o
 *       para a página de autorização do GitHub (OAuth 2.0).</li>
 *   <li>GET /github/callback — para onde o GitHub manda o utilizador de volta.
 *       Verifica o {@code state}, troca o {@code code} por um access token
 *       (guardado na sessão do utilizador) e conclui a indexação pendente.</li>
 * </ul>
 * Os URLs encontrados são enviados à Gateway com {@code indexURL}, exatamente
 * como se o utilizador os tivesse escrito no formulário de indexação.
 */
@Controller
public class GitHubController {

    // Atributos guardados na sessão HTTP de cada utilizador (memória que o servidor guarda por utilizador).
    private static final String TOKEN = "github.token";
    private static final String STATE = "github.state";
    private static final String PENDING_QUERY = "github.pendingQuery";
    private static final String PENDING_PAGE = "github.pendingPage";

    private final GitHubService gitHubService;
    private final GatewayService gatewayService;

    /** Construtor usado pelo Spring, que lhe passa automaticamente as dependências (injeção de dependências). */
    public GitHubController(GitHubService gitHubService, GatewayService gatewayService) {
        this.gitHubService = gitHubService;
        this.gatewayService = gatewayService;
    }

    /** POST /github/index — pedido do botão "Indexar ficheiros do GitHub". */
    @PostMapping("/github/index")
    public String index(@RequestParam("q") String query,
                        @RequestParam(name = "page", defaultValue = "0") int page,
                        HttpSession session,
                        RedirectAttributes redirect) {
        if (!gitHubService.isConfigured()) {
            redirect.addFlashAttribute("erro", "Integração com o GitHub indisponível: faltam as variáveis de "
                    + "ambiente GITHUB_CLIENT_ID e GITHUB_CLIENT_SECRET.");
            return backToSearch(query, page, redirect);
        }
        // Já há token na sessão: vai diretamente ao GitHub, sem pedir autorização outra vez.
        if (session.getAttribute(TOKEN) instanceof String token) {
            try {
                indexFromGitHub(token, query, redirect);
                return backToSearch(query, page, redirect);
            } catch (GitHubTokenExpiredException e) {
                session.removeAttribute(TOKEN); // token inválido: pede-se nova autorização abaixo
            }
        }
        // Ainda sem token: guarda a pesquisa na sessão e manda o browser autorizar no GitHub (OAuth passo 1).
        // O state é um valor aleatório que o GitHub devolve no fim: se não for igual, o pedido é recusado
        // (proteção CSRF, contra respostas falsificadas).
        String state = UUID.randomUUID().toString();
        session.setAttribute(STATE, state);
        session.setAttribute(PENDING_QUERY, query.trim());
        session.setAttribute(PENDING_PAGE, page);
        return "redirect:" + gitHubService.authorizationUrl(state);
    }

    /** GET /github/callback — o GitHub devolve aqui o utilizador depois da autorização. */
    // OAuth passo 2: depois de o utilizador autorizar, o GitHub devolve aqui o browser com code e state.
    @GetMapping("/github/callback")
    public String callback(@RequestParam(name = "code", required = false) String code,
                           @RequestParam(name = "state", required = false) String state,
                           @RequestParam(name = "error", required = false) String error,
                           HttpSession session,
                           RedirectAttributes redirect) {
        String query = (String) session.getAttribute(PENDING_QUERY);
        // Página de resultados guardada na sessão; se não existir (ou não for um número), usa a primeira.
        int page = session.getAttribute(PENDING_PAGE) instanceof Integer p ? p : 0;
        Object expectedState = session.getAttribute(STATE);
        session.removeAttribute(STATE);
        session.removeAttribute(PENDING_QUERY);
        session.removeAttribute(PENDING_PAGE);

        if (error != null) {
            // por exemplo, o utilizador carregou em "Cancel" no GitHub
            redirect.addFlashAttribute("aviso", "A autorização no GitHub foi cancelada.");
        } else if (code == null || state == null || !state.equals(expectedState)) {
            // state diferente do gerado: a resposta não veio do nosso pedido (proteção CSRF).
            redirect.addFlashAttribute("erro", "Resposta do GitHub inválida (state não corresponde). Tente de novo.");
        } else {
            try {
                // OAuth passo 3 (no GitHubService): troca o code pelo access token.
                String token = gitHubService.exchangeCodeForToken(code);
                // O token fica na sessão HTTP do utilizador: nos pedidos seguintes não é preciso autorizar outra vez.
                session.setAttribute(TOKEN, token);
                if (query != null) {
                    indexFromGitHub(token, query, redirect);
                }
            } catch (GitHubException e) {
                redirect.addFlashAttribute("erro", e.getMessage());
            }
        }
        return query == null ? "redirect:/" : backToSearch(query, page, redirect);
    }

    /** Pesquisa os ficheiros no GitHub e pede à Gateway para os indexar. */
    private void indexFromGitHub(String token, String query, RedirectAttributes redirect) {
        try {
            // OAuth passo 4 (no GitHubService): pesquisa os 5 ficheiros no /search/code.
            List<String> urls = gitHubService.searchCode(token, query);
            if (urls.isEmpty()) {
                redirect.addFlashAttribute("aviso", "O GitHub não encontrou ficheiros com \"" + query + "\".");
                return;
            }
            int accepted = 0;
            for (String url : urls) {
                // Cada ficheiro do GitHub é enviado à Gateway por RMI, como uma indexação manual.
                if (gatewayService.indexURL(url)) {
                    accepted++;
                }
            }
            redirect.addFlashAttribute("mensagem", urls.size() + " ficheiro(s) do GitHub enviados para indexação ("
                    + accepted + " novos, " + (urls.size() - accepted) + " já conhecidos).");
            redirect.addFlashAttribute("githubUrls", urls);
        } catch (GitHubTokenExpiredException e) {
            // Token expirado: passa a exceção a quem chamou, que pede nova autorização.
            throw e;
        } catch (GitHubException | GatewayUnavailableException e) {
            redirect.addFlashAttribute("erro", e.getMessage());
        }
    }

    /**
     * Volta à página de resultados da mesma pesquisa (os parâmetros vão no URL).
     * Pede ao SearchController para mostrar os resultados já obtidos, para a
     * pesquisa não ser contada outra vez nas estatísticas.
     */
    private static String backToSearch(String query, int page, RedirectAttributes redirect) {
        redirect.addFlashAttribute(SearchController.REUSE_RESULTS, true);
        redirect.addAttribute("q", query);
        redirect.addAttribute("page", page);
        return "redirect:/search";
    }
}
