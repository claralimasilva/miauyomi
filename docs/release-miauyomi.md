# Próxima versão do Miauyomi

1. Mescle os PRs que devem sair juntos.
2. Em **Actions → Miauyomi · preparar próxima versão**, rode o fluxo na `main`. Ele compara a release estável assinada com `main` e propõe só o avanço do patch e do código Android. Uma tag ou branch existente nunca é sobrescrita.
3. Revise o PR de versão e mescle para publicar. Se GitHub Actions não puder abrir o PR, o resumo da execução fornece o link para abri-lo. Se o GitHub pedir aprovação para rodar as verificações do PR automatizado, aprove-as antes da mescla.

Exemplo: `2.0.0 / 83` vira `2.0.1 / 84`. O fluxo de release existente compila, valida e assina antes de criar `miauyomi-v2.0.1`. O feed só avança depois da release. O fluxo de preparação nunca cria tags nem toca na assinatura.

Para a 2.0.1, espere a validação da Conta Miau (#8) e a mescla de extensões faltantes (#9). A rolagem do #10 já está na main e entra junto. Mesclar apenas este PR de automação não publica uma release.
