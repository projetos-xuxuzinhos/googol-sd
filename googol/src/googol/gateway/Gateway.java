package googol.gateway;

import googol.common.BarrelInterface;
import googol.common.Config;
import googol.common.GatewayInterface;
import googol.common.Persistence;
import googol.common.QueueInterface;
import googol.common.SearchPage;
import googol.common.StatsCallback;
import googol.common.SystemStats;
import googol.common.Tokenizer;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Files;
import java.nio.file.Path;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * RPC/RMI Gateway — a porta de entrada do Googol.
 * <p>
 * Tem três papéis:
 * <ol>
 * <li><b>Para os Clientes</b> ({@link GatewayInterface}): reencaminha pesquisas
 * e pedidos de backlinks para um Storage Barrel ativo (round-robin), com
 * <b>failover</b> — se o Barrel escolhido falhar, tenta o seguinte.</li>
 * <li><b>Para os Downloaders</b> ({@link QueueInterface}): guarda a fila de
 * URLs.</li>
 * <li><b>Para os Barrels</b>: mantém a lista de Barrels ativos (os Barrels
 * registam-se aqui periodicamente).</li>
 * </ol>
 * A Gateway <b>não guarda o índice</b>. Guarda em disco apenas a fila de URLs,
 * os URLs já conhecidos e a contagem de pesquisas, para recuperar se avariar.
 * <p>
 * <b>Como correr:</b>
 * 
 * <pre>
 *   java -cp "out;lib\*" googol.gateway.Gateway [ficheiro.properties] [--reset]
 * </pre>
 */
public class Gateway extends UnicastRemoteObject implements GatewayInterface, QueueInterface {
    private static final long serialVersionUID = 1L;

    /** Uma chamada a um Barrel (usada pelo mecanismo de failover). */
    @FunctionalInterface
    private interface BarrelCall<T> {
        T call(BarrelInterface barrel) throws RemoteException;
    }

    /** Estado da Gateway que é gravado em disco. */
    private static class State implements Serializable {
        private static final long serialVersionUID = 1L;
        /** Fila de URLs por visitar. */
        final ArrayDeque<String> queue = new ArrayDeque<>();
        /**
         * Todos os URLs que já entraram na fila (evita visitar a mesma página duas
         * vezes).
         */
        final Set<String> known = new HashSet<>();
        /** Pesquisa (termos separados por espaço) -> número de vezes que foi feita. */
        final Map<String, Integer> searchCounts = new HashMap<>();
    }

    /** Acumulador do tempo de resposta de um Barrel. */
    private static class ResponseTime {
        /** Soma dos tempos de resposta medidos (em nanossegundos). */
        private long totalNanos;
        /** Número de pesquisas medidas. */
        private long count;

        /** Junta mais uma medição (chamado depois de cada pesquisa respondida pelo Barrel). */
        synchronized void add(long nanos) {
            totalNanos += nanos;
            count++;
        }

        /** Média em décimas de segundo (1 décima = 100 000 000 nanossegundos). */
        synchronized double averageDeciseconds() {
            return count == 0 ? 0.0 : (double) totalNanos / count / 100_000_000.0;
        }
    }

    /** Ficheiro onde o estado é gravado (gateway.state.file). */
    private final transient Path stateFile;
    /** Fila de URLs, URLs conhecidos e contagem de pesquisas (protegidos pelo cadeado da Gateway). */
    private final transient State state;

    /** Barrels ativos: id -> referência remota. */
    private final transient Map<String, BarrelInterface> barrels = new ConcurrentHashMap<>();
    /** Tempo médio de resposta a pesquisas, por Barrel (para as estatísticas). */
    private final transient Map<String, ResponseTime> responseTimes = new ConcurrentHashMap<>();
    /** Contador do round-robin: cada pedido começa no Barrel seguinte ao do pedido anterior. */
    private final transient AtomicInteger roundRobin = new AtomicInteger();

    /** Clientes registados para receber estatísticas por callback. */
    private final transient CopyOnWriteArrayList<StatsCallback> subscribers = new CopyOnWriteArrayList<>();
    /**
     * Últimas estatísticas enviadas (só usada pela thread do {@link #notifier}).
     */
    private transient SystemStats lastStats;
    /**
     * Thread única que calcula e envia as estatísticas. Assim, as pesquisas
     * dos clientes não ficam à espera dos callbacks.
     */
    private final transient ExecutorService notifier = Executors.newSingleThreadExecutor();
    /** Thread que verifica periodicamente os Barrels (ver {@link #startMonitor(long)}). */
    private final transient ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor();

    /** Intervalo de gravação do estado usado quando não se indica outro. */
    public static final long DEFAULT_SAVE_INTERVAL_MS = 1000;

    /**
     * O estado mudou desde a última gravação? (protegido pelo cadeado da Gateway)
     */
    private transient boolean dirty = false;
    /** Thread que grava o estado periodicamente (ver {@link #flush()}). */
    private final transient ScheduledExecutorService saver = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "gateway-save");
        // Thread "daemon": não impede o programa de terminar quando o resto acaba.
        t.setDaemon(true);
        return t;
    });

    /**
     * @param stateFile ficheiro onde a Gateway guarda o seu estado
     * @param reset     se {@code true}, apaga o estado anterior
     */
    public Gateway(Path stateFile, boolean reset) throws IOException {
        this(stateFile, reset, DEFAULT_SAVE_INTERVAL_MS);
    }

    /**
     * @param stateFile      ficheiro onde a Gateway guarda o seu estado
     * @param reset          se {@code true}, apaga o estado anterior
     * @param saveIntervalMs de quanto em quanto tempo o estado alterado é gravado
     */
    public Gateway(Path stateFile, boolean reset, long saveIntervalMs) throws IOException {
        super();
        this.stateFile = stateFile;
        if (reset) {
            Files.deleteIfExists(stateFile);
        }
        this.state = loadState();
        saver.scheduleWithFixedDelay(this::flush, saveIntervalMs, saveIntervalMs, TimeUnit.MILLISECONDS);
    }

    // ------------------------------------------------------------------
    // Fila de URLs (QueueInterface + indexURL)
    // ------------------------------------------------------------------

    /**
     * Pedido de indexação feito por um utilizador (consola ou site).
     * <p>
     * O URL é validado e normalizado; se ainda não for conhecido, entra no
     * <b>início</b> da fila (passa à frente dos URLs encontrados pelos
     * Downloaders) e o estado é gravado logo em disco.
     *
     * @return {@code true} se o URL foi aceite; {@code false} se já era conhecido
     * @throws IllegalArgumentException se o URL não começar por http:// ou https://
     */
    @Override
    public boolean indexURL(String url) throws RemoteException {
        String normalized = normalizeUrl(url);
        if (normalized == null) {
            throw new IllegalArgumentException("URL inválido (tem de começar por http:// ou https://): " + url);
        }
        synchronized (this) {
            if (!state.known.add(normalized)) {
                return false;
            }
            state.queue.addFirst(normalized); // pedidos do utilizador têm prioridade
            markDirty();
        }
        flush(); // um pedido do utilizador nunca se pode perder: grava já (fora do cadeado)
        System.out.println("[Gateway] Novo URL para indexar (pedido do utilizador): " + normalized);
        return true;
    }

    /**
     * Entrega o próximo URL da fila a um Downloader (ou {@code null} se a fila
     * estiver vazia).
     * <p>
     * É {@code synchronized}: a Gateway atende um Downloader de cada vez, por isso
     * cada URL é retirado da fila uma única vez e entregue a um só Downloader,
     * mesmo com vários Downloaders e várias threads a pedir ao mesmo tempo.
     */
    @Override
    public synchronized String takeURL() throws RemoteException {
        String url = state.queue.pollFirst();
        if (url != null) {
            markDirty();
        }
        return url;
    }

    /**
     * Recebe as ligações encontradas numa página por um Downloader (indexação
     * iterativa). Os URLs ainda não conhecidos vão para o <b>fim</b> da fila;
     * os repetidos são ignorados, para nenhuma página ser visitada duas vezes.
     */
    @Override
    public synchronized void addURLs(List<String> urls) throws RemoteException {
        boolean changed = false;
        for (String url : urls) {
            String normalized = normalizeUrl(url);
            if (normalized != null && state.known.add(normalized)) {
                state.queue.addLast(normalized);
                changed = true;
            }
        }
        if (changed) {
            markDirty();
        }
    }

    /**
     * Normaliza um URL: tira espaços e a parte depois de '#' (que aponta para
     * uma secção da mesma página). Devolve {@code null} se não for http(s).
     */
    private static String normalizeUrl(String url) {
        if (url == null) {
            return null;
        }
        String u = url.trim();
        int hash = u.indexOf('#');
        if (hash >= 0) {
            u = u.substring(0, hash);
        }
        if (!(u.startsWith("http://") || u.startsWith("https://"))) {
            return null;
        }
        return u;
    }

    // ------------------------------------------------------------------
    // Registo de Barrels
    // ------------------------------------------------------------------

    /**
     * Chamado periodicamente por cada Barrel para se anunciar. Guarda a sua
     * referência remota; se for um Barrel novo (ou um que reiniciou e tem uma
     * referência nova), as estatísticas são atualizadas.
     */
    @Override
    public void registerBarrel(String barrelId, BarrelInterface barrel) throws RemoteException {
        BarrelInterface previous = barrels.put(barrelId, barrel);
        if (previous == null || !previous.equals(barrel)) {
            System.out.println("[Gateway] Barrel registado: " + barrelId);
            requestStatsRefresh();
        }
    }

    /**
     * Lista de Barrels ativos com as referências remotas, usada pelos Downloaders
     * para saberem a quem enviar as páginas (reliable multicast). Devolve uma
     * cópia, que é enviada por valor pelo RMI.
     */
    @Override
    public Map<String, BarrelInterface> getBarrels() throws RemoteException {
        return new HashMap<>(barrels);
    }

    /**
     * Retira um Barrel que falhou (mas só se a referência guardada for a mesma que
     * falhou).
     */
    private void removeBarrel(String barrelId, BarrelInterface barrel) {
        if (barrels.remove(barrelId, barrel)) {
            System.out.println("[Gateway] Barrel removido (não responde): " + barrelId);
            requestStatsRefresh();
        }
    }

    // ------------------------------------------------------------------
    // Pesquisa e backlinks (com balanceamento e failover)
    // ------------------------------------------------------------------

    /**
     * Pesquisa de um utilizador: normaliza os termos, conta a pesquisa para o top
     * 10 e reencaminha-a para um Barrel (round-robin com failover). No fim pede
     * que as estatísticas sejam recalculadas, porque o top 10 e os tempos de
     * resposta podem ter mudado.
     *
     * @param pageNumber página pedida (0 = primeira), com 10 resultados cada
     */
    @Override
    public SearchPage search(List<String> terms, int pageNumber) throws RemoteException {
        // Os termos são divididos com a mesma regra usada na indexação (Tokenizer):
        // Exemplos: "Coimbra!" -> "coimbra"; "rock-n-roll" -> "rock", "n", "roll".
        List<String> normalized = new ArrayList<>();
        for (String term : terms) {
            for (String t : Tokenizer.tokens(term)) {
                if (!normalized.contains(t)) {
                    normalized.add(t);
                }
            }
        }
        if (normalized.isEmpty()) {
            return new SearchPage(new ArrayList<>(), 0, 0);
        }
        // Só conta para as "pesquisas mais comuns" quando se pede a 1.ª página
        // (avançar nas páginas não é uma pesquisa nova).
        if (pageNumber == 0) {
            synchronized (this) {
                // merge: se a pesquisa ainda não existe fica com 1; se já existe, soma-se 1 ao valor atual.
                state.searchCounts.merge(String.join(" ", normalized), 1, Integer::sum);
                markDirty();
            }
        }
        SearchPage result = callBarrel(barrel -> barrel.search(normalized, pageNumber), true);
        requestStatsRefresh();
        return result;
    }

    /** Páginas com ligação para {@code url}, pedidas a um Barrel (round-robin com failover). */
    @Override
    public List<String> getBacklinks(String url) throws RemoteException {
        return callBarrel(barrel -> barrel.getBacklinks(url), false);
    }

    /**
     * Executa {@code call} num Barrel ativo, escolhido por <b>round-robin</b>
     * (cada pedido começa no Barrel seguinte ao do pedido anterior).
     * <p>
     * <b>Failover:</b> se o Barrel falhar ({@link RemoteException}),
     * é retirado da lista e o mesmo pedido é feito ao Barrel seguinte. O
     * cliente só recebe um erro se <b>todos</b> os Barrels falharem.
     *
     * @param measure se {@code true}, mede o tempo de resposta (para as
     *                estatísticas)
     */
    private <T> T callBarrel(BarrelCall<T> call, boolean measure) throws RemoteException {
        List<Map.Entry<String, BarrelInterface>> active = new ArrayList<>(barrels.entrySet());
        // Ordenados pelo id, para a ordem do round-robin ser sempre a mesma (barrel1, barrel2, ...).
        active.sort(Map.Entry.comparingByKey());
        if (active.isEmpty()) {
            throw new RemoteException("Nenhum Storage Barrel disponível de momento.");
        }
        // Barrel por onde começar: o contador sobe 1 a cada pedido e o resto da divisão pelo
        // número de Barrels dá 0, 1, 0, 1, ... (floorMod em vez de % para nunca dar negativo,
        // mesmo que o contador ultrapasse o maior int e passe a negativo).
        int start = Math.floorMod(roundRobin.getAndIncrement(), active.size());
        for (int i = 0; i < active.size(); i++) {
            Map.Entry<String, BarrelInterface> entry = active.get((start + i) % active.size());
            long t0 = System.nanoTime();
            try {
                T result = call.call(entry.getValue());
                if (measure) {
                    // Tempo desta resposta (agora - t0), juntado à média deste Barrel.
                    responseTimes.computeIfAbsent(entry.getKey(), k -> new ResponseTime()).add(System.nanoTime() - t0);
                }
                return result;
            } catch (RemoteException e) {
                System.out.println("[Gateway] " + entry.getKey() + " falhou ("
                        + e.getClass().getSimpleName() + "). A tentar outro Barrel...");
                removeBarrel(entry.getKey(), entry.getValue());
            }
        }
        throw new RemoteException("Todos os Storage Barrels falharam.");
    }

    // ------------------------------------------------------------------
    // Estatísticas
    // ------------------------------------------------------------------

    /** Estatísticas atuais, calculadas no momento (pedido direto, sem callback). */
    @Override
    public SystemStats getStats() throws RemoteException {
        return buildStats();
    }

    /**
     * Regista um cliente para receber estatísticas.
     * É idempotente/invariável: subscrever duas vezes não duplica nada. Isto
     * permite ao cliente voltar a subscrever
     * periodicamente — se a Gateway tiver reiniciado (e perdido a lista de
     * subscritores), a subscrição é refeita sozinha.
     */
    @Override
    public void subscribeStats(StatsCallback callback) throws RemoteException {
        // addIfAbsent só junta o callback se ainda não estiver na lista (devolve false se já estava).
        if (subscribers.addIfAbsent(callback)) {
            // Novo subscritor: envia-lhe logo as estatísticas atuais.
            notifier.submit(() -> {
                SystemStats stats = lastStats != null ? lastStats : buildStats();
                sendStats(callback, stats);
            });
        }
    }

    /** Deixa de enviar estatísticas a este cliente. */
    @Override
    public void unsubscribeStats(StatsCallback callback) throws RemoteException {
        subscribers.remove(callback);
    }

    /**
     * Pede (sem esperar) que as estatísticas sejam recalculadas e, se mudaram,
     * enviadas.
     */
    private void requestStatsRefresh() {
        if (!notifier.isShutdown()) {
            notifier.submit(this::refreshAndPush);
        }
    }

    /**
     * Recalcula as estatísticas e envia-as aos subscritores <b>apenas se
     * mudaram</b> desde o último envio (sem refrescamento periódico). É este
     * callback que o servidor Web recebe por RMI e reencaminha por WebSocket.
     */
    private void refreshAndPush() {
        SystemStats stats = buildStats();
        if (stats.equals(lastStats)) {
            return;
        }
        lastStats = stats;
        for (StatsCallback callback : subscribers) {
            sendStats(callback, stats);
        }
    }

    /**
     * Envia as estatísticas a um subscritor, invocando remotamente o seu
     * {@code onStatsUpdate}. Se o subscritor já não responder (o cliente fechou),
     * é retirado da lista.
     */
    private void sendStats(StatsCallback callback, SystemStats stats) {
        try {
            // Invocação remota do callback no cliente (ClientMenu ou servidor Web).
            callback.onStatsUpdate(stats);
        } catch (RemoteException e) {
            subscribers.remove(callback); // o cliente já não existe
        }
    }

    /**
     * Constrói as estatísticas. Pergunta o tamanho do índice a cada Barrel;
     * os que não respondem são retirados da lista de ativos.
     */
    private SystemStats buildStats() {
        List<String> top;
        synchronized (this) {
            List<Map.Entry<String, Integer>> entries = new ArrayList<>(state.searchCounts.entrySet());
            // Ordena as pesquisas pelo número de vezes (da mais feita para a menos feita);
            // em caso de empate, por ordem alfabética.
            entries.sort(Map.Entry.<String, Integer>comparingByValue().reversed()
                    .thenComparing(Map.Entry.comparingByKey()));
            top = new ArrayList<>();
            for (int i = 0; i < Math.min(10, entries.size()); i++) {
                top.add(entries.get(i).getKey() + " (" + entries.get(i).getValue() + ")");
            }
        }
        Map<String, Integer> sizes = new TreeMap<>();
        Map<String, Double> times = new TreeMap<>();
        for (Map.Entry<String, BarrelInterface> entry : new ArrayList<>(barrels.entrySet())) {
            try {
                sizes.put(entry.getKey(), entry.getValue().getIndexSize());
                ResponseTime rt = responseTimes.get(entry.getKey());
                times.put(entry.getKey(), rt == null ? 0.0 : rt.averageDeciseconds());
            } catch (RemoteException e) {
                removeBarrel(entry.getKey(), entry.getValue());
            }
        }
        return new SystemStats(top, sizes, times);
    }

    /**
     * Arranca a verificação periódica dos Barrels (deteta Barrels que avariaram
     * e mudanças no tamanho dos índices). Os clientes só são avisados se algo
     * mudar.
     */
    public void startMonitor(long intervalMs) {
        monitor.scheduleWithFixedDelay(this::requestStatsRefresh, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
    }

    /**
     * Grava o estado pendente, pára as threads internas e retira a Gateway do RMI
     * (usado nos testes).
     */
    public void shutdown() {
        saver.shutdown(); // não interrompe uma gravação em curso: espera que acabe
        try {
            saver.awaitTermination(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        flush();
        monitor.shutdownNow();
        notifier.shutdownNow();
        try {
            UnicastRemoteObject.unexportObject(this, true);
        } catch (RemoteException e) {
            // já não estava exportada
        }
    }

    // ------------------------------------------------------------------
    // Persistência
    // ------------------------------------------------------------------
    /*
     * Gravação do estado.
     *
     * Gravar o ficheiro inteiro a cada takeURL/addURLs tornava a Gateway cada vez
     * mais lenta à medida que a fila crescia (180 ms por takeURL com 100 000 URLs
     * conhecidos, sempre com o cadeado da Gateway fechado). Por isso:
     * - takeURL, addURLs e as pesquisas só MARCAM o estado como alterado;
     * - uma thread grava-o de saveIntervalMs em saveIntervalMs, se tiver mudado;
     * - um pedido de indexação do UTILIZADOR é gravado de imediato (nunca se
     * perde).
     * Num crash perde-se no máximo o último intervalo: URLs já entregues voltam a
     * estar na fila (são indexados outra vez, sem efeito no índice, que é feito de
     * conjuntos) e alguns links descobertos nesse intervalo não chegam à fila.
     */

    /**
     * Marca o estado como alterado (gravado pela thread periódica). Chamado com o
     * cadeado da Gateway.
     */
    private void markDirty() {
        dirty = true;
    }

    /**
     * Garante que só uma thread escreve o ficheiro de cada vez (a thread periódica
     * e a de um pedido do utilizador podiam tentar ao mesmo tempo). Ordem dos
     * cadeados, sempre a mesma para não haver bloqueio mútuo: primeiro este,
     * depois o da Gateway.
     */
    private final transient Object writeLock = new Object();
    /**
     * Falhas de gravação seguidas (só se avisa a partir de
     * {@link #WARN_AFTER_FAILURES}).
     */
    private transient int failedSaves = 0;
    private static final int WARN_AFTER_FAILURES = 5;

    /**
     * Grava o estado, se tiver mudado. A cópia do estado (serialização) é feita com
     * o cadeado da Gateway; a escrita no disco é feita FORA dele, para que os
     * Downloaders e as pesquisas nunca esperem pelo disco nem pelo antivírus.
     * <p>
     * Se a escrita falhar (por exemplo, no Windows, o antivírus a analisar o
     * ficheiro nesse instante), o estado volta a ficar marcado como alterado e é
     * gravado na volta seguinte. Só se avisa ao fim de {@value #WARN_AFTER_FAILURES} falhas
     * seguidas, porque aí o problema já não é passageiro (ex.: disco cheio).
     */
    private void flush() {
        synchronized (writeLock) {
            byte[] data;
            synchronized (this) {
                if (!dirty) {
                    return;
                }
                try {
                    data = Persistence.serialize(state);
                } catch (IOException e) {
                    System.err.println(
                            "[Gateway] Aviso: não foi possível preparar a gravação do estado (" + e.getMessage() + ")");
                    return;
                }
                dirty = false;
            }
            try {
                Persistence.saveBytes(data, stateFile);
                failedSaves = 0;
            } catch (IOException e) {
                synchronized (this) {
                    dirty = true; // tenta outra vez na próxima volta
                }
                failedSaves++;
                if (failedSaves >= WARN_AFTER_FAILURES) {
                    System.err.println("[Gateway] Aviso: o estado não é gravado há " + failedSaves
                            + " tentativas seguidas (" + e.getMessage() + ")");
                }
            }
        }
    }

    /**
     * Lê o estado gravado (fila, URLs conhecidos e contagem de pesquisas). Se o
     * ficheiro não existir ou não puder ser lido, começa com o estado vazio, para
     * a Gateway arrancar sempre.
     */
    private State loadState() {
        try {
            State loaded = Persistence.load(stateFile);
            return loaded != null ? loaded : new State();
        } catch (IOException | ClassNotFoundException e) {
            System.err.println("[Gateway] Aviso: não foi possível ler " + stateFile + " (" + e.getMessage()
                    + "). A começar com estado vazio.");
            return new State();
        }
    }

    /** Número de URLs na fila (para a mensagem de arranque e para os testes). */
    synchronized int queueSize() {
        return state.queue.size();
    }

    // ------------------------------------------------------------------
    // Arranque
    // ------------------------------------------------------------------

    /**
     * Arranca a Gateway: cria o RMI registry no porto configurado, regista lá a
     * Gateway com o seu nome e liga a verificação periódica dos Barrels.
     * <p>
     * {@code java.rmi.server.hostname} tem de ser definido antes de exportar o
     * objeto remoto: é o IP que vai dentro da referência remota que os outros
     * programas recebem (com 2 máquinas, o IP desta máquina na rede).
     *
     * @param args opcionalmente o ficheiro .properties e {@code --reset} (apaga o estado gravado)
     */
    public static void main(String[] args) {
        try {
            Config config = Config.load(args);
            boolean reset = Arrays.asList(args).contains("--reset");
            System.setProperty("java.rmi.server.hostname", config.get("rmi.hostname"));

            Gateway gateway = new Gateway(Path.of(config.get("gateway.state.file")), reset,
                    config.getInt("gateway.save.interval.ms", (int) DEFAULT_SAVE_INTERVAL_MS));
            int port = config.getInt("gateway.port");
            Registry registry = LocateRegistry.createRegistry(port);
            // Publica a Gateway no registry com o nome configurado: é este nome que os outros
            // programas usam no lookup. (rebind substitui um registo antigo com o mesmo nome.)
            registry.rebind(config.get("gateway.name"), gateway);
            gateway.startMonitor(config.getInt("gateway.monitor.interval.ms"));

            System.out.println("[Gateway] Pronta no porto " + port + " com o nome '" + config.get("gateway.name")
                    + "'. URLs na fila: " + gateway.queueSize() + (reset ? " (estado apagado com --reset)" : ""));
        } catch (Exception e) {
            System.err.println("[Gateway] Erro ao arrancar: " + e.getMessage());
            System.exit(1);
        }
    }
}
