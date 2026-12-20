# Sincronização da biblioteca com a Conta Miau

A base armazena uma linha por conta, com metadados permitidos pelo app. Não existe bucket nem upload de arquivos, páginas, capas, APKs, tokens ou downloads. O campo JSONB aceita somente as chaves de topo `schema`, `manga`, `categories` e `sources`; a lista de campos aceitáveis de cada item deve ser respeitada pelo DTO do app. Limite de 2 MiB na representação JSONB textual do PostgreSQL (com UTF-8 e formatação do banco).

- Leitura autenticada: `GET /rest/v1/miauyomi_library_sync?select=revision,payload` retorna zero ou uma linha, isolada por RLS.
- Gravação: `POST /rest/v1/rpc/miauyomi_save_library` com `expected_revision` e `snapshot`. Revisão inicial é 0 no cliente e a primeira gravação retorna 1. Revisão desatualizada retorna `null`; releia, mescle e tente novamente com limite de tentativas.
- A operação compara a revisão na mesma instrução de escrita, para duas chamadas simultâneas com a mesma revisão não sobrescreverem uma à outra. O RPC roda com os privilégios do usuário e o acesso direto fica limitado à própria linha. O app deve sempre gravar pelo RPC para manter o protocolo.
- Sem acesso anônimo, sem chave de serviço no cliente e sem permissão de exclusão direta. A exclusão da conta elimina seus dados em cascata.
- Aplique e verifique somente em um Supabase descartável primeiro. Rode `psql "$LOCAL_DATABASE_URL" -f supabase/migrations/20261220033000_miauyomi_library_sync.sql -f supabase/tests/miauyomi_library_sync.sql`. O teste cria dois usuários fictícios em transação e faz rollback. Confira também no Data API local que uma requisição sem JWT não acessa os dados.

## Validação

- O teste instrumentado usa somente uma conta e uma biblioteca fictícias. Exercita o retorno OAuth, a persistência da sessão e a mescla no banco local Android, simulando as respostas HTTP. A segunda sincronização deve manter o capítulo concluído localmente e trazer a obra do outro aparelho.
- O ambiente da Conta Miau já tem a migração e o redirecionamento do pacote oficial. Só considere o login de produção verificado integralmente depois de autorizar pelo navegador no Android e sincronizar com uma conta de teste; chegar à tela de login não basta.
