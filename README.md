# SofaPad — Couch Remote

Controle remoto de um PC Windows pelo celular Android, na mesma rede Wi-Fi, com touchpad, botões de mouse, digitação e atalhos.

**Estado atual: implementação da Etapa C, em validação.** App Android Kotlin/Compose, controle Windows real via `SendInput`, WSS, pareamento confirmado no PC, credenciais protegidas, revogação, bandeja e opção de início após login. O aceite em celular físico e os testes de reinício/Wi-Fi continuam pendentes. O HTML é apenas referência visual.

Funciona sem contas, nuvem ou transmissão de tela. O agente guarda a identidade e os aparelhos autorizados com Windows DPAPI; o Android protege a autorização com Keystore/AES-GCM. O primeiro pareamento exige conferir a identidade do PC, um código de uso único e a confirmação no Windows.

## Conteúdo

- [Especificação](ESPECIFICACAO.md): requisitos e critérios de aceite da v1.
- [Protótipo visual](prototipo_layout.html): abra o arquivo no navegador para experimentar os layouts e ações simuladas.
- [Plano de conclusão](docs/plano-de-conclusao.md): avaliação inicial, prioridades e verificações por etapa.
- [Build e instalação de desenvolvimento](docs/instalacao.md).
- [Como usar e parear](docs/uso-domestico.md).
- [Correção de pareamento com outro celular conectado — 0.3.3](docs/correcao-pareamento-0.3.3.md).
- [Fluidez do cursor e reconexão — 0.3.4](docs/fluidez-conexao-0.3.4.md).
- [Cursor sem trancos e gestos do touchpad — 0.3.5](docs/gestos-fluidez-0.3.5.md).
- [Início automático com o Windows e rodinha de rolagem — 0.3.6](docs/inicio-automatico-rodinha-0.3.6.md).
- [Clique do meio na rodinha e digitação em tempo real — 0.3.7](docs/clique-do-meio-e-tempo-real-0.3.7.md).
- [Backspace no tempo real apaga texto que já estava no PC — APK 0.3.8](docs/backspace-tempo-real-0.3.8.md).
- [Avisos de conexão, versão do agente e ícone — 0.3.9](docs/avisos-de-conexao-0.3.9.md).
- [Pareamento em três passos — 0.3.10](docs/pareamento-em-etapas-0.3.10.md).
- [Correções de reconexão, avisos e pareamento — 0.3.11](docs/correcoes-0.3.11.md).
- [Segurança e validação da Etapa C](docs/validacao-etapa-c.md).
- [Conectar celular e PC na Etapa B](docs/conexao-etapa-b.md).
- [Testes manuais](docs/testes-manuais.md).
- [Resultados da Etapa A](docs/validacao-etapa-a.md): 29 testes aprovados e limites da entrega.
- [Resultados da implementação da Etapa B](docs/validacao-etapa-b.md): entrada Win32 e interoperabilidade WSS; validação física pendente.
- [Contrato de protocolo](protocol/README.md) e fixtures compartilhadas Kotlin/Rust.
- [Orientações de desenvolvimento](AGENTS.md).
- [Contribuir, abrir PR e executar CI](CONTRIBUTING.md).
- [Prompt da Etapa A](PROMPT_INICIAL_CODEX.md).
- [Pacote original](LEIA_PRIMEIRO.md).

## Compilar e experimentar

O app abre em Controle: sem PC salvo, mostra simulação; após parear, tenta conectar automaticamente. Digitar usa IME nativo; preferências ficam no DataStore. No Windows, executar o agente sem argumentos abre a bandeja e aguarda aparelhos autorizados. `--simulate` mantém a simulação de loopback para desenvolvimento. O agente não registra texto digitado nem tokens em logs; credenciais em disco são protegidas.

No Windows, com Rust/Build Tools, JDK 17 e Android SDK 36 configurados:

```powershell
.\scripts\build.ps1
```

Os comandos individuais, saídas e instruções para instalar o APK debug estão em [instalação](docs/instalacao.md). O protótipo HTML não faz parte do APK.

## Interface nativa em simulação

Controle horizontal e digitação com teclado Android aberto, capturados durante a Etapa A. A Etapa B mantém esses layouts e acrescenta a conexão nas configurações:

![Controle horizontal em simulação](docs/imagens/controle-horizontal.png)

![Digitação horizontal com Gboard aberto](docs/imagens/digitar-horizontal.png)

## Regras essenciais

- Horizontal: dois botões lado a lado à esquerda e touchpad à direita; inverter os grupos para canhotos.
- Vertical: touchpad acima e dois botões lado a lado abaixo.
- Digitação pelo teclado Android, envio explícito e sem Enter automático.
- Controle autorizado, transporte criptografado e liberação de teclas e botões em falhas.
- Sem execução remota de shell, elevação de privilégios por padrão ou controle de telas protegidas.

Chaves de assinatura, credenciais de pareamento e artefatos locais não devem ser publicados neste repositório.
