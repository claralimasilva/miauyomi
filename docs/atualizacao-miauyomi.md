# Atualização e assinatura do Miauyomi

Este PR é para a versão oficial, não para as prévias com o sufixo de pacote
`.beta`. Faça backup da biblioteca no app anterior antes de migrar para a
primeira instalação oficial. Não desinstale o app anterior antes de conferir a
restauração. Atualizações oficiais posteriores preservam os dados mantendo
`app.clarals.mangaswipe`, a mesma chave e versões crescentes.

## Chave permanente (proprietária do repositório)

No seu próprio computador, faça login no GitHub CLI e execute, a partir deste
checkout, `bash scripts/configurar-assinatura-miauyomi.sh`. Você precisa de
`gh`, `keytool` do JDK e acesso administrativo ao repositório privado.
Guarde o PKCS#12 gerado em local seguro e a senha separadamente. Não envie
arquivo nem senha no chat. O script não sobrescreve chaves existentes. Se uma
assinatura já estiver em uso, preserve-a: não gere outra para substituir.

A chave deve ser cadastrada antes de mesclar a primeira release oficial, no
PR #1. O workflow deste PR também verifica a impressão SHA-256 pública do
certificado. O script não publica nem mescla nada.

## Ativar busca e download dentro do app

Crie uma GitHub App da sua conta, habilite o fluxo de dispositivo e dê somente
a permissão de repositório **Contents: Read-only**. Desative webhook se não for
usar. Permita instalar só na sua conta e instale somente no repositório privado
`Swipeyomi`. Cadastre apenas o **Client ID** público como variável de Actions
`MIAUYOMI_UPDATES_CLIENT_ID`. Não configure cliente secreto, senha ou PAT no
APK. O fluxo usa autorização explícita no navegador, e o token fica só em
memória enquanto a tela do Miauyomi estiver aberta. Sem configuração, o botão
continua abrindo as Releases no navegador.

Teste com uma versão oficial menor (mesmo pacote e mesma assinatura) e uma
release privada assinada mais nova. Confira autorização, associação da conta ao
repo, download, rejeição de APK modificado, confirmação do Android e preservação
da biblioteca. Nas prévias do PR, apenas o link para o GitHub é oferecido.

Referências: [GitHub App e fluxo de dispositivo](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-a-user-access-token-for-a-github-app),
[APK de uma release](https://docs.github.com/en/rest/releases/assets),
[assinaturas e atualização no Android](https://developer.android.com/google/play/app-updates).
