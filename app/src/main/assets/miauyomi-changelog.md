# Novidades do Miauyomi

## Miauyomi 2.0.18
- feat: add optional featured cover manga screen layout
- fix: tolerate anonymous GitHub API rate limit in verify_public

## Miauyomi 2.0.17
- O atualizador interno passa a ler tamanho, integridade e arquiteturas dos APKs direto do feed oficial, evitando bloqueios da API do GitHub e preservando o instalador verificado após rotação de tela.
- Melhorias de estabilidade e experiência na Conta Miau e na sincronização: estado claro da sessão, proteção contra duplo clique, mensagens acionáveis offline e recuperação segura do cofre local.
- Correções no monitorador Miauboxd [BETA]: revínculo após remoção no servidor, sincronização contínua de obras com muitos capítulos, confirmação em dois passos para parar monitoramento e feedback ao abrir o app.

## Miauyomi 2.0.16
- O monitorador Miauboxd [BETA] atualiza automaticamente o catálogo das obras vinculadas após a atualização normal da biblioteca, incluindo os capítulos novos ainda não lidos.
- O revínculo conclui a remoção pendente do vínculo anterior antes de confirmar um novo, preservando o histórico e o consentimento individual.

## Miauyomi 2.0.15
- O contador de monitoradores na ficha da obra permite a quebra do texto sem reticências, mantendo a contagem e a descrição acessível.

## Miauyomi 2.0.14
- O atualizador prioriza o espelho público oficial, escolhe o APK compatível com a arquitetura do aparelho e mantém as verificações de versão, tamanho, integridade, pacote e assinatura.
- O aplicativo explica falhas na consulta ou no download e oferece acesso aos downloads oficiais, sem instalar arquivos não verificados.
- Melhorias no fluxo do monitorador Miauboxd [BETA], na abertura de obras vinculadas e na contagem de monitoradores.

## Miauyomi 2.0.13
- O monitorador Miauboxd [BETA] usa o mesmo painel dos outros monitoradores, com status, nota disponível e número do capítulo, em vez da contagem de recibos de leitura.
- O progresso local permanece visível mesmo sem conexão, com indicação quando a sincronização está pendente ou ainda não foi confirmada.
- A busca mantém o estado de carregamento até a consulta ao catálogo terminar. Falhas de verificação e preparação têm mensagens específicas e opções de nova tentativa, sem criar ou vincular obras automaticamente.

## Miauyomi 2.0.12
- O monitorador Miauboxd [BETA] permite buscar, selecionar ou cadastrar uma obra personalizada e confirmar o vínculo sem sair do Miauyomi. A criação nativa depende da liberação do beta e do consentimento explícito.
- A sincronização preserva o histórico e o vínculo individual, incluindo a importação dos capítulos anteriores sem inventar datas de leitura.
- Após restaurar a biblioteca, obras com extensão ausente exibem uma forma de localizar a extensão correspondente quando o identificador é conhecido, sem instalar nada automaticamente nem alterar as preferências de segurança.

## Miauyomi 2.0.11
- O monitorador Miauboxd [BETA] separa a busca na biblioteca da descoberta em catálogos públicos, com candidatos para seleção manual.
- Ao criar uma obra personalizada pelo monitorador, o Miauboxd recebe um rascunho editável com os metadados disponíveis. O cadastro e o vínculo continuam dependendo da sua confirmação.
- Ao retornar do Miauboxd, a busca privada é atualizada uma vez, preservando a sessão e a seleção. A sincronização de capítulos mantém o consentimento individual e o escopo da obra vinculada.

## Miauyomi 2.0.10
- O monitorador Miauboxd segue o fluxo dos demais rastreadores: ao adicionar um vínculo, a busca começa automaticamente. A ficha vinculada pode ser aberta diretamente, e o retorno entre os dois apps preserva a biblioteca.
- A integração individual da Conta Miau inclui o catálogo de capítulos da obra vinculada e a sincronização de novas leituras, inclusive capítulos fracionários. Vínculos, remoções e retomadas preservam o histórico já existente.
- A sincronização remota depende do acesso autorizado ao piloto e do consentimento da conta para a obra. O catálogo importado não inventa datas de leitura, e a biblioteca local permanece preservada.

## Miauyomi 2.0.9
- Preparação do monitorador Miauboxd: busca individual no mesmo fluxo dos demais monitoradores, fila persistente de capítulos lidos e suporte a capítulos fracionários.
- A integração remota permanece desativada até a validação final da Conta Miau. A biblioteca local e o histórico existente são preservados.

## Miauyomi 2.0.8
- A ação Procurar no Miauyomi abre uma tela de busca dedicada, sem encerrar o leitor que já estiver aberto. Voltar da busca preserva a tela anterior e a posição de leitura.
- Uma obra favorita com correspondência local exata continua abrindo diretamente; em caso de dúvida, a busca fica editável. A abertura externa respeita o bloqueio do app e a configuração inicial, sem cadastrar obras, vincular contas ou alterar o progresso automaticamente.

## Miauyomi 2.0.7
- A atualização oficial exibe a porcentagem calculada pelos bytes realmente baixados, quando o tamanho é confiável, e a quantidade baixada quando o total não pode ser confirmado. A verificação do APK continua obrigatória.
- A notificação de atualização de extensões agora usa o ícone do gatinho do Miauyomi.
- Procurar no Miauyomi abre diretamente uma obra já salva quando a correspondência local exata é única. Se houver dúvida, mantém a busca editável. Nenhum cadastro, vínculo ou progresso é alterado automaticamente.

## Miauyomi 2.0.6
- O download da atualização oficial mostra o progresso quando disponível, sem abrir o navegador.
- O monitorador Miauboxd destaca uma correspondência individual quando o ID oficial da fonte e a edição são compatíveis; a escolha continua manual em caso de dúvida.
- A ação Procurar no Miauyomi abre uma busca local editável de obras já salvas, por título ou ID público. Não cadastra obras nem altera vínculos ou progresso automaticamente.

## Miauyomi 2.0.5
- Monitorador Miauboxd: selecione uma referência por obra e use Abrir no Miauboxd para localizar ou cadastrar a obra individualmente. A referência fica neste aparelho; a sincronização de capítulos entre os apps ainda não está disponível.
- Os nomes dos novos backups locais usam Miauyomi, preservando a compatibilidade com arquivos anteriores.
- Ajustes da identidade visual nas notificações.
- Preparações internas para backups de bibliotecas grandes; o envio e a restauração pelo S3 ainda não estão habilitados.

## Miauyomi 2.0.4
- Os botões de volume passam a usar a mesma rolagem do toque nas zonas de navegação dos webtoons. A animação segue a configuração do leitor e deixa o Android escolher a frequência de atualização da tela.

## Miauyomi 2.0.3
- Atualizações oficiais baixadas dentro do app, sem sair para o GitHub nem fazer login.
- Notificação diária de novas versões oficiais, sem download automático.
- Histórico de novidades próprio, em português, disponível sem internet nas telas de atualização e Sobre.
- Resumo das mudanças do Miauyomi no aviso de nova versão, sem confundir notas do Komikku.

## Miauyomi 2.0.2
- O ícone exibido na notificação da integração Discord agora usa a identidade visual do Miauyomi.

## Miauyomi 2.0.1
- Conta Miau: sincronização da biblioteca, favoritos, categorias e progresso de leitura entre aparelhos, com mescla dos dados.
- A biblioteca restaurada identifica as obras que dependem de extensões ainda não instaladas e ajuda a encontrar essas extensões.
- Rolagem de webtoons mais suave com os botões de volume.
- Google Drive foi substituído pela Conta Miau como opção de sincronização integrada; os backups locais continuam disponíveis.

## Miauyomi 2.0.0
- Primeira versão com numeração própria do Miauyomi, baseada no Komikku 1.14.2.
- Tema Padrão Miau, novas fontes, ícones e cabeçalho do gato leitor; os demais temas continuam disponíveis.
- Catálogo Keiyoushi cadastrado nas novas instalações, sem instalação automática de extensões.
- Consulta da versão oficial e atualização do aplicativo pelo menu Mais.
- Releases com assinatura permanente do Miauyomi e tags próprias, preservando a compatibilidade de atualizações.
