# Apple Music TV — Fork Bilíngue & Liquid Glass Blue

<p align="center">
  <strong>🇧🇷 Português (Brasil)</strong> &nbsp;|&nbsp; <a href="#english"><strong>🇺🇸 English</strong></a>
</p>

---

<p align="center"><img width="600" height="338" alt="gif-brit" src="https://github.com/user-attachments/assets/ef14c6f6-5cde-4acb-b136-dc490fd4b335" /></p>

---

## 🇧🇷 Português (Brasil)

Um fork aprimorado do **Apple Music TV** para **Android TV / Google TV / Fire TV**, focado em uma experiência visual refinada no novo padrão **Liquid Glass Blue (`#0091FF`)**, suporte **100% bilíngue (PT-BR / EN)**, capa animada 1x1 otimizada para TV, letras sincronizadas fluidas e inicialização de áudio mais rápida.

> **Créditos:** Este projeto é um fork do repositório original **apple-music-tv (https://github.com/JObersi10/apple-music-tv)**, mantendo a arquitetura base e adicionando melhorias visuais, de localização e de reprodução.

### ✨ Principais Melhorias deste Fork

#### 🎨 Identidade Visual & Interface
* **Tema Azul (`#0091FF` — System Blue / Liquid Glass):** substituição global do destaque vermelho (`#FA233B`) em todas as telas, botões, indicadores, componentes e páginas web do servidor interno.
* **Novos Ícones e Banners para TV:** ícone adaptativo (`anydpi-v26`), versões redondas e banners de alta densidade (`mdpi` a `xxxhdpi`) atualizados no padrão azul.
* **Layout Tablet Difuso (Padrão):** nova exibição *Now Playing* com capa expandida à esquerda suavemente difusa (`BlendMode.DstIn`) no fundo dinâmico das letras, mantendo também a opção de alternar para o **Modo Clássico (Quadrado)** pelo menu ou botão dedicado.
* **Fundo Dinâmico *Lava Lamp*:** capa borrada definida como plano de fundo padrão, com o protetor de tela desativado por padrão (timeout `0`).

#### 🌍 Suporte 100% Bilíngue (PT-BR & EN)
* **Tradução Completa:** 554 chaves sincronizadas entre `res/values/strings.xml` (Inglês) e `res/values-pt/strings.xml` (Português do Brasil), cobrindo todas as telas, diálogos, menus, notificações, rodapé de letras, Onboarding, Login Apple, Fila de Convidados e o servidor web interno (`:8080`).
* **Seletor de Idioma nas Configurações:** em **Configurações → Sistema → Idioma**, alterne instantaneamente entre **Automático (Sistema)**, **Português (Brasil)** e **English** (com limpeza automática de cache e recarregamento da interface).
* **Catálogo da Apple Music Localizado:** injeção automática do parâmetro `l=pt-BR` / `l=en-US` nas chamadas à API da Apple e suporte aos títulos localizados das prateleiras (*Playlists feitas para você*, *Tocados recentemente*, *Climas e atividades*).

#### 🎬 Capa Animada & Letras Sincronizadas
* **Capa Animada 1x1 Otimizada para TV:** renderizada via `TextureView` com máscara horizontal no Modo Tablet Difuso e `SurfaceView` no Modo Clássico, limitada a 30 fps com trilha de áudio desativada.
* **Seletor de Qualidade da Capa Animada:** escolha entre **`540p`**, **`720p`** (padrão) e **`1080p`** nas configurações para equilibrar nitidez e desempenho.
* **Letras na Taxa Nativa:** animação das letras sincronizadas liberada na taxa nativa da tela (60Hz / 120Hz).
* **Lyrics Romanized (Romanização):** opção acessível nas configurações e no menu `⋯` do player, substituindo diretamente o texto original não latino (japonês, coreano, chinês, etc.) pela pronúncia romanizada.

#### 🔊 Reprodução & Desempenho
* **Crossfade Sempre Visível:** controle de Crossfade movido para a seção principal de **Configurações → Reprodução → Transições**.
* **Badge de Qualidade Real do Áudio:** exibe na tela *Now Playing* os metadados reais decodificados (ex.: `AAC · 256 kbps`), sem falsificar selos incompatíveis.
* **Abertura Automática do Player:** ao selecionar uma música, álbum, playlist ou rádio, o app navega automaticamente para a tela *Now Playing*.
* **Menos Delay ao Dar Play (Streaming Progressivo CENC):** implementação do `ProgressiveCencDataSource` para descriptografar fragmentos fMP4 sob demanda, paralelização entre licença Widevine e download, resolução *lazy* de IDs de biblioteca e reaproveitamento do pool HTTP/2.

### 📱 Instalação e Uso
1. Clone este fork ou baixe o código-fonte:
   ```bash
   git clone https://github.com/SEU_USUARIO/apple-music-tv.git
   ```
2. Abra a pasta `android` no **Android Studio**.
3. Conecte sua Android TV / Google TV / Fire TV via ADB:
   ```bash
   adb connect IP_DA_TV:5555
   ```
4. Rode **Build → Clean Project**, depois **Build → Assemble Project** e clique em **Run (▶)**.
5. Na primeira abertura, escaneie o QR Code exibido na TV (ou acesse `http://IP_DA_TV:8080` no navegador) para configurar seu `Music-User-Token`.

---

<a id="english"></a>

## 🇺🇸 English

An enhanced fork of **Apple Music TV** for **Android TV / Google TV / Fire TV**, featuring the new **Liquid Glass Blue (`#0091FF`)** visual identity, **100% bilingual support (EN / PT-BR)**, TV-optimized 1x1 animated artwork, native refresh-rate synced lyrics, and faster playback startup.

> **Credits:** This project is a fork of the original **apple-music-tv** repository, preserving the core architecture while adding visual, localization, and playback improvements.

### ✨ Key Enhancements in this Fork

#### 🎨 Visual Identity & UI
* **Blue Theme (`#0091FF` — System Blue / Liquid Glass):** global replacement of the red accent (`#FA233B`) across all screens, buttons, indicators, components, and the embedded web server UI.
* **Updated TV Icons & Banners:** new adaptive launcher icon (`anydpi-v26`), round icons, and high-density TV banners (`mdpi` through `xxxhdpi`).
* **Diffused Tablet Layout (Default):** refreshed *Now Playing* screen with full-bleed left artwork smoothly diffused (`BlendMode.DstIn`) into the dynamic lyrics backdrop, plus instant toggling to **Classic Square Mode**.
* **Dynamic *Lava Lamp* Backdrop:** blurred artwork backdrop enabled by default, with the idle screensaver disabled by default (timeout `0`).

#### 🌍 100% Bilingual Support (EN & PT-BR)
* **Complete Localization:** 554 matching keys across `res/values/strings.xml` (English) and `res/values-pt/strings.xml` (Brazilian Portuguese), covering every screen, dialog, menu, notification, lyrics footer, Onboarding, Apple Sign-In, Guest Queue, and embedded phone web page (`:8080`).
* **In-App Language Selector:** go to **Settings → System → Language** to switch instantly between **Automatic (System)**, **Português (Brasil)**, and **English** (automatically clears home cache and recreates the activity).
* **Localized Apple Music Catalog:** automatic injection of `l=pt-BR` / `l=en-US` into Apple API requests with localized shelf title matching (*Playlists Made for You*, *Recently Played*, *Moods & Activities*).

#### 🎬 Animated Artwork & Synced Lyrics
* **TV-Optimized 1x1 Motion Artwork:** rendered via `TextureView` with a horizontal fade mask in Diffused Tablet mode and `SurfaceView` in Classic mode, capped at 30 fps with the audio track disabled.
* **Motion Artwork Quality Selector:** choose between **`540p`**, **`720p`** (default), and **`1080p`** in Settings to balance sharpness and performance.
* **Native Refresh-Rate Lyrics:** synced lyrics animations run at the display's native refresh rate (60Hz / 120Hz).
* **Romanized Lyrics:** accessible directly in Settings and the Now Playing `⋯` menu, replacing non-Latin original lyrics (Japanese, Korean, Chinese, etc.) with their romanized pronunciation.

#### 🔊 Playback & Performance
* **Crossfade Always Visible:** moved out of Advanced settings into **Settings → Playback → Transitions**.
* **Real Audio Quality Badge:** displays the actual decoded audio stream details on *Now Playing* (e.g., `AAC · 256 kbps`) without faking unsupported badges.
* **Auto-Open Now Playing:** starting a song, album, playlist, or radio station automatically navigates to the player screen.
* **Lower Playback Start Delay (Progressive CENC Streaming):** added `ProgressiveCencDataSource` for fragment-by-fragment fMP4 decryption, parallel Widevine license & download requests, lazy library catalog ID resolution, and shared HTTP/2 connection pooling.

### 📱 Build & Setup
1. Clone this fork:
   ```bash
   git clone https://github.com/YOUR_USERNAME/apple-music-tv.git
   ```
2. Open the `android` directory in **Android Studio**.
3. Connect your Android TV / Google TV / Fire TV over ADB:
   ```bash
   adb connect TV_IP:5555
   ```
4. Run **Build → Clean Project**, then **Build → Assemble Project**, and click **Run (▶)**.
5. On first launch, scan the QR Code on the TV (or open `http://TV_IP:8080` in a browser) to configure your `Music-User-Token`.
