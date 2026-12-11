package googol.web.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Integração REST com o GitHub, com autenticação OAuth 2.0 (fluxo "authorization code").
 * <p>
 * Tudo é feito com pedidos HTTP construídos à mão (sem bibliotecas de OAuth nem
 * SDK do GitHub), para que cada passo fique visível:
 * <ol>
 *   <li><b>Autorização</b> — o browser do utilizador é enviado para
 *       {@code https://github.com/login/oauth/authorize?client_id=...&redirect_uri=...&state=...}.
 *       O utilizador entra no GitHub e aceita dar acesso ao Googol.</li>
 *   <li><b>Callback</b> — o GitHub manda o browser de volta para o
 *       {@code redirect_uri} (o nosso {@code /github/callback}) com um
 *       {@code code} temporário e o mesmo {@code state}.</li>
 *   <li><b>Troca do código por um token</b> — o servidor (nunca o browser) faz
 *       {@code POST https://github.com/login/oauth/access_token} com o
 *       {@code client_id}, o {@code client_secret} e o {@code code}, e recebe um
 *       {@code access_token}.</li>
 *   <li><b>Pedido à API</b> — {@code GET https://api.github.com/search/code?q=...&per_page=5}
 *       com o cabeçalho {@code Authorization: Bearer <access_token>}. O endpoint
 *       de pesquisa de código exige utilizador autenticado.</li>
 * </ol>
 */
@Service
public class GitHubService {

    private static final Logger log = LoggerFactory.getLogger(GitHubService.class);

    // Endereços do GitHub: página de autorização, troca do code pelo token e API de pesquisa de código.
    private static final String AUTHORIZE_URL = "https://github.com/login/oauth/authorize";
    private static final String TOKEN_URL = "https://github.com/login/oauth/access_token";
    private static final String SEARCH_CODE_URL = "https://api.github.com/search/code";

    /** Cliente HTTP do Spring usado em todos os pedidos REST ao GitHub. */
    private final RestClient restClient;
    private final String clientId;
    private final String clientSecret;
    private final String redirectUri;
    private final String apiVersion;
    private final int results;

    /** Construtor usado pelo Spring, que lhe passa automaticamente as dependências (injeção de dependências). */
    public GitHubService(@Value("${googol.github.client-id:}") String clientId,
                         @Value("${googol.github.client-secret:}") String clientSecret,
                         @Value("${googol.github.redirect-uri}") String redirectUri,
                         @Value("${googol.github.api-version}") String apiVersion,
                         @Value("${googol.github.results}") int results) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.redirectUri = redirectUri;
        this.apiVersion = apiVersion;
        this.results = results;
        // Cliente HTTP do próprio Java, com limites de tempo para a página não ficar presa.
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(20));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    /** true se o Client ID e o Client Secret estiverem configurados (variáveis GITHUB_CLIENT_ID e GITHUB_CLIENT_SECRET). */
    public boolean isConfigured() {
        return clientId != null && !clientId.isBlank() && clientSecret != null && !clientSecret.isBlank();
    }

    /**
     * Passo 1 — endereço da página de autorização do GitHub.
     *
     * @param state valor aleatório guardado na sessão; o GitHub devolve-o no
     *              callback e assim confirmamos que a resposta é para este
     *              pedido (proteção contra CSRF)
     */
    // OAuth passo 1: monta o endereço para onde o browser é enviado, para o utilizador autorizar o Googol.
    public String authorizationUrl(String state) {
        // Não é pedido nenhum "scope" (lista de permissões): para pesquisar código público basta o
        // utilizador estar autenticado.
        return UriComponentsBuilder.fromUriString(AUTHORIZE_URL)
                .queryParam("client_id", clientId)
                // redirect_uri: para onde o GitHub manda o browser de volta (o nosso /github/callback).
                .queryParam("redirect_uri", redirectUri)
                .queryParam("state", state)
                .encode()
                .toUriString();
    }

    /**
     * Passo 3 — troca o {@code code} recebido no callback por um access token.
     *
     * @throws GitHubException se o GitHub recusar o código ou não responder
     */
    // OAuth passo 3: o servidor (nunca o browser) troca o code temporário pelo access token,
    // provando quem é com o client_id e o client_secret.
    public String exchangeCodeForToken(String code) {
        // Corpo em formato de formulário (application/x-www-form-urlencoded).
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("code", code);
        form.add("redirect_uri", redirectUri);
        try {
            Map<String, Object> response = restClient.post()
                    .uri(TOKEN_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON) // sem isto o GitHub responde em formato de formulário
                    .body(form)
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() { });
            // Resposta de sucesso: {"access_token": "...", "token_type": "bearer", "scope": ""}
            // Resposta de erro (também com HTTP 200): {"error": "bad_verification_code", ...}
            if (response != null && response.get("access_token") instanceof String token && !token.isBlank()) {
                return token;
            }
            Object error = response == null ? "resposta vazia" : response.get("error_description");
            throw new GitHubException("O GitHub recusou a autorização: " + error);
        } catch (RestClientException e) {
            log.warn("Falha ao obter o token do GitHub: {}", e.getMessage());
            throw new GitHubException("Não foi possível obter o token do GitHub.");
        }
    }

    /**
     * Passo 4 — pesquisa ficheiros de código com os termos e devolve os URLs
     * (no máximo {@code googol.github.results}).
     *
     * @throws GitHubTokenExpiredException se o token já não for válido (é preciso autorizar de novo)
     * @throws GitHubException             noutros erros
     */
    // OAuth passo 4: pedido à API do GitHub (GET /search/code) em nome do utilizador, com o access token.
    public List<String> searchCode(String accessToken, String query) {
        try {
            Map<String, Object> response = restClient.get()
                    // Constrói https://api.github.com/search/code?q=<termos>&per_page=5; o encode()
                    // trata dos espaços e acentos dos termos.
                    .uri(UriComponentsBuilder.fromUriString(SEARCH_CODE_URL)
                            .queryParam("q", query.trim())
                            .queryParam("per_page", results)
                            .encode()
                            .build()
                            .toUri())
                    // Bearer token: é assim que o access token é enviado ao GitHub em cada pedido.
                    .header("Authorization", "Bearer " + accessToken)
                    // Formato da resposta e versão da API pedidos pelo GitHub.
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", apiVersion)
                    .header("User-Agent", "Googol") // o GitHub exige um User-Agent
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() { });

            // Resposta: {"total_count": N, "items": [{"name": ..., "html_url": "https://github.com/...", ...}, ...]}
            List<String> urls = new ArrayList<>();
            if (response != null && response.get("items") instanceof List<?> items) {
                for (Object item : items) {
                    // html_url = endereço da página do ficheiro no GitHub; guardam-se até 5.
                    if (item instanceof Map<?, ?> file && file.get("html_url") instanceof String url) {
                        urls.add(url);
                        if (urls.size() == results) {
                            break;
                        }
                    }
                }
            }
            return urls;
        } catch (RestClientResponseException e) {
            log.warn("GitHub respondeu {}: {}", e.getStatusCode().value(), e.getResponseBodyAsString());
            // 401 = token inválido ou expirado: o controller pede nova autorização.
            if (e.getStatusCode().value() == 401) {
                throw new GitHubTokenExpiredException();
            }
            throw new GitHubException("O GitHub respondeu com o código " + e.getStatusCode().value()
                    + (e.getStatusCode().value() == 403 || e.getStatusCode().value() == 429
                       ? " (limite de pedidos atingido; tente daqui a um minuto)." : "."));
        } catch (RestClientException e) {
            log.warn("Falha ao contactar o GitHub: {}", e.getMessage());
            throw new GitHubException("Não foi possível contactar o GitHub.");
        }
    }

    /** Erro na comunicação com o GitHub (mensagem pronta a mostrar ao utilizador). */
    public static class GitHubException extends RuntimeException {
        public GitHubException(String message) {
            super(message);
        }
    }

    /** O access token deixou de ser válido: é preciso pedir nova autorização. */
    public static class GitHubTokenExpiredException extends GitHubException {
        public GitHubTokenExpiredException() {
            super("A autorização do GitHub expirou.");
        }
    }
}
