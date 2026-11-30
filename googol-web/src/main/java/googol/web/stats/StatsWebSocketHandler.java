package googol.web.stats;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * Ponto de entrada do WebSocket {@code /ws/stats}.
 * <p>
 * Só regista quem se liga e quem se desliga; o envio das estatísticas é feito
 * pelo {@link StatsRelay}. A comunicação é num só sentido (servidor → browser),
 * por isso as mensagens vindas do browser são ignoradas.
 */
@Component
public class StatsWebSocketHandler extends TextWebSocketHandler {

    private final StatsRelay relay;

    public StatsWebSocketHandler(StatsRelay relay) {
        this.relay = relay;
    }

    @Override
    // Chamado quando um browser abre o WebSocket /ws/stats.
    public void afterConnectionEstablished(WebSocketSession session) {
        relay.addSession(session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        relay.removeSession(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        relay.removeSession(session);
    }
}
