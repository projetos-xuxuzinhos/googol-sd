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

    /** Quem guarda as sessões abertas e lhes envia as estatísticas. */
    private final StatsRelay relay;

    /** Construtor usado pelo Spring, que lhe passa automaticamente as dependências (injeção de dependências). */
    public StatsWebSocketHandler(StatsRelay relay) {
        this.relay = relay;
    }

    /** Chamado quando um browser abre o WebSocket /ws/stats: a sessão passa a receber as estatísticas. */
    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        relay.addSession(session);
    }

    /** Chamado quando o browser fecha a página ou o separador: deixa de se enviar para esta sessão. */
    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        relay.removeSession(session);
    }

    /** Erro na ligação (ex.: rede caiu): a sessão é retirada; o browser volta a ligar-se sozinho. */
    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        relay.removeSession(session);
    }
}
