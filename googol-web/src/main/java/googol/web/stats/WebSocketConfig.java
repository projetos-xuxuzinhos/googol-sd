package googol.web.stats;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * Liga o endereço {@code ws://<servidor>/ws/stats} ao {@link StatsWebSocketHandler}.
 * <p>
 * Usa-se a API de WebSockets "simples" do Spring (sem STOMP/SockJS): do lado do
 * browser basta o objeto {@code WebSocket} nativo do JavaScript.
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final StatsWebSocketHandler handler;

    public WebSocketConfig(StatsWebSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/stats");
    }
}
