# Googol — Relatório da Meta 2

**Sistemas Distribuídos 2026/27** · Universidade de Coimbra

| Nome | Número |
|---|---|
| Daniela Ramos Dias | 2024209417 |
| Diogo Filipe Samouco Silva | 2024216734 |

As instruções de instalação e execução estão no `README.md`. O código está
documentado em Javadoc (em português).

---

## 1. Arquitetura de software

O servidor Web (`googol-web`) é uma aplicação **Spring Boot + Thymeleaf** que atua
como **mais um cliente RMI** da Gateway da Meta 1. Não guarda dados próprios: todos
os pedidos são reencaminhados para a Gateway, pelo que os utilizadores Web e os da
consola veem a mesma informação. A Meta 1 **não precisou de alterações funcionais**.

```
Browser ──HTTPS / AJAX─►┐                       ┌──RMI──► Gateway ──► Barrels / Downloaders
Browser ◄──WebSocket────┤  Servidor Web (8443)  │◄─callback RMI (estatísticas)
                        └──REST (HTTPS)──► GitHub (OAuth 2.0) · Groq (IA)
```

### 1.1 MVC e organização do código

| Pacote / pasta | Papel | Conteúdo |
|---|---|---|
| `controller` | **Controllers** | `HomeController`, `IndexController`, `SearchController`, `AnalysisController`, `GitHubController` |
| `service` | Acesso a sistemas externos | `GatewayService` (RMI), `GitHubService` e `AiAnalysisService` (REST) |
| `stats` | Tempo real | `StatsRelay`, `StatsWebSocketHandler`, `WebSocketConfig` |
| `googol.common` (Meta 1) | **Models** | `SystemStats`, `SearchPage`, `SearchResult` (serializáveis, chegam por RMI); `LastSearch` guarda a última pesquisa na sessão |
| `templates/`, `static/css/` | **Views** | `index`, `search`, `backlinks`; fragmentos `cabecalho` e `estatisticas`; CSS adaptado a ecrãs pequenos (extra) |

Cada controller recebe o pedido, obtém os dados através de um *service*, coloca-os
no `Model` e escolhe a *view*. Os controllers nunca usam RMI nem HTTP diretamente.
O pacote `googol.common` é compilado a partir de `../googol/src` (plugin
`build-helper` no `pom.xml`), sem cópias, garantindo que as interfaces RMI são as
mesmas da Gateway.

| Pedido | Funcionalidade |
|---|---|
| `GET /` | Página inicial: indexar URL e estatísticas |
| `POST /index-url` | 1 — indexar URL (padrão *Post/Redirect/Get*) |
| — | 2 — indexação iterativa: feita pelos Downloaders da Meta 1, que tiram URLs da fila da Gateway e lá juntam as ligações encontradas; o site só acrescenta URLs à fila |
| `GET /search?q=&page=` | 3 e 4 — pesquisa, 10 resultados por página, por relevância |
| `GET /backlinks?url=` | 5 — páginas com ligação para um resultado |
| `GET /analysis` (AJAX) | Análise por IA |
| `POST /github/index`, `GET /github/callback` | Indexação de ficheiros do GitHub (OAuth 2.0) |
| `wss://…/ws/stats` | 6 — estatísticas em tempo real |

### 1.2 Processos, threads e sockets

- **Processos:** os da Meta 1 (Gateway, Barrels, Downloaders) e o servidor Web.
- **Threads:** o Tomcat atende cada pedido HTTP numa thread do seu *pool*; o RMI
  executa `onStatsUpdate` numa thread própria quando a Gateway faz o callback; a
  thread `stats-resubscribe` renova a subscrição na Gateway.
- **Sockets:** TCP 8443 (HTTPS e WebSocket seguro `wss`, com certificado
  autoassinado no `keystore.p12` — extra); TCP 1099 (registry RMI) e os portos dos
  objetos remotos; um porto escolhido pelo sistema para o callback exportado pelo
  servidor Web; HTTPS (443) para o GitHub e o Groq.

## 2. Integração do Spring Boot com o servidor RMI

O `GatewayService` (um `@Service`, criado uma vez pelo Spring) faz `lookup` da
Gateway no registry (`googol.gateway.host/port/name`) e guarda a referência
remota. Cada chamada (`indexURL`, `search`, `getBacklinks`, `getStats`,
`subscribeStats`) passa por um método comum que, perante uma `RemoteException`,
**descarta a referência, repete o `lookup` e tenta de novo** (útil quando a Gateway
reinicia). Se continuar a falhar, lança `GatewayUnavailableException`, que os
controllers apanham para mostrar uma mensagem em vez de uma página de erro. Exceções
de aplicação, como o `IllegalArgumentException` de um URL inválido, chegam ao
controller tal como a Gateway as lançou.

A ordenação por relevância e a divisão de 10 em 10 continuam na Gateway e nos
Barrels; a aplicação Web apenas apresenta a `SearchPage` recebida.

## 3. WebSockets e integração com o RMI

A Gateway já enviava as estatísticas aos clientes por **callback RMI**, apenas
quando mudavam (compara com as últimas enviadas). O servidor Web aproveita esse
mecanismo:

As estatísticas, mostradas na página inicial, são as pedidas no enunciado e chegam num único objeto `SystemStats`: as 10 pesquisas mais comuns (com o número de vezes), os Barrels ativos com o número de palavras do índice de cada um e o tempo médio de resposta a pesquisas de cada Barrel, medido pela Gateway em décimas de segundo.

1. Ao arrancar, o `StatsRelay` define `java.rmi.server.hostname`
   (`googol.rmi.hostname`), exporta um objeto `StatsCallback` com
   `UnicastRemoteObject.exportObject` e chama `subscribeStats`. A subscrição é
   repetida de 3 em 3 s: a Gateway ignora repetições, e se tiver reiniciado
   (perdendo os subscritores) a subscrição é refeita. Não é refrescamento das
   estatísticas — estas só chegam quando a Gateway invoca o callback.
2. Quando a Gateway invoca `onStatsUpdate(SystemStats)`, o relay gera o HTML com o
   fragmento Thymeleaf `estatisticas` — o mesmo usado na página inicial — e envia-o
   a todas as sessões WebSocket abertas. Se o HTML for igual ao último enviado, não
   envia nada.
3. No browser, um pequeno script usa o objeto nativo `WebSocket`
   (`/ws/stats`) e substitui o bloco das estatísticas a cada mensagem. Só volta a
   ligar se a ligação cair. Não há meta-refresh, iframes nem *polling*.

Detalhes: cada sessão é envolvida num `ConcurrentWebSocketSessionDecorator`
(envios seguros a partir de várias threads); quem se liga recebe logo o último
estado; se a Gateway não responder, os browsers recebem um aviso e, quando ela
volta, as estatísticas atuais.

## 4. Integração com serviços REST e OAuth 2.0

Os pedidos são construídos à mão com o `RestClient` do Spring sobre o cliente HTTP
do Java (sem SDK do GitHub, da OpenAI nem bibliotecas de OAuth), com limites de
tempo. As credenciais vêm de variáveis de ambiente, nunca do código.

### 4.1 GitHub (`/search/code`, OAuth 2.0 "authorization code")

1. O botão na página de resultados (`POST /github/index`) verifica se a sessão tem
   *access token*. Se não tiver, guarda a pesquisa na sessão, gera um `state`
   aleatório e redireciona para `github.com/login/oauth/authorize` com `client_id`,
   `redirect_uri` e `state`.
2. Depois de o utilizador autorizar, o GitHub redireciona para `/github/callback`
   com `code` e `state`. Se o `state` não for o da sessão, o pedido é recusado
   (proteção CSRF).
3. O servidor faz `POST github.com/login/oauth/access_token` com `client_id`,
   `client_secret` e `code` e guarda o token na sessão HTTP do utilizador.
4. `GET api.github.com/search/code?q=<termos>&per_page=5` com
   `Authorization: Bearer`, `Accept: application/vnd.github+json` e
   `X-GitHub-Api-Version: 2026-03-10`. Os `html_url` dos 5 ficheiros são enviados à
   Gateway com `indexURL`, como uma indexação manual.

Com token, os pedidos seguintes saltam os passos 1–3; um `401` apaga o token e
repete a autorização. No regresso à página de resultados reutilizam-se os
resultados guardados na sessão, para a pesquisa não contar duas vezes nas
estatísticas.

### 4.2 Análise por IA (formato "chat completions" da OpenAI)

Usa-se o **Groq** (alternativa equivalente, com plano gratuito) e o modelo
`openai/gpt-oss-20b`. Após a página de resultados abrir, o browser pede
`GET /analysis` por AJAX; o servidor reutiliza os resultados da sessão e faz
`POST api.groq.com/openai/v1/chat/completions` com `Authorization: Bearer`,
instruções de sistema e os termos, títulos, URLs e citações. O texto é lido de
`choices[0].message.content`. Erros (chave em falta, 401, 404, sem rede) resultam
numa mensagem no bloco, sem afetar a pesquisa.

## 5. Distribuição de tarefas

A divisão seguiu as duas máquinas da demonstração:

| Elemento | Responsabilidade |
|---|---|
| Daniela Ramos Dias (2024209417) | Máquina #2: servidor Web (MVC com Spring Boot e Thymeleaf, integração RMI, WebSockets, integrações REST com o GitHub e a IA) e barrel2 |
| Diogo Filipe Samouco Silva (2024216734) | Máquina #1: Gateway, Downloader, barrel1 e cliente RMI, configuração da execução distribuída e testes em duas máquinas |

Na prática, os dois elementos acompanharam o desenvolvimento de todos os componentes e realizaram os testes em conjunto.

## 6. Testes

Testes manuais num PC Windows e, depois, em duas máquinas com a distribuição da defesa (#1: Gateway, Downloader, barrel1, `ClientMenu`; #2: barrel2, servidor Web, browser):

| # | Teste | Resultado | Pass/Fail |
|---|---|---|---|
| 1 | Página inicial com a Gateway ligada / desligada | Estatísticas apresentadas / aviso "Gateway indisponível" | Pass |
| 2 | Indexar URL válido, repetido e `ftp://…` | Aceite; "já conhecido"; recusado com a mensagem da Gateway | Pass |
| 3 | Pesquisa `coimbra` no site e no `ClientMenu` | Mesma ordem de resultados; paginação Anterior/Seguinte | Pass |
| 4 | Backlinks de um resultado | Lista das páginas que apontam para ele | Pass |
| 5 | Pesquisa na consola com a página aberta | Pesquisas mais comuns atualizadas sem refrescar | Pass |
| 6 | Desligar e religar o `barrel2` | Desaparece e reaparece na tabela, sem refrescar | Pass |
| 7 | Dois separadores abertos | Ambos atualizados em simultâneo | Pass |
| 8 | Gateway desligada e religada | Aviso e retoma automática | Pass |
| 9 | Os 2 Barrels após indexação | Mesmo número de palavras (replicação mantida) | Pass |
| 10 | Análise por IA | Parágrafo em português; erros explicados no bloco | Pass |
| 11 | GitHub: 1.º clique | Autorização no GitHub, 5 ficheiros enviados e depois devolvidos nas pesquisas | Pass |
| 12 | GitHub: 2.º clique | Sem nova autorização; "0 novos, 5 já conhecidos" | Pass |
| 13 | Contador após o botão do GitHub | Inalterado (a pesquisa não é repetida) | Pass |
| 14 | Execução em duas máquinas | Barrels das duas máquinas iguais; URL indexado no site (#2) descarregado na #1; pesquisa na consola (#1) refletida no site; IA e GitHub a funcionar | Pass |
| 15 | HTTPS (extra): site em `https://localhost:8443` | Páginas, `wss`, IA e OAuth do GitHub a funcionar por HTTPS | Pass |
| 16 | Smartphone (extra): iPhone na mesma rede, `https://<IP>:8443` | Página adaptada ao ecrã; pesquisa, backlinks, IA, indexação e tempo real a funcionar | Pass |
| 17 | Várias pesquisas no site | Tempo médio de cada Barrel atualizado sem refrescar, em décimas de segundo | Pass |
