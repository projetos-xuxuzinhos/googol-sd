package googol.web.stats;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * Liga o endereço {@code /ws/stats} ao {@link StatsWebSocketHandler}. Como o site é
 * servido por HTTPS, o browser liga-se por {@code wss://<servidor>:8443/ws/stats}.
 * <p>
 * Usa-se a API de WebSockets "simples" do Spring (sem STOMP/SockJS): do lado do
 * browser basta o objeto {@code WebSocket} nativo do JavaScript.
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    /** Classe que trata as ligações WebSocket (abrir, fechar, erros). */
    private final StatsWebSocketHandler handler;

    /** Construtor usado pelo Spring, que lhe passa automaticamente as dependências (injeção de dependências). */
    public WebSocketConfig(StatsWebSocketHandler handler) {
        this.handler = handler;
    }

    /** Regista o handler no endereço /ws/stats (chamado pelo Spring ao arrancar). */
    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // Endereço do WebSocket: wss://localhost:8443/ws/stats (wss por causa do HTTPS).
        registry.addHandler(handler, "/ws/stats");
    }
}
