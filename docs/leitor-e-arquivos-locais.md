# Leitor e arquivos locais

## O que mudou

- **Tentar de novo** busca a imagem outra vez, sem reaproveitar a cópia que falhou. Cada página tem apenas um carregamento por vez, mesmo com pré-carregamento ou com a opção de tentar novamente instantaneamente.
- A biblioteca local continua listando os outros capítulos quando um arquivo tem metadados ilegíveis. Um arquivo inválido não é reparado nem excluído.
- A ordem da fonte local usa o nome original do arquivo e considera a parte numérica: 2 vem antes de 10 na ordem crescente, mesmo se os títulos de `ComicInfo.xml` forem diferentes. Os títulos e números dos metadados continuam disponíveis para exibição e outros modos de ordenação.

## Como validar no Android

1. No leitor online, provoque uma falha de carregamento ou use uma página que falhou ao decodificar. Toque em **Tentar novamente**, confira uma nova busca da imagem e repita com a opção de tentar novamente instantaneamente desligada. Confirme que pré-carregamento e recarga da página não disparam duas buscas simultâneas para ela.
2. Com a preferência de threads do leitor em 0, abra um capítulo normal e confirme que carrega.
3. No armazenamento local, crie uma obra de teste com `Cap 2.cbr` e `Cap 10.cbz` válidos e metadados com títulos que se ordenariam de forma diferente. Acrescente um terceiro arquivo ilegível. Atualize e confirme que os capítulos legíveis continuam disponíveis e que a ordenação pela fonte segue pelos nomes dos arquivos.

## Créditos

Portado do [Komikku](https://github.com/komikku-app/komikku), incluindo correções vindas do [Mihon](https://github.com/mihonapp/mihon). Consulte [LICENSE](../LICENSE) e [NOTICE](../NOTICE).

- [`dea3d5ba`](https://github.com/komikku-app/komikku/commit/dea3d5bae93c1a88bd9f33ec8667e93426dc9ea6) — AntsyLich: Make retry in reader redownload image (mihonapp/mihon#3089).
- [`6b5e9057`](https://github.com/komikku-app/komikku/commit/6b5e9057550f72d68512a8c044d00b2ebd38e8c3) — Cuong-Tran: fix(reader): Redownload the image on instant retry, one load per page at a time.
- [`e1622b99`](https://github.com/komikku-app/komikku/commit/e1622b99af58c7ca23d276ecb164f6a4d7a8a826) — Cuong-Tran: fix(reader): Load a retried page only through its retry, also with instant retry off.
- [`08499651`](https://github.com/komikku-app/komikku/commit/0849965161c4bc6eb829d01568b19b49ba75e42c) — AntsyLich: Keep listing local chapters when one archive can't be read (mihonapp/mihon#3997).
- [`5e880dc5`](https://github.com/komikku-app/komikku/commit/5e880dc5e68f0706e4266358fdaed2f63d18a87e) — Cuong-Tran: fix(local-source): skip unreadable archives when copying ComicInfo and close ComicInfo.cbm readers.
- [`fe290d81`](https://github.com/komikku-app/komikku/commit/fe290d818791ed1796a0d8cd58df858d6f0d8c4a) — Cuong-Tran: fix(reader): Load pages when reader threads is set to 0.
- Ordem local baseada na solicitação [Komikku #2024](https://github.com/komikku-app/komikku/issues/2024).
