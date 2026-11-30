# Googol Web — Meta 2

Projeto de **Sistemas Distribuídos 2026/27 — Meta 2** (Universidade de Coimbra).

| Nome | Número |
|---|---|
| Daniela Ramos Dias | 2024209417 |
| Diogo Filipe Samouco Silva | 2024216734 |

O relatório está em [`RELATORIO_meta2.md`](RELATORIO_meta2.md). A Meta 1 tem o seu próprio
README e relatório em `googol/`.

Interface Web do motor de pesquisa Googol, feita com **Spring Boot + Thymeleaf**
(arquitetura MVC). O servidor Web é **mais um cliente RMI** da Gateway da Meta 1:
não guarda dados próprios e pede tudo à Gateway, por isso os utilizadores Web e os
da consola veem exatamente a mesma informação.

| Funcionalidade | Onde |
|---|---|
| Indexar um URL | Página inicial → "Indexar novo URL" |
| Pesquisar (resultados de 10 em 10, por relevância) | Caixa de pesquisa no topo |
| Páginas com ligação para um resultado | Link "N página(s) com ligação para aqui" em cada resultado |
| Estatísticas em tempo real (WebSocket) | Página inicial (atualiza sozinha, sem refrescar) |
| Indexar 5 ficheiros do GitHub com os termos (REST + OAuth 2.0) | Botão na página de resultados |
| Análise gerada por IA (REST, formato OpenAI) | Bloco "Análise" na página de resultados |

---

## 1. Requisitos

- **Java JDK 25** — o mesmo da Meta 1 (ver `googol/README.md`).
  Confirmar com `java -version`.
- **Internet** — no primeiro arranque o Maven descarrega o Spring Boot (não é
  preciso instalar o Maven: o projeto traz o *wrapper* `mvnw`/`mvnw.cmd`), e as
  integrações com o GitHub e com o serviço de IA são feitas pela Internet.
- **A Meta 1 compilada** (pasta `googol`, ver `googol/README.md`, secção 3).
- Para as integrações externas (secção 3 deste ficheiro): uma **chave do Groq** e
  uma **OAuth App do GitHub**. Sem elas o resto do site funciona normalmente; só
  esses dois botões mostram uma mensagem a dizer o que falta.

## 2. Estrutura das pastas

As pastas `googol` e `googol-web` **têm de estar lado a lado**: o servidor Web
compila diretamente o pacote `googol.common` da Meta 1 (interfaces RMI e classes
partilhadas), a partir de `../googol/src`, sem cópias.

```
README_meta2.md                 este ficheiro (instalação e execução da Meta 2)
RELATORIO_meta2.md              relatório da Meta 2
googol/                         Meta 1 (Gateway, Barrels, Downloaders, Cliente)
googol-web/                     Meta 2: servidor Web
├── pom.xml                     configuração do Maven (dependências, código da Meta 1)
├── mvnw, mvnw.cmd              Maven wrapper (Linux/macOS, Windows)
└── src/main/
    ├── java/googol/web/
    │   ├── GoogolWebApplication.java   arranque do Spring Boot
    │   ├── controller/                 Controllers (MVC): pedidos HTTP do browser
    │   ├── service/                    RMI (Gateway), REST (GitHub e IA)
    │   └── stats/                      WebSockets e callback RMI das estatísticas
    └── resources/
        ├── application.properties      configuração
        ├── templates/                  Views (MVC): páginas Thymeleaf
        └── static/css/                 estilo
```

## 3. Credenciais das integrações externas

Por segurança, **nenhuma chave está nos ficheiros do projeto**: são lidas de
variáveis de ambiente.

| Variável de ambiente | Para quê |
|---|---|
| `GROQ_API_KEY` | Análise por IA |
| `GITHUB_CLIENT_ID` | OAuth 2.0 com o GitHub |
| `GITHUB_CLIENT_SECRET` | OAuth 2.0 com o GitHub |

### 3.1 Chave do serviço de IA (Groq)

O Groq tem plano gratuito e usa exatamente a API "chat completions" da OpenAI.

1. Criar conta em <https://console.groq.com> e abrir **API Keys → Create API Key**.
2. Copiar a chave (`gsk_...`; só é mostrada uma vez).

> Para usar a OpenAI em vez do Groq, alterar em `application.properties`:
> `googol.ai.url=https://api.openai.com/v1/chat/completions`, `googol.ai.model`
> (ex.: `gpt-4o-mini`), deixar `googol.ai.reasoning-effort=` vazio, e pôr a chave
> da OpenAI na variável `GROQ_API_KEY`.

### 3.2 OAuth App do GitHub

1. Abrir <https://github.com/settings/developers> → **OAuth Apps → New OAuth App**.
2. Preencher:

   | Campo | Valor |
   |---|---|
   | Application name | `Googol` |
   | Homepage URL | `https://localhost:8443` |
   | Authorization callback URL | `https://localhost:8443/github/callback` |

3. **Register application**; copiar o **Client ID** e, em **Generate a new client
   secret**, o **Client Secret** (só é mostrado uma vez).

> O *callback URL* tem de ser **exatamente** igual a `googol.github.redirect-uri`
> no `application.properties`. Se o site for aberto noutro endereço (por exemplo,
> pelo IP de outra máquina), alterar os dois para esse endereço.

### 3.3 Guardar as variáveis de ambiente

**Windows** (uma única vez; fica guardado para as janelas abertas a seguir):
```
setx GROQ_API_KEY "gsk_..."
setx GITHUB_CLIENT_ID "..."
setx GITHUB_CLIENT_SECRET "..."
```
Depois **fechar e voltar a abrir o terminal**. ⚠️ No **Windows Terminal**, os
separadores novos herdam as variáveis da janela antiga: fechar a janela do Windows
Terminal **toda**, ou carregar as variáveis no separador atual (PowerShell):
```
$env:GROQ_API_KEY = [Environment]::GetEnvironmentVariable("GROQ_API_KEY","User")
$env:GITHUB_CLIENT_ID = [Environment]::GetEnvironmentVariable("GITHUB_CLIENT_ID","User")
$env:GITHUB_CLIENT_SECRET = [Environment]::GetEnvironmentVariable("GITHUB_CLIENT_SECRET","User")
```

**Linux / macOS** (no terminal onde se vai arrancar o site):
```
export GROQ_API_KEY="gsk_..."
export GITHUB_CLIENT_ID="..."
export GITHUB_CLIENT_SECRET="..."
```

## 4. Executar num só PC

**1. Arrancar a Meta 1** (instruções completas em `googol/README.md`, secção 5).
Numa janela por programa, dentro da pasta `googol`, por esta ordem:

| # | Comando | Mensagem de confirmação |
|---|---|---|
| 1 | `java -cp "out;lib\*" googol.gateway.Gateway --reset` | `[Gateway] Pronta no porto 1099` |
| 2 | `java -cp "out;lib\*" googol.barrel.Barrel --reset` | `[barrel1] Registado na Gateway` |
| 3 | `java -cp "out;lib\*" googol.barrel.Barrel config\barrel2.properties --reset` | `[barrel2] Registado na Gateway` |
| 4 | `java -cp "out;lib\*" googol.downloader.Downloader` | `[downloader1] Pronto com 2 threads` |

(Em Linux/macOS o *classpath* é `"out:lib/*"`.) O `--reset` começa com o sistema
vazio; para manter os dados já indexados, arrancar **sem** `--reset`.

**2. Arrancar o servidor Web**, numa nova janela, dentro da pasta `googol-web`:

| Sistema | Comando |
|---|---|
| Windows (PowerShell) | `.\mvnw.cmd spring-boot:run` |
| Windows (Linha de Comandos) | `mvnw.cmd spring-boot:run` |
| Linux / macOS | `./mvnw spring-boot:run` |

O primeiro arranque demora alguns minutos (descarrega o Maven e o Spring Boot).
Está pronto quando aparecer `Tomcat started on port 8443 (https)`.

**3. Abrir <https://localhost:8443>** no browser (atenção: **https** e porto
**8443**). Na primeira visita o browser avisa que a ligação não é privada, porque o
certificado é autoassinado (secção 5.1): carregar em **Avançadas** →
**Continuar para localhost**. Por cima das estatísticas deve aparecer
"● Atualizado em tempo real".

> A ordem entre a Meta 1 e o servidor Web não é obrigatória: se o site arrancar
> primeiro, mostra "Gateway indisponível" e liga-se sozinho quando a Gateway
> aparecer (e o mesmo se a Gateway reiniciar).

### Alternativa: gerar um `.jar`

```
.\mvnw.cmd package -DskipTests
java -jar target\googol-web-0.0.1-SNAPSHOT.jar
```
(dentro da pasta `googol-web`.) O `.jar` usa o `application.properties` que leva lá dentro; para mudar valores
sem recompilar, pôr uma cópia do ficheiro (alterada) na mesma pasta onde se corre
o `java -jar`, ou passar opções na linha de comandos, por exemplo
`java -jar target\googol-web-0.0.1-SNAPSHOT.jar --googol.gateway.host=192.168.1.10`.

## 5. Configuração (`googol-web/src/main/resources/application.properties`)

| Chave | Valor por omissão | Significado |
|---|---|---|
| `server.port` | `8443` | Porto do site (HTTPS) |
| `server.ssl.*` | `keystore.p12` / `googol123` | Certificado do HTTPS (secção 5.1) |
| `googol.gateway.host` / `.port` / `.name` | `localhost` / `1099` / `googol-gateway` | Onde está a Gateway (igual ao `config.properties` da Meta 1) |
| `googol.rmi.hostname` | `localhost` | IP **desta** máquina: a Gateway usa-o para enviar as estatísticas por callback RMI |
| `googol.stats.resubscribe.ms` | `3000` | De quanto em quanto tempo o site confirma a subscrição das estatísticas na Gateway |
| `googol.ai.url` / `.model` / `.reasoning-effort` | Groq / `openai/gpt-oss-20b` / `low` | Serviço de IA (formato OpenAI "chat completions") |
| `googol.github.redirect-uri` | `https://localhost:8443/github/callback` | Tem de ser igual ao *callback URL* da OAuth App |
| `googol.github.api-version` | `2026-03-10` | Versão da API REST do GitHub |
| `googol.github.results` | `5` | Quantos ficheiros do GitHub indexar por pedido |

### 5.1 HTTPS

O site é servido apenas por **HTTPS** (porto 8443); as estatísticas em tempo real
usam WebSockets seguros (`wss://`). O certificado está em
`googol-web/src/main/resources/keystore.p12` (palavra-passe `googol123`). É **autoassinado**
(não foi emitido por uma autoridade de certificação), por isso o browser mostra um
aviso na primeira visita, que se ignora com **Avançadas → Continuar**. Inclui como
nomes válidos `localhost`, `127.0.0.1`, `172.20.10.2` e `172.20.10.3`.

Para criar um certificado novo (por exemplo, com outros IPs), dentro de
`googol-web\src\main\resources`, apagar o `keystore.p12` e executar:
```
keytool -genkeypair -alias googol -keyalg RSA -keysize 2048 -validity 3650 -storetype PKCS12 -keystore keystore.p12 -storepass googol123 -keypass googol123 -dname "CN=localhost, OU=Googol, O=Universidade de Coimbra, C=PT" -ext "SAN=dns:localhost,ip:127.0.0.1,ip:172.20.10.2,ip:172.20.10.3"
```

## 6. Executar em duas máquinas

Distribuição usada na demonstração:

| Máquina | Corre |
|---|---|
| **#1** | Gateway, Downloader, barrel1 e cliente RMI (`ClientMenu`) |
| **#2** | barrel2, servidor Web e browser |

**6.1 Rede (nas duas máquinas).** Mesma rede (recomenda-se o hotspot de um
telemóvel, com dados móveis para o GitHub e a IA), perfil de rede **Privada** e
Java autorizado na Firewall — ver `googol/README.md`, secção 6.1. Anotar o IP de
cada máquina com `ipconfig` (linha "Endereço IPv4"): **IP1** (máquina #1) e
**IP2** (máquina #2).

**6.2 IPs nos ficheiros da Meta 1.** Em cada ficheiro, `rmi.hostname` é o IP da
própria máquina e `gateway.host` é sempre o IP1:

| Máquina | Ficheiro | `rmi.hostname` | `gateway.host` |
|---|---|---|---|
| #1 | `googol\config\maquina1.properties` | IP1 | IP1 |
| #2 | `googol\config\maquina2.properties` | IP2 | IP1 |

**6.3 Arrancar, por esta ordem** (Meta 1 na pasta `googol`, servidor Web na pasta
`googol-web`):

| # | Máquina | Comando | Confirmação |
|---|---|---|---|
| 1 | #1 | `java -cp "out;lib\*" googol.gateway.Gateway config\maquina1.properties --reset` | `Pronta no porto 1099` |
| 2 | #2 | `Test-NetConnection IP1 -Port 1099` (PowerShell) | `TcpTestSucceeded : True` |
| 3 | #1 | `java -cp "out;lib\*" googol.barrel.Barrel config\maquina1.properties --reset` | `[barrel1] Registado na Gateway` |
| 4 | #2 | `java -cp "out;lib\*" googol.barrel.Barrel config\maquina2.properties --reset` | `[barrel2] Registado na Gateway` |
| 5 | #1 | `java -cp "out;lib\*" googol.downloader.Downloader config\maquina1.properties` | `Pronto com 2 threads` |
| 6 | #1 | `java -cp "out;lib\*" googol.client.ClientMenu config\maquina1.properties` | Menu do Googol |
| 7 | #2 | servidor Web (ver abaixo) | `Tomcat started on port 8443 (https)` |
| 8 | #2 | abrir <https://localhost:8443> | barrel1 e barrel2 na tabela |

No passo 2, se aparecer `False`, as máquinas não se veem: rever a secção 6.1 antes
de continuar. Nos comandos, `IP1`/`IP2` são substituídos pelos números reais.

No passo 7, o servidor Web recebe os dois IPs por variáveis de ambiente (só nesse
terminal, sem alterar o `application.properties`):
```
$env:GOOGOL_GATEWAY_HOST = "IP1"
$env:GOOGOL_RMI_HOSTNAME = "IP2"
.\mvnw.cmd spring-boot:run
```
Em alternativa, alterar `googol.gateway.host` (IP1) e `googol.rmi.hostname` (IP2)
no `application.properties`.

⚠️ Se `googol.rmi.hostname` ficar `localhost` numa máquina diferente da Gateway,
pesquisar e indexar funcionam, mas as estatísticas em tempo real não chegam (a
Gateway não consegue fazer o callback).

O browser e o servidor Web estão na mesma máquina (#2), por isso o *callback URL*
do GitHub (`https://localhost:8443/...`) continua a funcionar sem alterações.

## 7. Utilizar o site

1. **Indexar um URL:** na página inicial, escrever o URL completo (`https://...`) e
   carregar em **Indexar**. É preciso haver um Downloader ligado para a página ser
   descarregada.
2. **Pesquisar:** escrever os termos na caixa do topo. Os resultados aparecem de 10
   em 10 (links **Anterior / Seguinte**), ordenados pelo número de ligações recebidas.
3. **Backlinks:** em cada resultado, carregar em "N página(s) com ligação para aqui".
4. **Estatísticas:** na página inicial; atualizam-se sozinhas quando algo muda
   (pesquisas, Barrels a entrar/sair, tamanho dos índices). Experimentar abrir a
   página em dois separadores e pesquisar noutro: os dois atualizam-se.
5. **GitHub:** na página de resultados, carregar em **"Indexar 5 ficheiros do
   GitHub com estes termos"**. Da primeira vez, o browser vai ao GitHub para
   autorizar o Googol (**Authorize**) e volta sozinho; depois aparece a lista dos 5
   ficheiros enviados para indexação. Nas vezes seguintes já não passa pelo GitHub.
6. **Análise por IA:** aparece no topo da página de resultados alguns segundos
   depois de a página abrir.

### 7.1 Num smartphone ou tablet

As páginas adaptam-se a ecrãs pequenos (cabeçalho em coluna, botões maiores,
URLs compridos partidos em várias linhas).

1. Ligar o telemóvel/tablet à **mesma rede** que a máquina do servidor Web (por
   exemplo, o mesmo hotspot).
2. Ver o IP da máquina do servidor Web com `ipconfig` (ex.: `172.20.10.2`).
3. No browser do telemóvel, abrir `https://<IP>:8443` (ex.: <https://172.20.10.2:8443>)
   e aceitar o aviso do certificado (**Avançadas → Continuar**).

Indexar, pesquisar, backlinks, estatísticas em tempo real e análise por IA
funcionam. **O botão do GitHub não funciona no telemóvel**: o GitHub só aceita
devolver o utilizador ao *callback URL* registado (`https://localhost:8443/...`),
e no telemóvel `localhost` é o próprio telemóvel. Essa funcionalidade usa-se no
browser da máquina do servidor Web.

## 8. Resolução de problemas

| Sintoma | Causa provável |
|---|---|
| `mvnw.cmd : The term 'mvnw.cmd' is not recognized` | No PowerShell é preciso `.\` antes: `.\mvnw.cmd spring-boot:run` |
| `JAVA_HOME not found` ao correr o `mvnw` | Variável `JAVA_HOME` não definida (instalar o JDK com a opção "Set JAVA_HOME") |
| `Port 8443 was already in use` | Já há um servidor Web aberto noutra janela; fechá-lo (Ctrl+C) |
| O browser diz "A ligação não é privada" / "Not secure" | Normal: certificado autoassinado. **Avançadas → Continuar** (secção 5.1) |
| A página não abre em `http://localhost:8080` | O site agora só funciona por HTTPS: <https://localhost:8443> |
| "Não foi possível contactar a Gateway..." | A Gateway não está a correr, ou `googol.gateway.*` errado |
| Estatísticas não se atualizam sozinhas (com duas máquinas) | `googol.rmi.hostname` errado ou Firewall a bloquear o Java (secção 6) |
| Análise: "falta configurar a chave..." | `GROQ_API_KEY` não chegou ao terminal do site (secção 3.3) |
| Análise: "...código 401" | Chave errada |
| Análise: "...código 404" | Modelo indisponível para a conta: ver os modelos permitidos em console.groq.com e mudar `googol.ai.model` |
| GitHub: "faltam as variáveis de ambiente..." | `GITHUB_CLIENT_ID` / `GITHUB_CLIENT_SECRET` não chegaram ao terminal do site |
| GitHub mostra um erro sobre `redirect_uri` | O *callback URL* da OAuth App não é igual a `googol.github.redirect-uri` |
| GitHub: "...limite de pedidos atingido" | A pesquisa de código do GitHub aceita poucos pedidos por minuto; esperar um minuto |
| Os ficheiros do GitHub não aparecem nas pesquisas | Não há nenhum Downloader ligado, ou ainda não foram descarregados (esperar uns segundos) |
| O telemóvel não abre `https://<IP>:8443` | Telemóvel noutra rede, IP errado, ou Firewall a bloquear o Java no PC do servidor Web (rede **Privada**) |
| Pesquisas muito lentas, Barrels demoram a arrancar | Índice demasiado grande (Downloader ligado muito tempo); recomeçar com `--reset` |
