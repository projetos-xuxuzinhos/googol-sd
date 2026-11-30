package googol.web.controller;

import googol.web.service.GatewayService;
import googol.web.service.GatewayUnavailableException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Controller (o "C" do MVC) da página inicial.
 * <p>
 * Recebe o pedido HTTP do browser, pede os dados à Gateway (através do
 * {@link GatewayService}), coloca-os no {@link Model} (o "M") e escolhe a
 * view (o "V") — o template {@code templates/index.html} do Thymeleaf.
 */
@Controller
public class HomeController {

    private final GatewayService gatewayService;

    /** O Spring cria o GatewayService e entrega-o aqui automaticamente. */
    public HomeController(GatewayService gatewayService) {
        this.gatewayService = gatewayService;
    }

    /**
     * GET / — página inicial com as estatísticas do sistema.
     * <p>
     * Aqui as estatísticas são lidas uma vez, para a página já abrir preenchida.
     * A partir daí, as atualizações chegam por WebSocket (ver {@code googol.web.stats}).
     */
    // MVC: Controller → Model ("stats") → View index.html.
    @GetMapping("/")
    public String home(Model model) {
        try {
            model.addAttribute("stats", gatewayService.getStats());
        } catch (GatewayUnavailableException e) {
            model.addAttribute("statsErro", e.getMessage());
        }
        return "index";
    }
}
