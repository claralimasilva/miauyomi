# Pacote do gateway Miauyomi para a Vercel

O pacote usa o projeto existente `miauyomi` (Framework Preset Other). A origem
conferida foi o deploy READY `dpl_3C63NCckPWA9D1fDqu7g6s7nctXr`. Preserve esse
deploy como referência de rollback. O empacotador recebe a pasta `src/` da
exportação autorizada dos arquivos originais desse deploy e verifica os nove
UIDs de conteúdo retornados pela Vercel. Diretórios extras com arquivos,
arquivos ausentes, symlinks ou bytes divergentes interrompem o processo.

```sh
python3 -m server.miauyomi_backup.prepare_vercel /caminho/exportado/src /caminho/novo/pacote
```

O diretório gerado é a raiz de implantação. Os oito assets vão para o CDN em
seus caminhos originais, com os mesmos bytes. O `vercel.json` original fica em
`site-source/`, fora da saída pública. O arquivo de configuração ativo mantém
os três cabeçalhos originais e acrescenta seis rotas com método específico em
`/v2/miauyomi/backups`. A única função é a WSGI existente e a versão Python
é 3.12. O índice, os assets e a consulta de releases pelo script da página
continuam nos mesmos caminhos. O script não conecta serviços nem chama a
Vercel. Nenhum projeto ou recurso é provisionado por esse empacotador.

Antes de qualquer implantação, confira que a raiz de build é o pacote gerado,
que o preset continua Other e que a saída estática é `public`. Em uma futura
prévia autorizada, com o gate OFF e sem valores de produção, confira os assets
por bytes, os cabeçalhos do site e as seis rotas em seus métodos corretos. Todas
devem responder 503, `{"error":"disabled"}`, sem cache. Métodos incorretos,
rotas inválidas e o caminho interno da função devem responder 404. A fixture
comprova a composição local e fornece à WSGI o PATH_INFO original. A Vercel
ainda precisa demonstrar essa passagem no roteamento real. Se a plataforma
entregar o caminho interno à WSGI, o host rejeitará a requisição e o gate
deve ficar OFF. A URL no cliente Android só deve mudar após a prova de rota.

## PostgreSQL e Conta Miau

Para revisão posterior, a ordem é `schema.sql`, `session_fence.sql` e
`postgres_gateway.sql`. Esses arquivos ficam fora das migrations. Eles
pressupõem PostgreSQL 17 e a tabela autorizada `auth.sessions`. O login
`miauyomi_backup_gateway_login` começa NOLOGIN. O administrador do banco
provisiona a credencial SCRAM e habilita LOGIN somente na etapa autorizada,
por canal seguro. Use conexão direta ou pooler de sessão com o usuário
dedicado, preservando o `session_user` esperado. Confirme o acesso usando
somente os privilégios explícitos e revise qualquer concessão local via
`PUBLIC`. O runtime exige TLS `verify-full` e o CA autorizado, valida o
login, e entra em `miauyomi_backup_runtime` só durante a transação.

O runtime lê as colunas de escopo, atualiza somente revisão/manifesto ativo
e registra as transições necessárias no ledger. Não pode modificar
consentimento, editar a configuração de OAuth, acessar `auth.sessions`,
assumir o definer nem apagar linhas do ledger. A função privada `lock_live_session` é SECURITY DEFINER, criada pelo
administrador `postgres` com o search_path vazio. Conforme a [orientação
oficial da Supabase](https://supabase.com/kb/troubleshooting/permission-errors-when-granting-custom-roles-access-to-the-auth-schema-9e32e7),
roles personalizadas não recebem acesso ao schema Auth no ambiente
hospedado. O preflight confirmou que postgres já possui USAGE, SELECT e
UPDATE nas colunas necessárias para os locks, e BYPASSRLS. A função usa
apenas essas permissões existentes, retorna booleano e verifica a identidade,
consentimento, cliente, grant, sessão e expiração sob locks. Não concede
acesso, cria políticas ou altera tabelas Auth. Runtime segue NOLOGIN sem
BYPASSRLS, sem acesso Auth, sem membership no proprietário. A fixture usa
um administrador não superuser, sem Auth ownership/grant option, com os
privilégios existentes equivalentes e RLS ativa. O cliente
OAuth verificado precisa ser configurado pelo administrador no singleton
privado. Execute a rotação com o gateway desligado. O banco hospedado precisa
confirmar os privilégios efetivos de postgres e a
integração real de autenticação/consentimento antes de habilitar o gateway.

## Variáveis do servidor

Para uma prévia OFF, deixe todas as variáveis Miauyomi ausentes. Só o valor
literal `true` de `MIAUYOMI_BACKUP_ENABLED` permite habilitar, e o código
também exige `VERCEL=1` e `VERCEL_ENV=production`, fornecidas pela Vercel.
A função usa o cabeçalho de plataforma `x-vercel-oidc-token` para AWS STS.
A trust policy do papel confere issuer, audience, projeto e ambiente.

| Nome | Valor esperado quando ativado |
| --- | --- |
| `MIAUYOMI_BACKUP_ENABLED` | Ausente ou `false` por padrão. `true` só após aprovação. |
| `MIAUYOMI_BACKUP_DATABASE_URL` | DSN privada do login PostgreSQL dedicado. |
| `MIAUYOMI_BACKUP_DATABASE_CA_PEM` | CA do servidor PostgreSQL em PEM, com quebras de linha, validado fora do pacote. |
| `MIAUYOMI_BACKUP_SUPABASE_URL` | Origem HTTPS do projeto Conta Miau. |
| `MIAUYOMI_BACKUP_OAUTH_CLIENT_ID` | UUID do cliente OAuth dedicado. |
| `MIAUYOMI_BACKUP_PILOT_OWNER` | UUID canônico não nulo de **uma única** conta de teste autorizada; obrigatório em toda ativação atual. Não aceita lista, wildcard ou valor ausente. |
| `MIAUYOMI_BACKUP_JWKS_JSON` | Conjunto de chaves públicas revisadas, com `kid` único e algoritmo RS256 ou ES256. |
| `MIAUYOMI_BACKUP_AWS_BUCKET` | Bucket privado Miau existente com versionamento conferido. |
| `MIAUYOMI_BACKUP_AWS_OWNER` | ID AWS de 12 dígitos do dono do bucket. |
| `MIAUYOMI_BACKUP_AWS_REGION` | `us-east-2`. |
| `MIAUYOMI_BACKUP_AWS_ROLE_ARN` | ARN do papel existente `MiauyomiGateway` da mesma conta. |
| `MIAUYOMI_BACKUP_MAX_COMMITTED` | Limite explícito de 1 a 100. Sem limpeza, atingir o limite impede novas publicações. |

A função usa credenciais temporárias do STS. Variáveis AWS com chaves
estáticas e credenciais Supabase administrativas não fazem parte do pacote.
Mantenha valores fora do Git, de arquivos públicos, do APK e dos logs.
Revise a resolução e a procedência das dependências transitivas da função
antes do primeiro build hospedado.

## Piloto restrito e ensaio descartável

A configuração acima mantém o gateway desligado até aprovação. Quando
habilitado, compara o `sub` do JWT já validado com o único
`MIAUYOMI_BACKUP_PILOT_OWNER`, antes de obter credenciais STS, criar cliente
S3 ou abrir PostgreSQL. O runtime repete a comparação antes da transação e
mantém os controles existentes de consentimento/sessão/revisão. Um JWT válido
de outro owner recebe 403 em todas as seis rotas; configuração de owner
ausente, inválida ou ambígua falha fechada, sem tocar serviços.

Para provar o caminho real de ida e volta sem alterar o head nem a biblioteca
de Clara:

1. Antes de ativar, confirme site e rotas OFF, IAM e versão do bucket,
   autenticação e permissões do login restrito. Não ative retenção/limpeza;
   mantenha a configuração de limpeza ausente.
2. Use uma conta de teste autorizada, distinta da conta habitual de Clara,
   no projeto existente. Configure exclusivamente o UUID dessa conta em
   `MIAUYOMI_BACKUP_PILOT_OWNER` e um escopo consentido novo, sem importar
   biblioteca, backup legado ou dados reais. Não use o owner habitual para
   um commit sintético: o ledger atual publica o head por owner.
3. Em um cliente descartável com poucas obras e capítulos sintéticos,
   registre somente head/revisão inicial, reserve um objeto gzip, faça PUT
   condicional, confirme a versão imutável e releia o head. Baixe pelo
   manifesto e compare bytes, checksum e os metadados restaurados. Verifique
   que uma revisão obsoleta e um JWT de outra conta recebem rejeição, sem
   publicar outro head. Não registre URLs assinadas, tokens, UUIDs de conta
   ou conteúdos pessoais.
4. Desligue o gateway ao terminar e deixe a limpeza desativada. Objetos
   sintéticos permanecem isolados no ledger dessa conta, no prefixo privado
   existente; nenhum objeto ou head da conta habitual é substituído.
   Qualquer remoção ou configuração real exige autorização separada.
5. Se não houver conta de teste autorizada, limite a checagem real da conta
   habitual à rota GET head (sem escrever backup) e reporte que a prova de
   ida e volta ainda não foi concluída. Depois de aprovar o ensaio, a troca
   do owner permitido para Clara e seu teste físico de sincronização são
   etapas separadas, sempre com o backup legado preservado.

Não crie infraestrutura nem serviços pagos para esse ensaio. A fixture
PostgreSQL/S3 descartável continua sendo uma prova distinta da implantação
real. O cliente Android #35 continua com o fluxo manual experimental,
sem habilitação automática.

## Exact-version cleanup (OFF by default)

The separate role is acquired lazily only when the ledger selects a retired
version under its scope/session lock after all grant expirations and grace.
AWS IAM role trust must be identical exact issuer/audience/production project
constraints to the signing role; permissions only s3:DeleteObjectVersion on
the Miauyomi prefix and s3:ListBucketVersions on the existing bucket limited by
s3:prefix= miauyomi-v2/*. No s3:DeleteObject, no wildcard bucket, no access to
Miauboxd objects. Each request lists only the exact immutable key prefix,
filters exact key and VersionId, and follows up to five pages. A complete
authorized listing must confirm absence before reporting success. An
ambiguous marker, failed response, permission failure, exhausted listing
limit or unconfirmed deletion returns false (ledger does not mark purged).
The only deletion call carries exact VersionId and ExpectedBucketOwner.
No lifecycle rule or scheduled worker, no staging cleanup or prior-generation
cleanup in this candidate. Production use requires explicit approval of
deletion policy, separate role, proof of grace, IAM and real S3 behavior.
The adapter is private, not a route; only the existing ledger may authorize
retirement/deletion. No production resources were changed.

Para eventual retenção, há três variáveis opcionais. Deixe-as ausentes nesta
implantação OFF: `MIAUYOMI_BACKUP_RETENTION_ENABLED` (só `true` ativa),
`MIAUYOMI_BACKUP_CLEANUP_ROLE_ARN` (papel separado `MiauyomiBackupCleanup`)
e `MIAUYOMI_BACKUP_CLEANUP_GRACE_SECONDS` (inteiro de pelo menos 60). Esse
modo exige também `MIAUYOMI_BACKUP_MAX_COMMITTED=4`.

Referências: [Runtime Python](https://vercel.com/docs/functions/runtimes/python),
[rotas da Vercel](https://vercel.com/docs/project-configuration/vercel-json),
[OIDC AWS](https://vercel.com/docs/oidc/aws) e
[TLS do PostgreSQL](https://www.postgresql.org/docs/17/libpq-ssl.html).
