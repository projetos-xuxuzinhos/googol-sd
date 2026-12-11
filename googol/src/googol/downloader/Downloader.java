package googol.downloader;

import googol.common.Config;
import googol.common.IndexMessage;
import googol.common.PageData;
import googol.common.QueueInterface;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.IOException;
import java.rmi.NotBoundException;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Downloader (Web crawler) — obtém páginas Web e envia-as aos Storage Barrels.
 * <p>
 * Cada Downloader corre <b>várias threads em paralelo</b> ({@code downloader.threads});
 * podem também correr vários Downloaders em máquinas diferentes. Cada thread repete:
 * <ol>
 *   <li>pede um URL à fila da Gateway ({@code takeURL}, que entrega cada URL a um só Downloader);</li>
 *   <li>descarrega e analisa a página com o jsoup ({@link PageParser});</li>
 *   <li>envia a página a todos os Barrels por <b>reliable multicast</b> ({@link ReliableMulticast});</li>
 *   <li>junta as ligações encontradas à fila (indexação iterativa).</li>
 * </ol>
 * <b>Como correr:</b>
 * <pre>
 *   java -cp "out;lib\*" googol.downloader.Downloader [ficheiro.properties]
 * </pre>
 */
public class Downloader {

    /** Identificação enviada aos sites em cada pedido HTTP (cabeçalho User-Agent). */
    private static final String USER_AGENT = "GoogolBot/1.0 (projeto academico SD - UC)";

    /**
     * Identificador desta execução: id da configuração + instante de arranque
     * (ex.: "downloader1@1793040000000"). O instante é essencial: os números de
     * sequência recomeçam em 1 quando o Downloader reinicia, e sem ele os Barrels
     * julgariam que as mensagens novas eram duplicados das antigas.
     */
    private final String sessionId;
    /** Prefixo das mensagens no ecrã (ex.: "[downloader1] "). */
    private final String logPrefix;
    // Onde encontrar a Gateway no RMI registry (host, porto e nome).
    private final String gatewayHost;
    private final int gatewayPort;
    private final String gatewayName;
    /** Número de palavras da citação curta guardada para cada página. */
    private final int citationWords;
    /** Tempo máximo à espera de um site antes de desistir da página. */
    private final int timeoutMs;
    /** Intervalo entre tentativas (Gateway em baixo e retransmissões do multicast). */
    private final long retryDelayMs;

    /**
     * Número de sequência da próxima mensagem. É atómico porque as várias threads
     * de download incrementam-no ao mesmo tempo e cada mensagem tem de ter um
     * número diferente (é com ele que os Barrels detetam duplicados).
     */
    private final AtomicLong seqNumber = new AtomicLong();
    /** Envio fiável de cada página a todos os Barrels (filas de pendentes e retransmissão). */
    private final ReliableMulticast multicast;
    /** Threads de download e a thread de retransmissão (para as poder parar). */
    private final List<Thread> threads = new ArrayList<>();
    /**
     * Referência remota da Gateway, vista só através da {@link QueueInterface}
     * (o Downloader só precisa da fila de URLs e da lista de Barrels).
     * Fica a null quando falha, para se fazer novo lookup.
     */
    private volatile QueueInterface gateway;
    /** Passa a false em {@link #stop()}; as threads terminam no ciclo seguinte. */
    private volatile boolean running = true;
    /** Evita repetir o aviso de "Gateway indisponível" a cada tentativa. */
    private volatile boolean gatewayDownWarned = false;

    /**
     * Lê a configuração e prepara o multicast.
     * <p>
     * O grupo inicial do multicast é a lista {@code downloader.barrels}; a lista
     * de Barrels ativos (com as referências remotas) é pedida à Gateway sempre que
     * for preciso.
     */
    public Downloader(Config config) {
        String id = config.get("downloader.id");
        this.sessionId = id + "@" + System.currentTimeMillis();
        this.logPrefix = "[" + id + "] ";
        this.gatewayHost = config.get("gateway.host");
        this.gatewayPort = config.getInt("gateway.port");
        this.gatewayName = config.get("gateway.name");
        this.citationWords = config.getInt("downloader.citation.words");
        this.timeoutMs = config.getInt("downloader.timeout.ms");
        this.retryDelayMs = config.getInt("downloader.retry.delay.ms");
        // Lista separada por vírgulas, com ou sem espaços: "barrel1, barrel2" -> [barrel1, barrel2].
        List<String> barrelIds = Arrays.asList(config.get("downloader.barrels").split("\\s*,\\s*"));
        // A lambda diz ao multicast como obter a lista atualizada de Barrels ativos: pedindo-a à Gateway.
        this.multicast = new ReliableMulticast(() -> gateway().getBarrels(), barrelIds);
    }

    /** Arranca {@code workers} threads de download e a thread de retransmissão do multicast. */
    public void start(int workers) {
        for (int i = 1; i <= workers; i++) {
            // this::workerLoop = o método que cada thread vai executar.
            threads.add(new Thread(this::workerLoop, "downloader-worker-" + i));
        }
        threads.add(new Thread(this::retryLoop, "multicast-retry"));
        for (Thread t : threads) {
            t.start();
        }
        System.out.println(logPrefix + "Pronto com " + workers + " threads (sessão " + sessionId + ").");
    }

    /** Pára todas as threads (usado nos testes). */
    public void stop() {
        running = false;
        for (Thread t : threads) {
            t.interrupt();
        }
    }

    /** Número de mensagens que ainda não chegaram a um Barrel (usado nos testes). */
    public int pendingFor(String barrelId) {
        return multicast.pendingCount(barrelId);
    }

    /**
     * Trabalho de cada thread de download (há várias a correr em paralelo).
     * <p>
     * Em ciclo: pede um URL à Gateway com {@code takeURL()} (a Gateway entrega
     * cada URL a um só Downloader, por isso duas threads nunca descarregam a mesma
     * página) e processa-o. Se a fila estiver vazia, espera meio segundo.
     * <p>
     * Falhas: se a Gateway não responder, a referência é descartada e tenta-se de
     * novo passado {@code retryDelayMs} (quando ela voltar, o lookup é refeito).
     * Qualquer outro erro inesperado é mostrado e a thread continua.
     */
    private void workerLoop() {
        while (running) {
            try {
                String url = gateway().takeURL();
                gatewayDownWarned = false;
                if (url == null) {
                    Thread.sleep(500); // fila vazia: espera um pouco
                    continue;
                }
                process(url);
            } catch (RemoteException | NotBoundException e) {
                gateway = null; // força nova procura da Gateway (pode ter reiniciado)
                if (!gatewayDownWarned) {
                    gatewayDownWarned = true;
                    System.out.println(logPrefix + "Gateway indisponível. A tentar novamente...");
                }
                sleepQuietly(retryDelayMs);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                // Nunca deixar uma thread de download morrer por um erro inesperado numa página.
                System.out.println(logPrefix + "Erro inesperado (" + e.getClass().getSimpleName() + "): "
                        + e.getMessage() + ". A continuar.");
            }
        }
    }

    /** Descarrega, analisa, envia aos Barrels e junta as ligações à fila. */
    private void process(String url) throws RemoteException, NotBoundException {
        PageData page;
        try {
            Document doc = Jsoup.connect(url).userAgent(USER_AGENT).timeout(timeoutMs).get();
            page = PageParser.parse(url, doc, citationWords);
        } catch (IOException | RuntimeException e) {
            // Página inexistente, sem resposta, que não é HTML (PDF, imagem...) ou mal formada: ignora.
            System.out.println(logPrefix + "Ignorado " + url + " (" + e.getClass().getSimpleName() + ")");
            return;
        }
        // 1) Envia a página a todos os Barrels (reliable multicast). A mensagem leva o
        //    id desta sessão e um número de sequência, para os Barrels ignorarem duplicados.
        multicast.send(new IndexMessage(sessionId, seqNumber.incrementAndGet(), page));
        // 2) Indexação iterativa: as ligações encontradas vão para a fila da Gateway
        //    (a Gateway ignora as que já conhece).
        gateway().addURLs(page.getLinks());
        System.out.println(logPrefix + "Indexado " + url + " (" + page.getWords().size() + " palavras, "
                + page.getLinks().size() + " ligações)" + multicast.pendingSummary());
    }

    /**
     * Thread de retransmissão do reliable multicast.
     * <p>
     * De {@code retryDelayMs} em {@code retryDelayMs}, tenta entregar as mensagens
     * que ficaram pendentes porque um Barrel não respondeu (estava em baixo ou a
     * reiniciar). Assim, quando o Barrel volta, recebe todas as páginas que perdeu,
     * pela ordem original, mesmo que entretanto não haja páginas novas.
     */
    private void retryLoop() {
        while (running) {
            if (!sleepQuietly(retryDelayMs)) {
                return;
            }
            multicast.retryPending();
        }
    }

    /** Procura a Gateway no registry RMI (só quando ainda não a conhece). */
    private QueueInterface gateway() throws RemoteException, NotBoundException {
        QueueInterface g = gateway;
        if (g == null) {
            g = (QueueInterface) LocateRegistry.getRegistry(gatewayHost, gatewayPort).lookup(gatewayName);
            gateway = g;
        }
        return g;
    }

    /** @return {@code false} se a thread foi interrompida */
    private static boolean sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Arranca um Downloader com o número de threads indicado em
     * {@code downloader.threads}.
     *
     * @param args opcionalmente, o ficheiro .properties a usar
     */
    public static void main(String[] args) {
        try {
            Config config = Config.load(args);
            Downloader downloader = new Downloader(config);
            downloader.start(config.getInt("downloader.threads"));
        } catch (Exception e) {
            System.err.println("[Downloader] Erro ao arrancar: " + e.getMessage());
            System.exit(1);
        }
    }
}
