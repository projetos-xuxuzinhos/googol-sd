# Googol — Sistemas Distribuídos 2026/27, Meta 2

| Nome | Número |
|---|---|
| Daniela Ramos Dias | 2024209417 |
| Diogo Filipe Samouco Silva | 2024216734 |

| Pasta | Conteúdo |
|---|---|
| `googol/` | Meta 1: Gateway, Storage Barrels, Downloaders e cliente RMI |
| `googol-web/` | Meta 2: servidor Web (Spring Boot + Thymeleaf), cliente RMI da Gateway |

- **Instalação e execução:** [`googol-web/README.md`](googol-web/README.md)
  (a Meta 1 é compilada e arrancada como descrito em [`googol/README.md`](googol/README.md)).
- **Relatório da Meta 2:** [`googol-web/RELATORIO.md`](googol-web/RELATORIO.md).

As duas pastas têm de ficar lado a lado: o servidor Web compila o pacote
`googol.common` diretamente a partir de `googol/src`.
