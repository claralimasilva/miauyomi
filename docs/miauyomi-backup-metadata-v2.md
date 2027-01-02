# Backup grande Miauyomi: candidato de metadata plane v2 (OFF)

O gateway padrão retorna 503 antes de ler autenticação ou payload. O schema
continua fora das migrations hospedadas. A composição explícita
`server.miauyomi_backup.runtime.create_gateway` recebe a conexão PostgreSQL,
as chaves **públicas** de assinatura da Conta Miau e um cliente boto3 já
configurado pelo servidor com credenciais temporárias. Com `enabled=False`
(default) não abre conexões nem consulta o S3. Em um ambiente autorizado,
use SigV4, região explícita e endereçamento virtual-hosted. Na inicialização,
o cliente confirma `Enabled` no bucket e o ID esperado da conta AWS. As
operações usam o prefixo `miauyomi-v2/` no bucket existente.

O JWT usa issuer `<URL Supabase>/auth/v1`, audience `authenticated` e o ID
OAuth dedicado ao Miauyomi. O gateway confere `auth.sessions.id`, titular,
`oauth_client_id` e validade, com lock no mesmo PostgreSQL do ledger. A
origem do token e as chaves aceitas são fixadas pelo servidor. O papel do
gateway precisa de acesso ao schema privado e de permissão para checar e
travar a sessão com o menor privilégio possível. A linha privada de escopo
continua exigindo consentimento explícito do titular para o app, com época
incrementada na revogação. A ausência de uma linha consentida resulta em 403.
Configuração do host, acesso ao Auth e autorização de staging não são
modificados por este PR.

O erro físico "A biblioteca excede o limite da Conta Miau" vem do fluxo V1
JSONB de 2 MiB, não deste gateway. O cliente Android opt-in usa o backup gzip como transporte da mescla manual;
o gateway não implementa fallback nem sincronização automática. O DTO, o codec
gzip de #22 e a allowlist de #24 são reutilizados. O teto é 6 MiB
(6.291.456 bytes) comprimidos e 24 MiB (25.165.824 bytes) expandidos,
validado inteiro antes da publicação. Arquivos/downloads/agregações e
backups locais permanecem no caminho anterior.

## Contrato do cliente Kotlin

Origem HTTPS de controle ainda não registrada. Prefixo versionado:
`/v2/miauyomi/backups`. Authorization: Bearer exclusivamente nessa origem;
destinos assinados de transferência têm headers próprios e **nunca** recebem
o token da Conta Miau. Controle JSON máximo 2.048 bytes, resposta até
16 KiB, no-store, sem query string, sem IDs de titular/cliente/bucket/chave
fornecidos pelo app. Revisões e épocas são **strings decimais canônicas**
(sem zeros à esquerda); não converter para Double. Geração, reserva e
requestId são UUIDs canônicos. VersionId S3 é string opaca não vazia,
até 1024 bytes UTF-8, sem controles e não pode ser "null". Nunca deduzir
versão pelo ETag, UUID, URL ou checksum.

1. GET /head → {generation, consentEpoch, revision, activeId}. Revisão 0
   significa ausência de manifesto ativo. O aplicativo escolhe explicitamente
   iniciar um backup manual; não sincroniza nem apaga nada por login.
2. POST /reserve:
   {generation, consentEpoch, expectedRevision, requestId, bytes, sha256}.
   requestId é novo UUID por tentativa **lógica**; guardar o conteúdo congelado
   para repetir após resposta perdida. O servidor deriva titular da sessão
   autorizada, gera id e chave própria única, reserva por 10 minutos. No
   mesmo escopo/sessão/época, mesma requisição reproduz a reserva; conteúdo
   divergente → 409. Retorno
   {state:"reserved",id,generation,consentEpoch,expectedRevision,bytes,sha256,
   upload:{method:"PUT",url,headers,ttlSeconds,expiresAt}}. Caso já
   comprometida, {state:"committed",manifest}. Autorização PUT dura até 120 s
   e nunca passa da expiração da sessão/reserva.
3. Transferir o gzip diretamente para a URL S3 usando somente os headers
   assinados devolvidos: Content-Type application/gzip, Content-Length
   exato, If-None-Match *, x-amz-checksum-sha256 em Base64. Verificar host
   aprovado, HTTPS, política de redirect e expiração antes de enviar.
   Capturar x-amz-version-id da resposta; se ausente/"null", não inventar.
   O metadata plane não tem rota de upload binário.
4. Se o PUT terminou mas a resposta sumiu, POST /{id}/recover-upload com
   corpo {}. O servidor revalida titular/sessão/época e faz HEAD da chave
   única de staging: confere tamanho/checksum e obtém versionId opaco.
   Revalida autorização depois da leitura, retorna {versionId} sem publicar.
   HEAD/ausência sem comprovação retorna erro, nunca presumir sucesso.
   Esta recuperação depende da prova real de chave imutável e versionada.
5. POST /{id}/commit com {versionId}. Primeiro lê exatamente a versão,
   com tamanho e checksum do S3 e SHA-256 próprio; valida gzip único e DTO
   integral. Depois autentica novamente e, sob locks, verifica mesmo
   titular/sessão/geração/época, expiração e revisão esperada. O manifesto e
   a revisão ativa avançam juntos em uma transação CAS. Repetir o mesmo
   commit retorna manifesto idêntico; versão/revisão divergente → 409.
   Resposta manifesto {id,generation,revision,versionId,bytes,sha256}.
6. GET /{id} retorna exclusivamente manifesto comprometido do titular e
   geração atuais, sem URL/chave S3. A nova época consentida pode ler
   backups já comprometidos na mesma geração; reservas de época anterior
   não podem ser publicadas. Não há enumeração nem transferência de
   biblioteca inteira pela API.
7. POST /{id}/download com
   {generation,revision,versionId,bytes,sha256} exatamente do manifesto →
   {manifest,download:{method:"GET",url,headers:{},ttlSeconds,expiresAt}}.
   A URL GET contém a versão exata autenticada, por até 60 s. O app
   baixa essa versão, valida SHA-256/bytes/gzip/DTO integral e revalida
   sessão imediatamente antes de aplicar a transação local. Não substituir
   dados locais por restauração sem consentimento; manter regras #23.

HTTP 403 denied (inclui titular/app/sessão/consentimento indevidos); 409
conflict (staging, revisão, expiração, integridade/protocolo de armazenamento,
quota), 413 limit, 400 invalid, 503 disabled/unavailable, 404 rota não
existente, 405 método não permitido. Não repetir alta taxa, truncar, trocar
identidade/edição ou reinterpretar 409 como sucesso. Conservar o backup local
e o último manifesto; nenhuma exclusão implícita. Valores/URLs assinadas,
credenciais, locators e nomes de obras não entram em logs. O host deve
desabilitar logs de corpo, Authorization e query strings nos proxys. Para
a futura integração Kotlin, BackupManifest deve persistir versionId opaco
junto com revisão, tamanho e digest; o adapter V1 de teste não atende este
contrato v2 sem alterações.

## Fronteiras ainda não configuradas

- `JwtVerifier` implementa a fronteira de assinatura usando API estilo
  PyJWT: mapa de chaves públicas confiáveis por kid explicitamente
  configurado, algoritmo RS256/ES256 fixado para cada chave,
  issuer/audience/exp/iat/sub/session_id/client_id conferidos. Não há
  discovery de JWKS pela URL/tokens nem leitura de variáveis de ambiente.
  **Provar em staging** as claims reais emitidas pela Conta Miau e client_id
  dedicado Miauyomi. Se a claim de cliente ou sessão não estiver disponível/
  verificável, não ativar; não aceitar metadata informada pelo usuário.
  Rotação confiável das chaves deve ser configurada e testada.
- `MetadataPlane` exige `lock_live(cursor, session)` injetado, que
  confira e bloqueie a sessão autoritativa ativa no mesmo PostgreSQL e
  na mesma transação, inclusive owner/client_id e revogação. O fixture usa
  tabela sintética. Não sabemos o contrato hospedado de auth.sessions,
  lock e revogação da Conta Miau; **não há implementação real**. JWT
  válido sozinho, cache, introspecção remota isolada ou espelho assíncrono
  não comprovam revogação concorrente. O adaptador de autorização e as
  operações de consentimento/rotacionar geração devem usar ordem de locks
  scope → sessão; provar sob concorrência. A geração precisa sobreviver
  a restore/failover fora do backup restaurado para invalidar escritores
  antigos. Schema scope default consent=false, nenhuma operação pública
  para mudar consentimento, época ou geração neste lote.
- `schema.sql` é proposta separada do histórico de migrations. Ledger
  mantém id/chave imutáveis, vínculo owner/generation/epoch/session,
  requestId, revisão esperada, bytes/digest, validade, expiração real
  da última URL concedida e versionId/manifesto quando comprometido.
  Não há cascade para a exclusão/rotação de scope. Reservas não publicadas
  (inclusive expiradas de geração anterior) contam para duas vagas até
  limpeza verificada; isto bloqueia novas reservas se a limpeza faltar
  em vez de criar staging ilimitado. Uma quota explícita e aprovada
  `max_committed` entre 1 e 100, sem apagar versões automaticamente,
  é obrigatória na composição. Não há retenção de "3 últimos", exclusão
  de backup/account purge, GC real ou recuperação pós-restore neste lote.
  O fluxo de expurgo de dados da conta e ledger de tombstones precisa de
  política e prova próprias antes de produção. Não apagar ledger porque
  a conta saiu nem reutilizar chaves.
- Conexão DB do servidor com autocommit desativado, role dedicado de menor
  privilégio somente no schema e sessões estritamente necessárias;
  não usar service_role no aplicativo. Não expor schema pela Data API.
  Schema revoga grants públicos/anônimos/autenticados e service_role, sem
  criar roles ou aplicar migração. A role de runtime ainda precisa ser
  definida e revisada em banco descartável.

## Prova mínima no staging AWS autorizado

Usar somente conta AWS pessoal da Clara **nunca** a conta/bucket do Pedro
ou do casamento. Antes de criar qualquer recurso, verificar identidade
da conta e região, escopo da autorização, orçamento e projeto; nenhuma
configuração foi feita aqui. Bucket privado novo/dedicado, Block Public
Access, Object Ownership bucket owner enforced, criptografia e TLS, sem
site/CDN pública. Versioning Enabled obrigatório; resposta "null" rejeitada.
Separar role assinadora (PUT condicional e GET versionado/HEAD de staging
do próprio prefixo) da futura role de cleanup. Negar listagem e exclusão
ao runtime comum, impedir outros escritores e sobrescrita, sem chave
permanente no APK. IAM e bucket policy precisam comprovar que
If-None-Match * e checksum são exigidos, não apenas declarados no código.
Assinaturas geradas via cliente AWS injetado; o candidato verifica que
Content-Length, Content-Type, If-None-Match e checksum foram de fato
incluídos na lista assinada. Caso SDK/policy não possam garantir tamanho/
imutabilidade, bloquear e rever data plane; não aceitar fallback
inseguro. Usar versão opaca e checksum real da resposta, não ETag.

Checklist do ensaio autorizado:
- IAM e contamiau reais em contas/testes descartáveis, sem dados pessoais:
  dois titulares, cliente errado, sessão/época/generation revogada durante
  validação, replay exato, CAS concorrente, falha de commit e restauração
  por versão. Provar que um titular não consegue consultar ou transferir o
  backup de outro. Provar acesso direto Data API negado.
- Enviar bytes sintéticos acima de 4,5 MB e até 6 MiB: controle JSON é pequeno,
  transferência PUT/GET direta, não proxy Vercel/portal. Testar headers
  faltantes/trocados, checksum, Content-Length, condição de não sobrescrever,
  versão nula/incorreta, URL expirada, perda de resposta PUT/recuperação HEAD,
  late upload após expiração/revogação. Verificar que commit só publica
  versão exata validada; medir memória/tempo de 24 MiB expandido no host.
- Links são bearer temporários e podem continuar válidos mesmo com revogação:
  bloquear renovação/commit/manifesto imediatamente; janela máxima PUT 120 s,
  GET 60 s deve ser aprovada. Se for necessária revogação instantânea da
  transferência, presigned URL não basta: outro data plane autenticado e
  limitado. Nunca submeter token Conta Miau ao S3.
- Cleanup futuro: manter ledger independente de exclusão/rotação, aguardar
  expiração real e janela comprovada de transferências em trânsito, listar/
  reconciliar somente versões da chave exata pelo role separado, usar
  versionId, tombstones permanentes e CAS de deleção. Jamais lifecycle
  genérico no prefixo misto nem apagar versão comprometida para abrir vaga.
  Provar retry sem duplicar, falha/rollback, atraso de PUT e nenhum objeto
  órfão antes de habilitar quota/retention reais.

Referências primárias já documentadas no #24:
[conditional writes](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html),
[GetObject VersionId](https://docs.aws.amazon.com/AmazonS3/latest/API/API_GetObject.html),
[presigned URLs](https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-presigned-url.html),
[Supabase sessions](https://supabase.com/docs/guides/auth/sessions).
Não utilizar o piloto EPUB do Miauboxd como evidência de autorização do Miauyomi.

## Testes

No checkout, sem instalar dependências:
```sh
python3 -B -m unittest discover -s server/miauyomi_backup/tests -p test_ports.py -v
```
Os testes de fronteira usam fake JWT/SDK e não provam criptografia/IAM,
boot/deploy ou autorização hospedada. Para PostgreSQL, reutilizar serviço
descartável loopback PG17 do workflow #24 (host 127.0.0.1, porta 55432,
banco fixture, credenciais sintéticas fixas). Em um **runner descartável**,
não no PC da Clara nem em banco existente:
```sh
python3 -B -m unittest discover -s server/miauyomi_backup/tests -p test_pg.py -v
```
Essa suíte cria somente schema candidato + tabela sessão sintética no banco
fixture; verifica biblioteca 500×100, CAS, replay, recuperação da versão,
revogação no intervalo de leitura, quota e ledger após remoção de scope.
Não foi executada localmente sem PostgreSQL/driver; não instalar nem
contornar. O workflow atual não foi modificado. Dependências de staging
estão em requirements-candidate.in como famílias para lock/revisão
posteriores, **não** um lock comprovado ou instrução de instalação. Nenhum
host de produção está configurado.


## Retenção opcional: três revisões confirmadas

A composição permanece OFF. O modo padrão não altera a quota histórica. Para o
modo de retenção, `retain_latest=3`, `max_committed=4` e um `cleanup_version(key, version_id)`
independente e autorizado são obrigatórios; `cleanup_grace_seconds>=60` é uma
configuração cujo valor real precisa de prova de duração de transferências. Depois
do CAS que publica o novo manifesto, a mesma transação marca aposentadas apenas
as revisões anteriores às três últimas na geração atual. Nenhum GET novo ou
consulta de manifesto aposentado é permitido; replay de reserve/commit permanece
um recibo idempotente, não promessa de restaurabilidade de versão aposentada.
O ledger e a identidade da versão nunca são apagados.

Uma nova reserva tenta reconciliar no máximo uma versão aposentada, sob o lock
scope/sessão, somente após expiração do último PUT/GET e da janela de grace.
A quota conta objetos ainda não confirmados como removidos. O callback deve
ser idempotente, verificar a ausência da versão exata, ter timeout e role separada
restrita ao prefixo; nunca apagar o objeto por chave sem VersionId ou remover
manifesto ativo. Se o callback não confirmar, a operação bloqueia. O modo mantém
até quatro revisões físicas na fase de rotação, mais as vagas staging existentes;
a quarta revisão não aposentada nunca é publicada. Se grace ainda não passou,
ou limpeza do staging falhou, uma nova sincronização pode retornar 409.

Nenhum adaptador de remoção real, policy IAM, migração hospedada ou ativação foi
incluído. Precisa autorização expressa para retenção e remoção, validação do papel
separado, TTL/janela em trânsito e teste no bucket Miau existente. Não aplicar
lifecycle genérico: cada reserva tem chave distinta e pode ser a versão atual
no S3. Retenção de gerações anteriores e limpeza do staging continuam gates
separados; não declarar produção pronta.
