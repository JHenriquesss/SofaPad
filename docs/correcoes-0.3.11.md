# Correções de reconexão, avisos e pareamento — 0.3.11

Agente do PC e app mudaram. O protocolo é o mesmo: cada um funciona com a 0.3.9 ou mais nova do outro. Quem já está pareado não precisa parear de novo.

## App

- **Reconexão após falha passageira.** Se a conexão caía bem no começo (agente reiniciando, Wi-Fi lento), o app tratava como identidade errada, mostrava `Confira identidade e código no PC` e parava de tentar. Agora só o certificado do PC decide isso; nos outros casos o app tenta de novo sozinho e, se continuar, avisa que não alcançou o PC. Um certificado diferente continua sendo recusado na hora. O pareamento segue a mesma regra.
- **Rodapé coerente.** Com o PC conectado, o rodapé podia continuar em `Sem conexão…` ou falar em `cursor simulado`. Agora ele é refeito ao conectar.
- **Tempo real não fica diferente do PC.** Se a conexão cai antes de o PC confirmar um `⌫`, `Enter` ou outra tecla que muda o texto, o campo recomeça vazio e pede para conferir o texto no PC, como já acontecia com letras.
- **Pareamento que falha volta ao PC anterior.** Falhar ou cancelar ao parear outro PC deixava o app na simulação. Agora ele se reconecta ao PC que estava em uso.

## Agente

- **Desligamento cancelado.** O agente parava de atender assim que o Windows perguntava se podia encerrar. Se a pessoa cancelasse, o ícone continuava na bandeja, mas nenhum celular conectava. Agora ele só encerra quando o Windows confirma o fim da sessão.
- **Limite de dez aparelhos.** Com a lista cheia, o pareamento só falhava no último passo, sem explicar. Agora `Parear celular` avisa logo no começo e diz como revogar um aparelho. Parear de novo o mesmo celular continua ocupando outra vaga.
- **`serde_json` 1.0.157**, que corrige os avisos RUSTSEC-2026-0649, 0650 e 0659.

## Verificado

- `scripts/build.ps1`: formatação, testes Rust, Clippy, builds, testes JVM e lint aprovados.
- Testes novos para cada correção. Os três primeiros problemas do app foram reproduzidos na 0.3.10 antes da correção.
- `cargo audit` sem vulnerabilidades nas dependências do agente.
- Interoperabilidade Kotlin/Rust com pareamento persistente.
- Emulador Pixel 6 (Android 13): 33 testes instrumentados, com 1 falha e 1 pulado. A falha é a do `AppFlowTest`, instabilidade já conhecida do teclado do emulador: repetido, ele passou na 0.3.11 e oscilou também no APK 0.3.10 publicado.

## Não verificado

- Celular físico.
- Cancelar um desligamento de verdade no Windows: o teste cobre as mensagens que o Windows envia, sem desligar o PC.
