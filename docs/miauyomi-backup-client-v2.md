# Cliente Android de backup manual grande v2 (OFF)

Base original a6b76816; candidato alinhado à main oficial 2.0.9/92 (da1f0fea). Contrato do candidato de metadata plane:
[docs/miauyomi-backup-metadata-v2.md no 2103a69](https://github.com/claralimasilva/miauyomi/blob/2103a69ce4bfdc547a8be9a126f751641515961e/docs/miauyomi-backup-metadata-v2.md).
O cliente V2 usa o contrato de backup versionado para a sincronização
manual da Conta Miau. A composição de rede exige um release privado
explicitamente habilitado e as duas origens aprovadas; os demais builds ficam OFF. Os testes continuam com dois hosts HTTPS distintos .invalid
e um interceptor local sem acesso à rede.

## Protocolo manual

- Obter sessão verificada e confirmação explícita da pessoa. Ler o snapshot
  completo de biblioteca representável com readLibrary(forBackup=true) no
  host; a classe não toca o banco ou o histórico. prepare guarda geração,
  época, revisão e ID de requisição, gzip limitado de #22 e SHA-256 exato.
  Vincular à identidade/geração local da sessão sem guardar token no
  prepared. 6 MiB comprimidos e 24 MiB expandidos; nada é cortado.
- reserve congela o mesmo objeto, mesmo requestId e bytes para permitir
  replay explícito em memória. A resposta tem de confirmar geração, época,
  revisão, tamanho, checksum e id da reserva. Se já comprometida, devolver
  manifesto comprovado. Não gerar outro ID automaticamente.
- upload usa somente URL HTTPS do host de armazenamento autorizado, chave
  exatamente /miauyomi-v2/{id}.json.gz, método PUT, Content-Length
  exato, Content-Type application/gzip, If-None-Match * e
  x-amz-checksum-sha256. Headers retornados e SigV4 SignedHeaders devem ser
  exatamente os esperados; validar host/porta/path/query, parâmetros únicos,
  expiração assinada e expiração atual. URLs assinadas são autorização
  temporária sensível, nunca logadas; o Bearer Conta Miau vai somente ao
  controle, não ao S3. Proibir cookie, apikey, redirect, fallback de origem,
  autenticação e retry automático pelo cliente HTTP. Corpos POST/PUT são
  one-shot e rejeitam uma segunda escrita. O tag por Call e interceptor
  de rede recusam método/URL alterados, ausência do tag ou uma segunda
  passagem de rede antes de enviar a requisição.
- Se o PUT se torna incerto (inclusive cancelamento), não repetir
  automaticamente nem gerar uma nova reserva. Segundo PUT sobre o mesmo
  prepared é bloqueado. recoverUpload chama o endpoint próprio apenas após
  tentativa de PUT; servidor deve conferir a chave imutável única, tamanho,
  checksum e a autorização atual. A versão opaca recuperada fica vinculada
  à mesma reserva. Recuperação não publica. commit explícito usa essa versão
  exata; resposta comprova id, geração, revisão esperada +1, versão e
  integridade. Repetição de commit idêntico ou reserve perdido usa o mesmo
  objeto, preserva o último manifesto e não faz novo upload. Falhas não
  autorizam outro envio.
- Restore recebe snapshotId, consulta head e manifesto versionado, confere
  resposta do pedido download campo a campo e exige GET assinado para a
  versão exata. Verifica validade imediatamente antes do GET, após headers
  e ao terminar de consumir bytes, content-type, content-length, versionId
  e SHA-256. Limites integrais do codec #22/#23 valem antes de devolver o
  snapshot. Reconsulta geração/época e sessão ao final. O host deve rejeitar
  fontes agregadas como #23 e revalidar por withCurrentRestoreSession
  imediatamente antes/depois de aplicar a transação local. A classe não
  restaura nem mescla automaticamente.

Os objetos de replay são somente em memória neste lote. O futuro host
deve implementar staging **local privado, durável, sem credencial** para
requestId/bytes/revisão/versão e reconciliação explícita antes de retomar
após reinício; não afirmar retomada após processo morrer. Há um bloqueio
concreto: o gateway conta todas as reservas não publicadas e não limpas,
inclusive expiradas, e rejeita uma terceira. A limpeza de versões
publicadas aposentadas não reconcilia staging abandonado. Se uma operação
for interrompida, não iniciar outra reserva por tentativa e erro. O head
anterior e a biblioteca local permanecem; a recuperação durável é condição
para uso rotineiro, não parte deste piloto. O codec não
transporta downloads, configurações, páginas ou fontes agregadas. A
inserção local continua no mecanismo restaurador #23.

## Guardas e limites

O controle manda JSON <= 2048 B e aceita JSON <= 16 KiB, no-store, sem
campos extras/duplicados. Revisões/épocas são decimais canônicas, nunca
Double. VersionId é opaco, não UUID nem ETag; rejeitar vazio/null,
controles ou >1024 bytes. No data plane, aceitar somente origem/path
estritos de configuração aprovada e não seguir redirecionamentos. O
transporte fixture não permite proxy, cookies, retry ou autenticação
automática. O OkHttp 5.3.2 ainda pode propor follow-ups HTTP (503 com
Retry-After: 0 ou HTTP/2 421) mesmo com retryOnConnectionFailure(false).
Por isso há corpo one-shot e gate de rede de uma passagem por Call. O
interceptor fixture de aplicação não exercita o RetryAndFollowUpInterceptor
real: testes unitários do gate e do corpo provam apenas suas regras locais.
Uma segunda conexão pode ser preparada antes do gate de rede; a prova real
de que nenhum segundo envio de bytes ocorre permanece um requisito de
staging para GET/POST/PUT, incluindo 503/421. Não habilitar produção antes
dessa prova. A leitura/cancelamento estão conectados ao Call até fechar a
resposta. Exceções de rede/armazenamento não são reproduzidas com URLs.
Vínculo local confere proprietário, localGeneration e origem da sessão
antes/depois de I/O; não é prova criptográfica de sessão remota. O contrato
servidor deve verificar JWT, clientId, sessão, consentimento e geração
autoritativos sob lock. Uma URL assinada pode continuar válida até 120 s
(PUT) ou 60 s (GET) mesmo depois da revogação: tradeoff pendente da prova
staging e autorização. Cancelar/bloquear publicação não garante remoção
dos bytes já enviados; ledger e cleanup do servidor são responsáveis.

## Verificação e ativação futuras

Testes em MiauyomiBackupV2ClientTest usam OkHttp Interceptor e hosts
.inválidos, sem MockWebServer adicional, sockets ou dependências novas.
Cobrem snapshot sintético 500×100, replay reserva/commit, upload cuja
resposta foi perdida e recuperação explícita, troca de sessão mesmo com
mesmo owner antes/depois de PUT, expiração do PUT/GET, URLs/headers/query,
versão errada/corrupção, cancelamento, duplicatas JSON, gate por Call e
corpo one-shot. Escrevemos testes,
mas Gradle/Spotless/Android não foram executados no ambiente local.
Rodar os testes focados e os existentes de backup grande no Actions
autorizado, antes da revisão integrada.

Para ativar posteriormente: aprovar endpoint HTTPS exato e allowlist de
storage AWS na conta Clara (nunca Pedro), prova de assinatura de headers,
data plane versionado, TTL e revogação, conta/callback real, CAS/ledger,
quotas, cleanup, restart seguro e teste físico. A factory privada abaixo não representa
ativação oficial; a produção normal continua OFF, não usar caminhos derivados de dados externos. Não substituir
a sincronização V1 pela restauração automática nem anunciar que o login
resolveu o limite de 2 MiB.

## Entrada manual no Android

O job de **Sincronizar agora** seleciona o cliente V2 somente no build
`release` privado, com a configuração explícita:

| Variável | Valor |
| --- | --- |
| `MIAUYOMI_BACKUP_V2_PRIVATE_PILOT` | `true` |
| `MIAUYOMI_BACKUP_V2_CONTROL_ORIGIN` | `https://miauyomi.vercel.app` |
| `MIAUYOMI_BACKUP_V2_STORAGE_ORIGIN` | `https://miau-buckets-privados-miauboxdeebooks-deomuhbhconq.s3.us-east-2.amazonaws.com` |

A flag é `false` por padrão, e as origens não entram no BuildConfig dos
builds normais. Debug e variantes clonadas de release permanecem OFF.
Uma configuração ativada sem ambas origens exatas falha fechada no build
e na factory; não recua para V1. O cliente usa a sessão atual da Conta
Miau e restringe o bearer à origem de controle. A transferência direta
usa somente o destino S3 aprovado. Nenhuma credencial AWS entra no APK.

O candidato preserva o applicationId oficial `app.clarals.mangaswipe`,
versão 2.0.9/92 e as migrations da main. Não altera a configuração de
assinatura. Antes de qualquer entrega privada, o build deve comprovar
certificado oficial e versão/código do APK instalado, nunca usar assinatura
debug nem downgrade, e não publicar em feed oficial. A ativação do
servidor permanece independente, com owner único autorizado e gateway OFF
até a prova real; não use o head real da conta habitual em teste sintético.
Faça uma tentativa manual em uma conta de teste isolada, sem atualização
automática e sem limpeza. Em caso de falha, pare; não repita a criação de
reserva antes da verificação. O app informa conflito/envio pendente e
preserva localmente todas as obras, capítulos e categorias.

A primeira sincronização V2 tem como referência o snapshot V1, lido
sem escrever nele. As seguintes mesclam a biblioteca com o manifesto V2
ativo. A reserva usa a revisão lida antes da mescla e o resultado só é
aplicado localmente após confirmação da revisão e do vínculo da sessão.
Um 409, a revogação ou falha do gateway interrompem a operação. Não há
fallback para gravação V1 após erro de V2. A leitura de V1 na inicialização
não estabelece sincronização bidirecional com aparelhos ainda em V1.
