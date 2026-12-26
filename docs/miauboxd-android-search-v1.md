# Procurar no Miauyomi pelo Android

O Canal Flutter `com.clara.miauboxd/app` e o método `openMiauyomi` continuam
no Miauboxd. Para `action: search` do Miauboxd #239, o código nativo do
Miauboxd envia o título de `value` no Intent abaixo.

| Campo | Valor |
| --- | --- |
| Pacote Android | `app.clarals.mangaswipe` |
| Ação do Intent | `app.clarals.mangaswipe.action.SEARCH_FROM_MIAUBOXD` |
| URI | `miauyomi://miauboxd/v1/search` |
| Query de título | `title=<título codificado>` |
| Query de catálogo | `id=<anilist\|mal\|kitsu>:manga:<ID decimal>`, com o valor codificado |

A URI leva exatamente um dos parâmetros. Codifique seu valor em UTF-8 com
`Uri.Builder.appendQueryParameter`. Um título tem até 200 unidades UTF-16
antes de aparar espaços nas pontas e precisa conter texto. São rejeitados
caracteres de controle, separadores de linha/parágrafo e U+FFFD. O ID tem
entre 1 e 9 algarismos ASCII, sem zero à esquerda. A URI inteira tem até
2.048 caracteres. Fragmento, parâmetros desconhecidos, parâmetros duplicados
e valores malformados são rejeitados. Extras, ClipData e dados de conta são
dispensáveis e não participam da busca.

Exemplo com título no código nativo do Miauboxd:

```kotlin
val uri = Uri.Builder()
    .scheme("miauyomi")
    .authority("miauboxd")
    .appendPath("v1")
    .appendPath("search")
    .appendQueryParameter("title", title)
    .build()
val intent = Intent("app.clarals.mangaswipe.action.SEARCH_FROM_MIAUBOXD", uri)
    .setPackage("app.clarals.mangaswipe")

val dispatched = try {
    activity.startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
```

Exemplo por ID público: `miauyomi://miauboxd/v1/search?id=mal%3Amanga%3A42`.
Essa forma abre a mesma busca editável e consulta correspondências exatas nos
monitoradores já salvos no dispositivo. Ao editar o texto, a consulta passa
a buscar por título. Por título, a busca procura trechos literais nos títulos
salvos, com a comparação de maiúsculas/minúsculas ASCII do SQLite.

A tela mostra obras já salvas na biblioteca. Cada consulta devolve no máximo
50 resultados visíveis; a 51ª linha serve apenas para avisar que há mais
resultados e pedir que a pessoa refine a busca. Cada resultado pode ser
selecionado para visualizar os detalhes locais em modo de leitura, inclusive
quando há várias ocorrências do mesmo título ou ID. Apenas a solicitação
validada ainda não consumida é retida no estado da Activity para recriação
(e não em preferências, banco de dados ou rede). Uma solicitação já consumida
não é reaplicada ao restaurar a Activity. A busca funciona offline
e não devolve resultados ao Miauboxd. O retorno `true` do canal indica
apenas que o Android aceitou o envio. Se o Intent não puder ser enviado,
mantenha o aviso de indisponibilidade do #239. Use apenas o pacote indicado e
não monte Intent para navegador, seletor de apps ou lojas.

A ação `open` de #239 permanece fora deste contrato. IDs de catálogo são
chaves de busca e não autorizam abrir uma obra específica, criar ou vincular
registros, nem gravar progresso.


## Navegação local direta

A rota v1 continua igual. Uma tentativa local inicial usa somente consulta
exata e limitada a duas fichas favoritas distintas. Por ID, exige namespace
e ID confirmados no tracker local e rejeita dados contraditórios no mesmo
tracker. Por título, usa igualdade de texto após trim e lower ASCII do
SQLite (sem fuzzy, transliteração de Unicode, remoção de volume/edição,
inferência de aliases ou correspondência parcial). Ausência, duplicidade,
erro ou contexto de navegação obsoleto mantêm a busca editável existente.
A correspondência de título não é prova de identidade/edição e serve
somente a navegação reversível. Nenhum vínculo é inferido.

Em correspondência única abre MangaScreen da ficha existente, com
`localHandoff` para impedir atualização automática de capítulos/detalhes,
sincronização de trackers, auto-registro MangaDex, busca relacionada,
prévias de páginas e redirecionamento automático de galeria. A imagem da
ficha continua pelo fluxo normal, e ações explícitas de leitura ou
atualização continuam disponíveis. Sem criação, favoritação, progresso
automático, consultas de catálogo ou envio de biblioteca. Nenhuma conta
real foi consultada.

A regra de unicidade tem teste Kotlin; o SQL real tem fixture descartável
`python scripts/qa/test_miauboxd_local_match.py`. Validar ainda chegada
fria/quente, título único/duplicado/ausente, edição distinta e retorno
ao app no Android físico.
