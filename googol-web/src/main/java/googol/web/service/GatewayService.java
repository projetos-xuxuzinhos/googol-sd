package googol.web.service;

import googol.common.GatewayInterface;
import googol.common.SearchPage;
import googol.common.StatsCallback;
import googol.common.SystemStats;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.util.Arrays;
import java.util.List;

/**
 * Ponte entre o servidor Web (Spring Boot) e a Gateway da Meta 1 (RMI).
 * <p>
 * Para a Gateway, o servidor Web é apenas <b>mais um cliente RMI</b>, igual ao
 * {@code ClientMenu} da consola: faz {@code lookup} da Gateway no RMI registry
 * e invoca os métodos da {@link GatewayInterface}. Assim, utilizadores Web e
 * utilizadores da consola veem exatamente a mesma informação.
 * <p>
 * A referência remota é guardada e reutilizada. Se uma chamada falhar (por
 * exemplo, porque a Gateway reiniciou), a referência é descartada e é feito um
 * novo {@code lookup} antes de desistir.
 * <p>
 * Os controllers nunca falam com o RMI diretamente: usam sempre esta classe.
 */
// Cliente RMI da Gateway: o servidor Web usa a mesma GatewayInterface que o ClientMenu.
@Service
public class GatewayService {

    /** Número de tentativas por pedido (a 2.ª tentativa faz um lookup novo). */
    private static final int ATTEMPTS = 2;

    private final String host;
    private final int port;
    private final String name;

    /** Referência remota para a Gateway (null enquanto não houver ligação). */
    private GatewayInterface gateway;

    /** Os valores vêm do application.properties (googol.gateway.*). */
    public GatewayService(@Value("${googol.gateway.host}") String host,
                          @Value("${googol.gateway.port}") int port,
                          @Value("${googol.gateway.name}") String name) {
        this.host = host;
        this.port = port;
        this.name = name;
    }

    /**
     * Funcionalidade 1 — pede à Gateway para indexar um URL (vai para o início da fila).
     *
     * @return {@code true} se o URL foi aceite; {@code false} se já era conhecido
     * @throws IllegalArgumentException se a Gateway recusar o URL (não começa por
     *         http:// ou https://). O RMI entrega esta exceção tal como a Gateway a lançou.
     */
    public boolean indexURL(String url) {
        return call(g -> g.indexURL(url));
    }

    /**
     * Funcionalidades 3 e 4 — pesquisa as páginas com <b>todos</b> os termos, já
     * ordenadas por relevância (nº de ligações recebidas) e cortadas de 10 em 10
     * pela Gateway.
     *
     * @param query      texto escrito pelo utilizador (separado em termos pelos espaços,
     *                   tal como no ClientMenu; a Gateway normaliza-os com o Tokenizer)
     * @param pageNumber página de resultados (0 = primeira)
     */
    public SearchPage search(String query, int pageNumber) {
        List<String> terms = Arrays.asList(query.trim().split("\\s+"));
        return call(g -> g.search(terms, pageNumber));
    }

    /** Funcionalidade 5 — páginas conhecidas que têm ligação para {@code url}. */
    public List<String> getBacklinks(String url) {
        return call(g -> g.getBacklinks(url));
    }

    /** Funcionalidade 6 — estatísticas atuais do sistema. */
    public SystemStats getStats() {
        return call(GatewayInterface::getStats);
    }

    /**
     * Funcionalidade 6 — regista {@code callback} na Gateway para receber as
     * estatísticas sempre que mudarem. A Gateway ignora subscrições repetidas,
     * por isso pode ser chamado periodicamente sem efeitos secundários.
     */
    // Regista o callback das estatísticas na Gateway (usado pelo StatsRelay).
    public void subscribeStats(StatsCallback callback) {
        call(g -> {
            g.subscribeStats(callback);
            return null;
        });
    }

    /** Cancela a subscrição feita com {@link #subscribeStats}. */
    public void unsubscribeStats(StatsCallback callback) {
        call(g -> {
            g.unsubscribeStats(callback);
            return null;
        });
    }

    // ------------------------------------------------------------------
    // Ligação RMI
    // ------------------------------------------------------------------

    /** Uma chamada remota à Gateway (pode lançar RemoteException). */
    @FunctionalInterface
    private interface RemoteCall<T> {
        T run(GatewayInterface gateway) throws RemoteException;
    }

    /**
     * Executa uma chamada remota com uma nova tentativa: se falhar, esquece a
     * referência antiga, faz {@code lookup} outra vez e repete.
     */
    // Ponto único das chamadas remotas: RemoteException → novo lookup e nova tentativa.
    private <T> T call(RemoteCall<T> remoteCall) {
        Exception lastError = null;
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                return remoteCall.run(gateway());
            } catch (RemoteException | NotBoundException e) {
                forgetGateway();
                lastError = e;
            }
        }
        throw new GatewayUnavailableException(
                "Não foi possível contactar a Gateway em " + host + ":" + port + "/" + name, lastError);
    }

    /** Devolve a referência remota, fazendo lookup no RMI registry se ainda não existir. */
    private synchronized GatewayInterface gateway() throws RemoteException, NotBoundException {
        if (gateway == null) {
            // lookup da Gateway no RMI registry (host, porto e nome vêm do application.properties).
            gateway = (GatewayInterface) LocateRegistry.getRegistry(host, port).lookup(name);
        }
        return gateway;
    }

    private synchronized void forgetGateway() {
        gateway = null;
    }
}
