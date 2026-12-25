# Backup manual da biblioteca com a Conta Miau

A sincronização V1 grava o snapshot em JSONB com limite de 2 MiB no PostgreSQL. O backup manual usa o mesmo DTO de biblioteca e compacta o snapshot inteiro em gzip antes do envio. Os tetos são 6 MiB comprimidos (6.291.456 bytes) e 24 MiB expandidos (25.165.824 bytes). O segundo valor é provisório para o primeiro lote, seguindo o ensaio descartável. Estourar um limite interrompe a operação inteira antes de publicar ou restaurar.

A referência [ea881697](https://github.com/claralimasilva/miauyomi/commit/ea8816972617ff9541b1da478dcb8b4fd970b83d) registrou 13.668.779 bytes de JSON e 5.098.307 bytes em gzip para 500 obras × 100 capítulos, restaurados byte a byte no ensaio. O Actions deste lote exercita um snapshot equivalente em PostgreSQL 17 com S3 sintético e usa o codec Kotlin nos testes do app.

## Fluxo

1. O gateway deriva proprietário e geração da sessão Conta Miau validada. A reserva recebe a revisão esperada, o tamanho comprimido e o SHA-256. O servidor gera o ID e a chave privada `miauyomi/<id>.json.gz`. A reserva expira após dez minutos.
2. O handler confere tamanho e digest e guarda uma versão imutável no staging privado. O gateway de ensaio recebe os bytes autenticados e guarda a chave no servidor.
3. Antes de publicar, o handler lê a versão exata, verifica SHA-256, tamanho, o cabeçalho e o fim do gzip e valida o DTO V1. Revalida a sessão e a expiração na transação que compara a geração e a revisão esperada. O manifesto e a revisão visível mudam juntos. Um conflito ou erro preserva o último manifesto. Repetir o commit com o mesmo ID e versão devolve o manifesto gravado.
4. A restauração consulta um manifesto completo do próprio usuário e pede a versão correspondente. O app valida todo o conteúdo em memória limitada. Antes de abrir a transação local, verifica novamente a identidade e a geração da sessão Conta Miau. A troca de conta fica serializada com a aplicação local.

A restauração recupera categorias, obras e capítulos ausentes, inclusive obras não favoritadas e capítulos sem progresso presentes no snapshot. Quando uma obra ou capítulo já existe, seus campos locais prevalecem. A restauração não faz a mescla por versão da sincronização V1. Uma marca local, gravada na mesma transação e removida com a obra, preserva no próximo backup grande uma obra restaurada não favoritada sem timestamp. A marca não altera o timestamp, o DTO nem a seleção da sincronização V1; obras comuns em cache não entram apenas por existir no catálogo. As referências de fontes reaproveitam o mecanismo existente após a transação, preenchendo apenas referências ausentes. Se o snapshot contiver o ID de fonte agregada, a restauração o rejeita por inteiro antes de qualquer gravação. Os vínculos entre obras e capítulos agregados dependem do formato de backup local.

O backup cobre obras de biblioteca, fontes, categorias e capítulos representáveis no DTO cloud V1, inclusive capítulos sem progresso. Arquivos, fontes locais/agregadas, configurações, histórico detalhado e conteúdo privado seguem no fluxo de backup local existente. Se um item do snapshot remoto exceder o formato permitido, a operação falha inteira. Backups legados continuam acessíveis pelos fluxos existentes.

## Ativação

O gateway padrão do app está ausente e os métodos manuais ficam desativados. O esquema PostgreSQL fica em `supabase/tests/large_backup`, fora de migrações. A suíte aceita apenas o banco descartável em loopback, com sessão e armazenamento em memória sintéticos. Ela prova a transação PostgreSQL e o contrato de versão do objeto no adaptador. Para ativar, ainda faltam o contrato HTTP hospedado, a verificação real das sessões e do consentimento Conta Miau, as permissões e o versionamento do bucket S3, os limites de ingresso e a limpeza durável de staging expirado. A retenção e o agendamento ficam para um lote posterior.
