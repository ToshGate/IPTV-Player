## IPTV Player v1.9.0

Uma só release para as duas apps: telemóvel/tablet e Android TV.

### 📲 Qual descarregar

- **Telemóvel e tablet:** `IPTV-Player-1.9.0-mobile.apk`
- **Android TV:** `IPTV-Player-1.9.0-tv.apk`

### 📺 Android TV

**Novo**

- **Configurar pelo telemóvel**: lê o código QR que aparece na TV e adiciona a lista, o EPG e a VPN no browser do telemóvel, sem escrever com o comando.
- **Qualidades agrupadas**: cada canal aparece uma só vez. Com o canal a dar, a tecla direita leva ao botão **Qualidade**; a escolha fica guardada, também nos favoritos.
- **VPN à mão**: ao lado das Definições vês o país do teu IP público e o cadeado da VPN. OK nesse botão liga ou desliga a VPN configurada.
- Ver e remover fontes, e ver a versão da app, nas Definições.
- OK no canal em reprodução passa a ecrã inteiro.

**Correções**

- A lista de canais não aparecia na 1.7.0.
- O vídeo retoma ao voltar de outro ecrã, e a proteção de ecrã não se liga durante a reprodução.
- A seleção fica no canal ao adicionar ou remover um favorito.
- Nomes dos canais legíveis na vista dividida.

### 📱 Telemóvel e TV

**Correções**

- Um erro temporário do servidor já não apaga os canais ao sincronizar.
- Uma sincronização sem rede já não conta como feita: o EPG volta a ser pedido na próxima abertura.
- Uma fonte que falha ao descarregar já não fica gravada, vazia.
- Contas Xtream com caracteres especiais na palavra-passe passam a funcionar.
- A app já não se fecha em dispositivos sem seletor de ficheiros.
- No telemóvel: o botão "Direto" vai sempre para o direto, a app já não se fecha em dispositivos sem Picture-in-Picture e "Verificar atualizações" avisa quando não há ligação.

**Melhorias**

- Mais etiquetas de qualidade reconhecidas ao agrupar canais (HEVC, H.265, HDR, 50fps…).
- Listas com milhares de canais já não bloqueiam a app ao abrir.

### Instalação

> ⚠️ Como não é distribuída pela Google Play, o Android pode mostrar um aviso ao instalar. As apps estão assinadas com a mesma chave das versões anteriores, por isso instalam-se por cima sem perder dados.

**Requisitos**: Android 7.0 (API 24) ou superior.

**Changelog completo**: [CHANGELOG.md](https://github.com/ToshGate/iptv-player/blob/main/CHANGELOG.md)
