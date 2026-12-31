# Changelog

Todas as alterações relevantes deste projeto. Formato inspirado em
[Keep a Changelog](https://keepachangelog.com/pt-PT/1.1.0/).

## [1.9.0] - 2026-12-31

### Adicionado
- **TV:** no cabeçalho, o país do IP público e o cadeado da VPN. OK liga ou desliga a VPN configurada e
  o canal em reprodução é reaberto pela nova ligação.
- **TV:** versão da app nas Definições.

### Alterado
- **TV:** na lista de canais, a tecla direita leva ao botão da VPN.

## 1.8.1 - 2026-12-30 (não publicada; incluída na 1.9.0)

### Adicionado
- **TV:** escolha da qualidade de cada canal, também nos favoritos. A escolha fica guardada.

### Alterado
- **TV:** cada canal aparece uma só vez na lista, em vez de uma linha por qualidade.
- Mais etiquetas de qualidade reconhecidas ao agrupar canais (HEVC, H.265, HDR, 8K, 50fps…) e nomes
  com várias etiquetas.

### Corrigido
- **TV:** ao adicionar ou remover um favorito, a seleção saltava para o separador "Todos os canais".
- **TV:** ao sair de um canal, a lista volta a esse canal em vez de ao início.

## 1.8.0 - 2026-12-30 (não publicada; incluída na 1.9.0)

### Adicionado
- **TV:** configuração pelo telemóvel. A TV mostra um código QR e a lista, o EPG e a VPN
  adicionam-se numa página no browser do telemóvel, na mesma rede.
- **TV:** ecrã para ver e remover fontes.
- `gradlew` incluído no repositório.

### Alterado
- **TV:** OK no canal em reprodução passa a ecrã inteiro; canal + avança e canal − recua.
- **TV:** nomes dos canais legíveis na vista dividida e texto escuro na linha selecionada.
- Listas muito grandes já não bloqueiam a interface ao abrir.

### Corrigido
- **TV:** a lista de canais não aparecia.
- **TV:** a imagem ficava parada ao voltar de outro ecrã, e a proteção de ecrã podia ligar-se durante
  a reprodução.
- **TV:** o aviso de reconexão não se via em ecrã inteiro.
- A app fechava-se em dispositivos sem seletor de ficheiros ou sem Picture-in-Picture.
- Uma página de erro do servidor durante a sincronização apagava os canais dessa fonte.
- Uma sincronização falhada contava como feita, e o EPG só voltava a ser pedido no intervalo seguinte.
- Uma fonte que falhava ao descarregar ficava gravada, vazia.
- Contas Xtream com caracteres especiais na palavra-passe não funcionavam.
- O botão "Direto" podia voltar à posição antiga em vez de ir para o direto.
- "Verificar atualizações" dizia que a app estava atualizada quando não havia ligação.
- A verificação de atualizações ignora o APK da versão TV.

## [1.7.0]

### Adicionado
- **Versão para Android TV** (`tv`, pacote `com.tosh.iptvplayer.tv`), instalável ao lado da versão
  de telemóvel, com interface pensada para comando (D-pad).
- Lista de canais vertical e, ao escolher um canal, vista dividida: lista à esquerda e stream com
  guia EPG à direita.
- Entrada automática em ecrã inteiro (só o vídeo) pouco depois de a reprodução estabilizar; qualquer
  tecla do comando volta à lista.
- Teclas de canal seguinte/anterior, favoritos (pressão longa em OK) e reconexão automática.
- Ecrãs de definições e de VPN adaptados ao comando, com buffer fixo de 5 segundos.
- *Product flavors* `mobile` e `tv` no Gradle.

### Alterado
- Exemplos de endereços nos formulários passam a usar `https://exemplo.pt`.
- Licença e documentação: autor indicado apenas como ToshGate.
- `.gitignore` reforçado para chaves de assinatura e ficheiros `.apk`/`.aab`.
- Capturas de ecrã do README substituídas por imagens ilustrativas com dados fictícios; acrescentadas duas da versão TV.

### Corrigido
- Nada a registar nesta versão.

### Removido
- Nada a registar nesta versão.

## [1.6.0]

### Adicionado
- Reconexão automática depois de uma queda de rede durante a reprodução.

### Alterado
- Bibliotecas e ferramentas de compilação atualizadas para as versões estáveis mais recentes.
- Guarda dos perfis de VPN passa a usar diretamente o Keystore do Android (migração automática).

### Corrigido
- *Crash* ao tocar num canal com o Picture-in-Picture a ser fechado pelo sistema.

[1.9.0]: https://github.com/ToshGate/iptv-player/compare/v1.7.0...v1.9.0
[1.7.0]: https://github.com/ToshGate/iptv-player/compare/v1.6.0...v1.7.0
[1.6.0]: https://github.com/ToshGate/iptv-player/compare/v1.5.2...v1.6.0
