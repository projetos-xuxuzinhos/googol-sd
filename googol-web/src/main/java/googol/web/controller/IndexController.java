package googol.web.controller;

import googol.web.service.GatewayService;
import googol.web.service.GatewayUnavailableException;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Controller da funcionalidade 1 — indexar um URL introduzido pelo utilizador.
 * <p>
 * Recebe o formulário da página inicial (POST /index-url), passa o URL à
 * Gateway e volta à página inicial com uma mensagem (padrão
 * <i>Post/Redirect/Get</i>: assim, carregar em F5 depois de indexar não
 * reenvia o formulário).
 */
@Controller
public class IndexController {

    private final GatewayService gatewayService;

    /** Construtor usado pelo Spring, que lhe passa automaticamente as dependências (injeção de dependências). */
    public IndexController(GatewayService gatewayService) {
        this.gatewayService = gatewayService;
    }

    /** POST /index-url — pede a indexação do URL escrito no formulário. */
    // Funcionalidade 1: indexar URL (Post/Redirect/Get: F5 não reenvia o formulário).
    @PostMapping("/index-url")
    public String indexURL(@RequestParam("url") String url, RedirectAttributes redirect) {
        String clean = url.trim();
        try {
            if (gatewayService.indexURL(clean)) {
                redirect.addFlashAttribute("mensagem", "URL adicionado à fila de indexação: " + clean);
            } else {
                redirect.addFlashAttribute("aviso", "Este URL já era conhecido (já indexado ou na fila): " + clean);
            }
        } catch (IllegalArgumentException e) {
            // a Gateway recusou o URL (não começa por http:// ou https://)
            redirect.addFlashAttribute("aviso", e.getMessage());
        } catch (GatewayUnavailableException e) {
            redirect.addFlashAttribute("erro", e.getMessage());
        }
        // as "flash attributes" sobrevivem a este redirect e chegam ao Model da página inicial
        return "redirect:/";
    }
}
