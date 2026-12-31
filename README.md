# IPTV Player

<p align="center">
  <img alt="Android 7.0+" src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white">
  <img alt="Android TV" src="https://img.shields.io/badge/Android%20TV-suportado-3DDC84?logo=androidtv&logoColor=white">
  <img alt="Versão" src="https://img.shields.io/badge/versão-1.9.0-blue">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.4-7F52FF?logo=kotlin&logoColor=white">
  <img alt="Licença MIT" src="https://img.shields.io/badge/licença-MIT-green">
  <img alt="Desenvolvido com IA" src="https://img.shields.io/badge/desenvolvido%20com-IA-orange">
</p>

> ⚠️ **Projeto desenvolvido com apoio de IA.** Grande parte do código deste repositório foi
> escrita com assistência do Claude (Anthropic) — desde a arquitetura inicial até à generalidade
> das funcionalidades e correções. Tem isso em conta ao avaliar/rever o código.

App Android nativa (Kotlin) para reprodução de listas IPTV (M3U/M3U8, incluindo Xtream Codes),
com guia de programação (EPG/XMLTV), favoritos, e um leitor de vídeo com gestos, Picture-in-Picture
e Ecrã inteiro. Inclui uma versão dedicada a **Android TV**, pensada para comando (D-pad).

## Screenshots

Imagens ilustrativas, com canais e programas fictícios (nenhum dado real).

**Telemóvel**

<table>
  <tr>
    <td align="center"><img src="screenshots/ecra_inicial.jpg" width="220" height="434" alt="Ecrã inicial vazio"><br><sub>Ecrã inicial</sub></td>
    <td align="center"><img src="screenshots/lista_canais.jpg" width="220" height="434" alt="Lista de canais com pesquisa"><br><sub>Pesquisa de canais</sub></td>
    <td align="center"><img src="screenshots/favoritos.jpg" width="220" height="434" alt="Ecrã de favoritos"><br><sub>Favoritos</sub></td>
    <td align="center"><img src="screenshots/reprodutor_epg.jpg" width="220" height="434" alt="Reprodutor com guia de programação"><br><sub>Reprodutor + EPG</sub></td>
  </tr>
</table>

**Android TV**

<table>
  <tr>
    <td align="center"><img src="screenshots/tv_lista_canais.jpg" width="290" height="163" alt="Android TV: lista de canais"><br><sub>Lista de canais</sub></td>
    <td align="center"><img src="screenshots/tv_stream_epg.jpg" width="290" height="163" alt="Android TV: stream com guia EPG"><br><sub>Stream + EPG</sub></td>
    <td align="center"><img src="screenshots/tv_configurar_telemovel.jpg" width="290" height="163" alt="Android TV: configurar pelo telemóvel com código QR"><br><sub>Configurar pelo telemóvel</sub></td>
  </tr>
</table>

## Duas versões: telemóvel e Android TV

O projeto gera duas apps a partir do mesmo código (*product flavors*):

| Variante | Pacote | Para quê |
|----------|--------|----------|
| `mobile` | `com.tosh.iptvplayer` | Telemóveis e tablets (ecrã tátil) |
| `tv` | `com.tosh.iptvplayer.tv` | Boxes e TVs Android TV, controlo por comando |

A versão TV mostra primeiro a lista de canais em ecrã inteiro; ao escolher um canal, o stream
ocupa a maior parte do ecrã (com o guia EPG por cima) e a lista fica à esquerda. Passados alguns
segundos de reprodução estável, entra em **ecrã inteiro** só com o vídeo; qualquer tecla do
comando volta à lista e OK no canal em reprodução regressa ao ecrã inteiro. O buffer é fixo (5 s),
há teclas de canal seguinte/anterior, favoritos (pressão longa em OK) e reconexão automática. Instala-se lado a lado com a versão de telemóvel.

Cada canal aparece uma só vez, com todas as qualidades da lista (HD, FHD, 4K…). Com o canal a dar,
a tecla **direita** leva ao botão **Qualidade** (ou carrega em **Menu**); a escolha fica guardada.

No cabeçalho, ao lado das Definições, vê-se o país do IP público e o cadeado da VPN; OK nesse botão liga
ou desliga a VPN configurada. A partir da lista de canais, a tecla **direita** leva até lá.

### Configurar a TV pelo telemóvel

Em **Definições → Configurar pelo telemóvel**, a TV mostra um código QR. Lê-o com um telemóvel ligado
à mesma rede e adiciona a lista (endereço, conta Xtream ou ficheiro), o EPG e o perfil de VPN na
página que se abre no browser, sem instalar nada.

A página só existe enquanto esse ecrã está aberto e exige o código mostrado na TV, que muda de cada
vez. A ligação é HTTP simples dentro da rede local: usa-a só numa rede de confiança.


## Funcionalidades

- **Fontes IPTV**: adiciona por URL, ficheiro `.m3u`/`.m3u8` local, ou preenchendo apenas
  servidor/utilizador/password de uma conta Xtream Codes (a app constrói os URLs automaticamente).
- **EPG (guia de programação)**: por URL XMLTV, ficheiro local, ou detetado automaticamente a
  partir da própria playlist ou de uma conta Xtream. Suporta ficheiros comprimidos em gzip e
  agendamento de sincronização (sempre / diário / a cada 2 dias / semanal / personalizado).
- **Favoritos**: marca canais e alterna entre a lista completa e os favoritos.
- **Leitor de vídeo**: gestos de arrastar para ajustar brilho/volume, seleção de qualidade por
  canal, Picture-in-Picture, ecrã inteiro com rotação por sensor, buffer de reprodução
  configurável (predefinições ou personalizado).
- **Tema**: claro, escuro, ou seguir o sistema.

## Stack técnica

- Kotlin + View Binding (sem Compose)
- [Media3 (ExoPlayer)](https://developer.android.com/media/media3) para reprodução, com suporte
  a HLS/DASH
- [Room](https://developer.android.com/training/data-storage/room) para persistência local
  (fontes, canais, favoritos, EPG em cache), com migrações reais entre versões do esquema
- OkHttp para pedidos de rede
- [WireGuard](https://www.wireguard.com/) (opcional) para ligar a lista IPTV através de uma VPN, com os perfis guardados cifrados no Keystore do Android
- Material Components 3, com paleta de cores própria (clara/escura) e tipografia dedicada

## Compilar

1. Abre a pasta do projeto no Android Studio (versão recente recomendada).
2. Deixa o Gradle sincronizar — todas as dependências vêm do Maven Central/Google, não é preciso
   nenhuma chave ou configuração adicional.
3. Escolhe a variante (`mobile` ou `tv`) em *Build Variants*, ou usa a linha de comandos:
   `./gradlew installMobileDebug` / `./gradlew installTvDebug`.
4. Corre num dispositivo ou emulador com Android 7.0 (API 24) ou superior.

Não há nenhuma chave de API, credencial ou configuração de assinatura no repositório. Além dos
servidores IPTV e da VPN que o próprio utilizador configurar, a app só contacta os serviços indicados em
[Notas](#notas).

### Build de release (assinada)

Para gerar uma build de release assinada, copia `keystore.properties.example` para
`keystore.properties` (na raiz do projeto) e preenche com os dados da tua keystore. Esse ficheiro
nunca é submetido ao repositório (está no `.gitignore`). Sem ele, a build `release` continua a
compilar normalmente, apenas sem assinatura. Para gerar os APK:
`./gradlew assembleMobileRelease` e `./gradlew assembleTvRelease`.

## Notas

- A app permite tráfego HTTP sem encriptação (`usesCleartextTraffic`), porque muitos servidores
  IPTV/Xtream Codes ainda operam apenas em HTTP simples.
- Os dados de configuração (fontes, favoritos, EPG) ficam guardados apenas localmente no
  dispositivo, na base de dados da própria app.
- A versão de telemóvel consulta o GitHub para saber se há atualizações. A versão TV consulta uma página
  pública da Cloudflare para saber o país do IP público. Como em qualquer pedido, esses serviços veem o
  IP; a app não lhes envia mais nada.

## Licença

[MIT](LICENSE) — © 2026 ToshGate
