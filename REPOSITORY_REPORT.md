# Relatório do repositório

## Visão geral

Este projeto é um aplicativo Android de leitura de mangás. O repositório é um fork baseado em Mihon/Tachiyomi e TachiyomiSY, com código adicional do Komikku e das fontes integradas. A licença declarada é Apache-2.0.

## Módulos principais

| Módulo | Responsabilidade |
| --- | --- |
| `app/` | Aplicativo Android, telas Compose, navegação Voyager, atividades, DI, workers, downloads e integrações. |
| `domain/` | Modelos e casos de uso do domínio, como mangá, capítulo, biblioteca e histórico. |
| `data/` | Persistência SQLDelight, repositórios e acesso ao banco de dados. |
| `core/common/` | Rede, armazenamento, segurança e utilitários compartilhados. |
| `core/archive/` | Leitura de arquivos compactados, como CBZ. |
| `core-metadata/` | Leitura de metadados de quadrinhos. |
| `source-api/` | Contratos da API de fontes e extensões. |
| `source-local/` | Fonte para conteúdo local do dispositivo. |
| `presentation-core/` | Componentes Compose reutilizáveis. |
| `presentation-widget/` | Widget da tela inicial. |
| `i18n/` | Strings compartilhadas do Mihon, expostas como `MR`. |
| `i18n-kmk/` | Strings específicas do Komikku, expostas como `KMR`. |
| `i18n-sy/` | Strings herdadas do TachiyomiSY, expostas como `SYMR`. |
| `flagkit/` | Ícones de bandeiras de países. |
| `telemetry/` | Integração opcional com Firebase/Crashlytics. |
| `macrobenchmark/` | Testes de desempenho. |
| `buildSrc/` | Convenções Gradle, versões e opções de build. |

## Fluxo da interface

`MainActivity` hospeda o Navigator do Voyager e a navegação principal. As telas Voyager ficam em `app/src/main/java/eu/kanade/tachiyomi/ui`, enquanto os composables reutilizáveis ficam em `app/src/main/java/eu/kanade/presentation`.

Na biblioteca, `LibraryTab` observa `LibraryScreenModel`, que carrega e filtra os itens. `LibraryContent` organiza as categorias em um pager e `LibraryPager` renderiza lista ou grade. Ao tocar em uma obra, o app abre `MangaScreen`, cujo `MangaScreenModel` carrega os dados e capítulos.

O leitor é separado da navegação Compose: `ReaderActivity` recebe `mangaId` e `chapterId`, `ReaderViewModel` carrega o capítulo e os viewers em `ui/reader/viewer` mostram páginas paginadas ou webtoon.

## Fluxo de dados

1. A UI solicita um caso de uso no `domain`.
2. O caso de uso consulta uma implementação em `data` ou uma fonte.
3. O resultado é exposto ao `ScreenModel` por estado/Flow.
4. A tela Compose observa esse estado e atualiza a interface.
5. Operações demoradas usam coroutines e `screenModelScope`/`launchIO`.

O Injekt faz a injeção de dependências; não há Hilt neste projeto.

## Alterações desta cópia

- O remoto original foi renomeado para `upstream` e o destino de push foi desativado (`no_push://disabled`).
- O pacote instalável foi separado para `app.clarals.mangaswipe`.
- O nome do app foi alterado para `Manga Swipe`.
- O ícone recebeu uma paleta própria.
- O verificador de atualizações do Komikku foi desativado para evitar consultas ao feed dos mantenedores.
- Ao abrir uma obra a partir da biblioteca, a lista filtrada/ordenada da categoria é preservada; o detalhe usa um pager horizontal para deslizar para a obra anterior ou seguinte.

## Build

O projeto requer Android 8.0 ou superior e usa JVM 17/Kotlin. Os comandos recomendados são:

```bash
./gradlew spotlessApply
./gradlew spotlessCheck
./gradlew assembleDebug
```

O APK de debug pode ser instalado junto do Komikku original porque usa outro `applicationId`.
