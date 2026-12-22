# Changelog

Todas as alterações relevantes deste projeto. Formato inspirado em
[Keep a Changelog](https://keepachangelog.com/pt-PT/1.1.0/).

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

[1.7.0]: https://github.com/ToshGate/iptv-player/compare/v1.6.0...v1.7.0
[1.6.0]: https://github.com/ToshGate/iptv-player/compare/v1.5.2...v1.6.0
