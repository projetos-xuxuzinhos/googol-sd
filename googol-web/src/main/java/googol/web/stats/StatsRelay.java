package googol.web.stats;

import googol.common.StatsCallback;
import googol.common.SystemStats;
import googol.web.service.GatewayService;
import googol.web.service.GatewayUnavailableException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.thymeleaf.ITemplateEngine;
import org.thymeleaf.context.Context;

import java.io.IOException;
import java.rmi.RemoteException;
import java.rmi.server.UnicastRemoteObject;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Estatísticas em tempo real (funcionalidade 6): liga o <b>callback RMI</b> da
 * Gateway aos <b>WebSockets</b> dos browsers.
 *
 * <pre>
 *  Gateway ──callback RMI (onStatsUpdate)──► StatsRelay ──WebSocket──► browsers
 * </pre>
 *
 * <ol>
 *   <li>Ao arrancar, exporta um objeto {@link StatsCallback} (como o Cliente da
 *       Meta 1) e subscreve-o na Gateway. A subscrição é confirmada de
 *       {@code googol.stats.resubscribe.ms} em {@code googol.stats.resubscribe.ms}
 *       ms: a Gateway ignora repetições, e assim, se ela reiniciar, a subscrição
 *       é refeita sozinha. Isto <b>não</b> é refrescamento periódico das
 *       estatísticas: a Gateway só chama o callback quando algo muda.</li>
 *   <li>Quando a Gateway chama {@code onStatsUpdate}, as estatísticas são
 *       convertidas em HTML com o mesmo fragmento Thymeleaf usado na página
 *       inicial ({@code fragments/estatisticas.html}) e enviadas a todos os
 *       browsers ligados ao WebSocket {@code /ws/stats}.</li>
 *   <li>Um browser que se liga recebe logo o último HTML enviado.</li>
 * </ol>
 * Se a Gateway deixar de responder, os browsers recebem um aviso; quando ela
 * voltar, recebem as estatísticas atuais.
 */
// Ponte callback RMI (Gateway) → WebSocket (browsers): server push das estatísticas, sem o browser ter de perguntar.
@Component
public class StatsRelay implements InitializingBean, DisposableBean {

    /** Tempo máximo (ms) à espera de um browser lento antes de desistir dele. */
    private static final int SEND_TIME_LIMIT_MS = 5000;
    /** Máximo de bytes em espera para um browser lento. */
    private static final int BUFFER_LIMIT_BYTES = 512 * 1024;

    private final GatewayService gatewayService;
    private final ITemplateEngine templateEngine;
    private final String rmiHostname;
    private final long resubscribeMs;

    /** Browsers ligados ao WebSocket (id da sessão -> sessão). ConcurrentHashMap: usado por várias threads. */
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

    /** Objeto que a Gateway chama pela rede (o lado "servidor" do callback; implementa StatsCallback). */
    private final Receiver receiver = new Receiver();

    /** Thread própria que renova a subscrição na Gateway de X em X ms. */
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "stats-resubscribe");
        // Thread "daemon": não impede o programa de terminar quando o resto acaba.
        t.setDaemon(true);
        return t;
    });

    /** Último HTML enviado (para quem se liga depois). */
    private volatile String lastHtml;
    /** true enquanto a Gateway não responder. */
    private volatile boolean gatewayDown;

    /** O Spring injeta o GatewayService, o motor do Thymeleaf e os valores do application.properties. */
    public StatsRelay(GatewayService gatewayService,
                      ITemplateEngine templateEngine,
                      @Value("${googol.rmi.hostname}") String rmiHostname,
                      @Value("${googol.stats.resubscribe.ms}") long resubscribeMs) {
        this.gatewayService = gatewayService;
        this.templateEngine = templateEngine;
        this.rmiHostname = rmiHostname;
        this.resubscribeMs = resubscribeMs;
    }

    // ------------------------------------------------------------------
    // Ciclo de vida (chamado pelo Spring ao arrancar / ao desligar)
    // ------------------------------------------------------------------

    /** Chamado pelo Spring ao arrancar: exporta o callback RMI e começa a subscrever na Gateway. */
    @Override
    public void afterPropertiesSet() throws RemoteException {
        // java.rmi.server.hostname: IP escrito na referência remota do callback; é para este IP que a
        // Gateway se liga para chamar onStatsUpdate. Com 2 máquinas tem de ser o IP desta máquina.
        System.setProperty("java.rmi.server.hostname", rmiHostname);
        // Exporta o callback: o objeto fica à escuta na rede e passa a poder ser invocado pela Gateway.
        UnicastRemoteObject.exportObject(receiver, 0); // 0 = porto escolhido pelo sistema
        // Renova a subscrição de 3 em 3 s, para o caso de a Gateway reiniciar e esquecer os subscritores.
        // Não é polling: as estatísticas só chegam quando a Gateway chama o callback.
        scheduler.scheduleWithFixedDelay(this::subscribeOnce, 0, resubscribeMs, TimeUnit.MILLISECONDS);
    }

    /** Chamado pelo Spring ao desligar: cancela a subscrição e retira o callback do RMI. */
    @Override
    public void destroy() {
        scheduler.shutdownNow();
        try {
            gatewayService.unsubscribeStats(receiver);
        } catch (GatewayUnavailableException e) {
            // a Gateway já não responde: ela retira-nos quando o callback falhar
        }
        try {
            UnicastRemoteObject.unexportObject(receiver, true);
        } catch (RemoteException e) {
            // já não estava exportado
        }
    }

    // ------------------------------------------------------------------
    // Lado RMI
    // ------------------------------------------------------------------

    /** Objeto remoto chamado pela Gateway sempre que as estatísticas mudam. */
    private class Receiver implements StatsCallback {
        // Método invocado PELA GATEWAY, pela rede (callback RMI), sempre que as estatísticas mudam.
        @Override
        public void onStatsUpdate(SystemStats stats) {
            gatewayDown = false;
            publish(stats, null);
        }
    }

    /** Subscreve (ou confirma a subscrição) na Gateway; se ela não responder, avisa os browsers. */
    private void subscribeOnce() {
        try {
            gatewayService.subscribeStats(receiver);
            if (gatewayDown) {
                // A Gateway voltou. Se não tinha reiniciado, ainda nos tinha como
                // subscritor e não envia nada novo: pedimos as estatísticas atuais.
                gatewayDown = false;
                publish(gatewayService.getStats(), null);
            }
        } catch (GatewayUnavailableException e) {
            if (!gatewayDown) {
                gatewayDown = true;
                publish(null, "Gateway indisponível: as estatísticas voltam a ser atualizadas quando ela regressar.");
            }
        }
    }

    // ------------------------------------------------------------------
    // Lado WebSocket
    // ------------------------------------------------------------------

    /** Browser novo no WebSocket: guarda a sessão e envia-lhe logo o último estado. */
    public void addSession(WebSocketSession session) {
        // Decorator: torna o envio seguro quando duas threads enviam ao mesmo tempo para o mesmo
        // browser (a do callback RMI e a da ligação nova).
        WebSocketSession safe = new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, BUFFER_LIMIT_BYTES);
        sessions.put(session.getId(), safe);
        String html = lastHtml;
        if (html != null) {
            send(safe, html);
        }
    }

    /** Um browser desligou-se. */
    public void removeSession(WebSocketSession session) {
        sessions.remove(session.getId());
    }

    /**
     * Gera o HTML das estatísticas e envia-o a todos os browsers ligados.
     * Se o HTML for igual ao último enviado (por exemplo, a Gateway voltou e
     * mandou as mesmas estatísticas), não envia nada: os browsers só recebem
     * mensagens quando algo mudou.
     */
    private synchronized void publish(SystemStats stats, String error) {
        String html = render(stats, error);
        // Só envia aos browsers se algo mudou (HTML diferente do último enviado).
        if (html.equals(lastHtml)) {
            return;
        }
        lastHtml = html;
        for (WebSocketSession session : sessions.values()) {
            send(session, html);
        }
    }

    /**
     * Envia o HTML das estatísticas a uma sessão WebSocket. Se a sessão já estiver
     * fechada, ou o envio falhar (browser fechado ou demasiado lento), a sessão é
     * retirada da lista, para não atrasar os envios às outras.
     */
    private void send(WebSocketSession session, String html) {
        try {
            if (session.isOpen()) {
                // Push: envia a mensagem pelo WebSocket já aberto, sem o browser ter pedido.
                session.sendMessage(new TextMessage(html));
            } else {
                sessions.remove(session.getId());
            }
        } catch (IOException | RuntimeException e) {
            sessions.remove(session.getId()); // browser fechado ou demasiado lento
        }
    }

    /**
     * Converte as estatísticas em HTML usando só o fragmento "estatisticas" do
     * template {@code fragments/estatisticas.html} (o mesmo que a página inicial usa).
     */
    private String render(SystemStats stats, String error) {
        Context context = new Context(Locale.of("pt", "PT"));
        context.setVariable("stats", stats);
        context.setVariable("statsErro", error);
        // Gera só o fragmento "estatisticas" do template: o mesmo HTML que a página inicial mostra (View do MVC).
        return templateEngine.process("fragments/estatisticas", Set.of("estatisticas"), context);
    }
}
