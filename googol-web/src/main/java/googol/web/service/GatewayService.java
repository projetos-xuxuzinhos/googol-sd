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
// Cliente RMI da Gateway: o servidor Web chama os mesmos métodos remotos (GatewayInterface) que o ClientMenu.
@Service
public class GatewayService {

    /** Número de tentativas por pedido: a 2.ª faz um lookup novo, para o caso de a Gateway ter reiniciado. */
    private static final int ATTEMPTS = 2;

    private final String host;
    private final int port;
    private final String name;

    /**
     * Referência remota (stub) para a Gateway: um objeto local que envia cada chamada
     * pela rede até à Gateway. Fica null enquanto não houver ligação.
     */
    private GatewayInterface gateway;

    /** O Spring cria esta classe uma só vez e injeta (@Value) os valores googol.gateway.* do application.properties. */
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
        // "coimbra  universidade" → ["coimbra", "universidade"]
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
    // Subscrição do callback: a partir daqui é a Gateway que chama o site quando as estatísticas mudam.
    public void subscribeStats(StatsCallback callback) {
        // call(...) espera uma chamada que devolve um valor; como subscribeStats não devolve
        // nada, a lambda devolve null.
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

    /** Uma chamada remota à Gateway escrita como lambda (ex.: g -> g.search(...)); pode lançar RemoteException. */
    @FunctionalInterface
    private interface RemoteCall<T> {
        T run(GatewayInterface gateway) throws RemoteException;
    }

    /**
     * Executa uma chamada remota com uma nova tentativa: se falhar, esquece a
     * referência antiga, faz {@code lookup} outra vez e repete.
     */
    // Ponto único das chamadas remotas: se houver RemoteException (Gateway em baixo ou reiniciada),
    // esquece a referência antiga, faz novo lookup e tenta outra vez.
    private <T> T call(RemoteCall<T> remoteCall) {
        Exception lastError = null;
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                return remoteCall.run(gateway());
            } catch (RemoteException | NotBoundException e) {
                // RemoteException: falha de rede ou da Gateway; NotBoundException: nome inexistente no registry.
                forgetGateway();
                lastError = e;
            }
        }
        // Esgotadas as tentativas: o controller apanha esta exceção e mostra uma mensagem ao utilizador.
        throw new GatewayUnavailableException(
                "Não foi possível contactar a Gateway em " + host + ":" + port + "/" + name, lastError);
    }

    /**
     * Devolve a referência remota, fazendo lookup se ainda não existir.
     * synchronized: várias threads do Tomcat (uma por pedido HTTP) podem chamar isto ao mesmo tempo.
     */
    private synchronized GatewayInterface gateway() throws RemoteException, NotBoundException {
        if (gateway == null) {
            // lookup: pede ao RMI registry (o "catálogo" de objetos remotos, porto 1099) o objeto com este nome.
            gateway = (GatewayInterface) LocateRegistry.getRegistry(host, port).lookup(name);
        }
        return gateway;
    }

    /** Descarta a referência antiga para o próximo pedido fazer um lookup novo. */
    private synchronized void forgetGateway() {
        gateway = null;
    }
}
