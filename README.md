# Gravador De Tela v4

Gravador de tela leve, sem anúncios e sem dependências externas.

- Áudio: sem áudio, microfone, som interno (AudioPlaybackCapture) ou interno + microfone, com volume ajustável
- Vídeo: 480p, 720p, 1080p, 1440p ou nativa; 24, 30, 60 ou 90 fps; bitrate Auto ou 4 a 40 Mbps; H.264 ou HEVC
- Orientação automática, retrato ou paisagem; contagem regressiva; pausar e retomar
- Para ao bloquear a tela (opcional); vibração ao iniciar e parar (opcional)
- Editor de vídeo integrado: selecionar vídeo, definir início/fim e exportar corte MP4 sem reencodificação
- Salva em Filmes/GravadorDeTela; assistir e compartilhar a última gravação
- Android 10+ (minSdk 29)

Editor: o corte é rápido e preserva as faixas de áudio/vídeo compatíveis. Como não reencodifica, o ponto inicial pode recuar até o quadro-chave anterior.

Compilação: push na branch main ou execução manual em Actions > Build APK > Run workflow. O APK fica em Actions > execução > Artifacts.
