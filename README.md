<div align="center">
  <img width="144" alt="Ícone do Miauyomi" src="./app/src/main/res/drawable-nodpi/miauyomi_launcher_art.png">
  <h1>Miauyomi</h1>
  <p>Seu cantinho de leitura de mangás no Android. 🐾</p>
  <p><a href="https://github.com/claralimasilva/miauyomi-downloads/releases/latest"><strong>Baixar o Miauyomi</strong></a></p>
</div>

## Como instalar

1. Abra a [release mais recente](https://github.com/claralimasilva/miauyomi-downloads/releases/latest) no repositório público de downloads oficiais.
2. Em **Assets**, escolha o APK **arm64-v8a** para a maioria dos celulares Android recentes. Se não souber qual escolher, baixe o **universal**, o arquivo `Miauyomi-v…apk` sem arquitetura no nome.
3. Abra o APK e siga a confirmação do Android. O Miauyomi requer **Android 8.0 ou superior**.

Já usa Komikku ou Swipeyomi? Faça um backup no aplicativo antigo e restaure no Miauyomi antes de desinstalar qualquer coisa. A biblioteca não migra só por instalar o APK.

## Como saber se tem atualização

Abra **Mais → Atualizar Miauyomi**. Nas versões compatíveis, abaixo do botão aparecem **Versão atual** e **Versão mais recente**. O comparativo usa o [JSON de versões](https://miauyomi-versao.vercel.app/version.json), sem precisar entrar no GitHub para consultar.

- Se houver versão nova, toque em **Atualizar Miauyomi**. O download ocorre dentro do aplicativo, sem login no GitHub. O Android pede a confirmação de instalação.
- Para atualizar um APK antigo que ainda não tem esse recurso, baixe uma vez a versão assinada em [Releases](https://github.com/claralimasilva/miauyomi-downloads/releases/latest). Instale por cima do Miauyomi já instalado, com a mesma assinatura, para manter sua biblioteca.
- O aplicativo avisa de novas versões oficiais uma vez por versão, respeitando as permissões e o canal Atualizações do Android. O toque abre o atualizador interno, sem baixar automaticamente.
- Em **Sobre → Novidades**, consulte o histórico próprio do Miauyomi, inclusive offline.
- Se aparecer **Não foi possível consultar**, tente novamente mais tarde. Isso não significa que o app está atualizado.

## O que você encontra aqui

- **Biblioteca e leitor:** organize as obras por categoria e deslize entre elas sem voltar à biblioteca.
- **Padrão Miau:** tema da família Miau Apps. Os outros temas do Komikku continuam disponíveis.
- **Extensões:** abra **Navegar → Extensões** e escolha as que quer usar. Nas novas instalações, o catálogo Keiyoushi vem cadastrado, sem instalar extensões sozinho.

## Desenvolvimento

O Miauyomi usa numeração própria a partir da **2.0.0**. A sequência interna do Android continua crescente para atualizar por cima da versão derivada do Komikku, sem reinstalar.

O código principal fica em `main`. As tags próprias usam o prefixo `miauyomi-` (por exemplo, `miauyomi-v2.0.0`) para preservar o histórico do Komikku. No app e no nome do APK aparece só a versão. Releases estáveis são publicadas só depois da compilação, dos testes e da verificação da assinatura. O catálogo de versões publica apenas o número da última release estável com APK disponível; somente APKs oficiais assinados ficam no espelho público separado; código-fonte permanece privado.

## Créditos e licença

O Miauyomi é um fork independente do [Komikku](https://github.com/komikku-app/komikku), da equipe do Komikku, baseado também no trabalho dos projetos [Mihon](https://github.com/mihonapp/mihon) e [TachiyomiSY](https://github.com/jobobby04/TachiyomiSY). Não é uma edição oficial do Komikku.

O código segue a [Apache License 2.0](./LICENSE). Os créditos e avisos do projeto derivado estão em [NOTICE](./NOTICE).
