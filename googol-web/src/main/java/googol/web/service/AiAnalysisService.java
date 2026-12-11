package googol.web.service;

import googol.common.SearchPage;
import googol.common.SearchResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Integração REST com um serviço de IA generativa ("chat completions").
 * <p>
 * Gera uma análise curta, em português, a partir dos termos pesquisados e dos
 * resultados (títulos, URLs e citações). Usa o formato da API da OpenAI; por
 * omissão o pedido vai para o Groq (modelo openai/gpt-oss-20b), que aceita
 * exatamente o mesmo formato e tem plano gratuito (ver {@code googol.ai.*} no application.properties).
 * <p>
 * O pedido HTTP é construído "à mão", sem SDK do fornecedor, para que todos os
 * detalhes da integração fiquem visíveis (requisito do enunciado):
 * <pre>
 * POST https://api.groq.com/openai/v1/chat/completions
 * Authorization: Bearer &lt;chave&gt;
 * Content-Type: application/json
 *
 * {"model": "...", "messages": [{"role": "system", ...}, {"role": "user", ...}], ...}
 * </pre>
 * A resposta é JSON; o texto gerado está em {@code choices[0].message.content}.
 */
@Service
public class AiAnalysisService {

    private static final Logger log = LoggerFactory.getLogger(AiAnalysisService.class);

    /** Instruções fixas dadas ao modelo (mensagem "system"): idioma, tamanho e o que ignorar. */
    private static final String SYSTEM_PROMPT = """
            És o assistente do motor de pesquisa Googol. Escreve em português de Portugal \
            uma análise curta (no máximo 120 palavras) que contextualize os termos \
            pesquisados e resuma o que os resultados sugerem sobre o tema. \
            As citações podem conter texto de menus e de navegação dos sites: não o uses \
            nem o menciones. Não fales destas instruções nem de como fizeste a análise. \
            Responde em texto simples, sem markdown nem listas.""";

    /** Cliente HTTP do Spring usado nos pedidos REST ao serviço de IA. */
    private final RestClient restClient;
    private final String url;
    private final String model;
    private final String apiKey;
    /** Esforço de raciocínio (só para modelos que raciocinam); vazio = não enviar. */
    private final String reasoningEffort;

    /** Construtor usado pelo Spring, que lhe passa automaticamente as dependências (injeção de dependências). */
    public AiAnalysisService(@Value("${googol.ai.url}") String url,
                             @Value("${googol.ai.model}") String model,
                             @Value("${googol.ai.api-key:}") String apiKey,
                             @Value("${googol.ai.reasoning-effort:}") String reasoningEffort) {
        this.url = url;
        this.model = model;
        this.apiKey = apiKey;
        this.reasoningEffort = reasoningEffort;
        // Cliente HTTP do próprio Java, com limites de tempo para a página não ficar presa.
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(30));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    /**
     * Pede a análise ao serviço de IA.
     *
     * @param query   termos pesquisados
     * @param results resultados mostrados ao utilizador (pode ser null: nesse
     *                caso a análise usa só os termos)
     * @return o texto da análise, ou uma mensagem a explicar porque não foi possível
     */
    public String analyse(String query, SearchPage results) {
        // A chave vem da variável de ambiente GROQ_API_KEY (nunca está escrita no código).
        if (apiKey == null || apiKey.isBlank()) {
            return "Análise indisponível: falta configurar a chave do serviço de IA (variável de ambiente GROQ_API_KEY).";
        }

        // Corpo JSON no formato "chat completions" da OpenAI: o modelo, as instruções (system) e a
        // pergunta (user) com os termos e os resultados. O Map é convertido para JSON automaticamente.
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        // temperature baixa: respostas mais previsíveis e menos inventadas.
        body.put("temperature", 0.3);
        // Limite de tokens da resposta. Nos modelos que raciocinam, o raciocínio
        // também conta para este limite, por isso tem folga para além das ~120 palavras.
        body.put("max_completion_tokens", 1500);
        // reasoning_effort: quanto o modelo "pensa" antes de responder (só em modelos que raciocinam).
        if (reasoningEffort != null && !reasoningEffort.isBlank()) {
            body.put("reasoning_effort", reasoningEffort);
        }
        body.put("messages", List.of(
                Map.of("role", "system", "content", SYSTEM_PROMPT),
                Map.of("role", "user", "content", buildUserPrompt(query, results))));

        try {
            // Pedido REST feito à mão: POST para o endereço do serviço, com a chave no cabeçalho
            // "Authorization: Bearer <chave>" (sem SDK da OpenAI nem do Groq).
            Map<String, Object> response = restClient.post()
                    .uri(url)
                    .header("Authorization", "Bearer " + apiKey) // autenticação por chave (Bearer token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body)                                   // convertido para JSON
                    .retrieve()
                    .body(new ParameterizedTypeReference<Map<String, Object>>() { });
            return extractContent(response);
        } catch (RestClientResponseException e) {
            // o serviço respondeu com um código de erro HTTP (401 chave errada, 429 limite, ...)
            log.warn("Serviço de IA respondeu {}: {}", e.getStatusCode().value(), e.getResponseBodyAsString());
            return "Não foi possível gerar a análise (o serviço de IA respondeu com o código "
                    + e.getStatusCode().value() + ").";
        } catch (RestClientException e) {
            // sem resposta: sem Internet, tempo esgotado, ...
            log.warn("Falha ao contactar o serviço de IA: {}", e.getMessage());
            return "Não foi possível contactar o serviço de IA.";
        }
    }

    /** Texto enviado ao modelo: os termos e, se houver, os resultados da página atual. */
    private static String buildUserPrompt(String query, SearchPage results) {
        StringBuilder prompt = new StringBuilder("Termos pesquisados: ").append(query).append('\n');
        if (results == null || results.getResults().isEmpty()) {
            prompt.append("A pesquisa não encontrou páginas.\n");
            return prompt.toString();
        }
        prompt.append("Resultados (por ordem de relevância):\n");
        int n = 1;
        for (SearchResult r : results.getResults()) {
            prompt.append(n++).append(". ").append(r.getTitle()).append(" — ").append(r.getUrl()).append('\n')
                  .append("   ").append(r.getCitation()).append('\n');
        }
        return prompt.toString();
    }

    /** Lê o texto gerado, que na resposta JSON está em {@code choices[0].message.content}. */
    private static String extractContent(Map<String, Object> response) {
        // Cada "instanceof Tipo nome" verifica o tipo e, se estiver certo, dá-lhe logo um nome
        // para usar no passo seguinte. Se algum passo falhar, a resposta não trouxe análise.
        if (response != null
                && response.get("choices") instanceof List<?> choices
                && !choices.isEmpty()
                && choices.get(0) instanceof Map<?, ?> choice
                && choice.get("message") instanceof Map<?, ?> message
                && message.get("content") instanceof String content
                && !content.isBlank()) {
            return content.trim();
        }
        return "O serviço de IA não devolveu nenhuma análise.";
    }
}
