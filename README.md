# Prism Island

Ilha dinâmica permanente estilo iPhone para HyperOS (Xiaomi/POCO):
pílula ao redor da câmera, cadeado de desbloqueio, notificações,
música, download, gravador e indicadores de privacidade na ilha
nativa do sistema.

- Pacote: `com.prismisland.app`
- Plataforma: Android / HyperOS
- Idiomas: português, inglês, espanhol e chinês

## Licença

GPL-3.0-or-later. Veja o arquivo `LICENSE`.

O pareamento ADB usa o Kadb, que depende do spake2-java
(GPLv3) — por isso o código do Prism Island é aberto na
mesma licença.

## Build

O build é manual, sem Gradle: dependências travadas em
`libs/deps.txt` e `libs/deps-compose.txt`, resolvidas pelos
scripts em `tools/`. A assinatura de lançamento usa uma chave
própria que **não** faz parte deste repositório — quem compilar
assina com a própria chave.

## Anúncios (AdMob)

O fonte público usa os IDs de teste oficiais do Google. Para
publicar com anúncios próprios, troque o banner e o premiado em
`app/src/com/prismisland/app/Ads.kt` e o app ID em
`app/AndroidManifest.xml` pelos IDs da sua conta AdMob.
