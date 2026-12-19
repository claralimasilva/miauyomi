#!/usr/bin/env bash
set -euo pipefail
set +x
umask 077

repo=claralimasilva/Swipeyomi
alias_name=miauyomi-release
key_dir="${XDG_DATA_HOME:-$HOME/.local/share}/miauyomi-signing"
key_file="$key_dir/miauyomi-release.p12"

for cmd in gh keytool base64; do
    command -v "$cmd" >/dev/null || { echo "Instale $cmd antes de continuar." >&2; exit 1; }
done
gh auth status --hostname github.com >/dev/null
private=$(gh repo view "$repo" --json isPrivate --jq '.isPrivate')
[[ "$private" == true ]] || { echo "O repositório esperado precisa estar privado." >&2; exit 1; }

secrets=$(gh secret list --repo "$repo" --json name --jq '.[].name')
if grep -Eq '^(SIGNING_KEY|ALIAS|KEY_STORE_PASSWORD|KEY_PASSWORD)$' <<< "$secrets"; then
    echo "Já há configuração de assinatura no GitHub. Não vou sobrescrever nenhuma chave." >&2
    exit 1
fi

mkdir -p "$key_dir"
chmod 700 "$key_dir"
[[ ! -e "$key_file" ]] || { echo "Já existe uma chave local em $key_file. Não vou substituí-la." >&2; exit 1; }

read -r -s -p 'Senha nova da chave (mínimo de 16 caracteres): ' MIAUYOMI_LOCAL_PASSWORD
printf '\n'
read -r -s -p 'Confirme a senha: ' repeat_password
printf '\n'
[[ "$MIAUYOMI_LOCAL_PASSWORD" == "$repeat_password" && ${#MIAUYOMI_LOCAL_PASSWORD} -ge 16 ]] || {
    echo "As senhas precisam ser iguais e ter pelo menos 16 caracteres." >&2
    exit 1
}
unset repeat_password
export MIAUYOMI_LOCAL_PASSWORD
trap 'unset MIAUYOMI_LOCAL_PASSWORD' EXIT

keytool -genkeypair -keystore "$key_file" -storetype PKCS12 \
    -storepass:env MIAUYOMI_LOCAL_PASSWORD -alias "$alias_name" \
    -dname 'CN=Miauyomi, O=Miau Apps, C=BR' -keyalg RSA -keysize 3072 \
    -validity 10000
chmod 600 "$key_file"

fingerprint=$(LC_ALL=C keytool -list -v -keystore "$key_file" -storetype PKCS12 \
    -storepass:env MIAUYOMI_LOCAL_PASSWORD -alias "$alias_name" |
    awk '/SHA256:/{gsub(/:/,"",$2); print tolower($2); exit}')
[[ "$fingerprint" =~ ^[a-f0-9]{64}$ ]] || { echo "Não consegui conferir o certificado local." >&2; exit 1; }

echo "Chave gerada em $key_file. Faça uma cópia segura deste arquivo antes de continuar."
echo "Certificado SHA-256: $fingerprint"
read -r -p 'Registrar a mesma chave no GitHub privado? [s/N] ' confirmation
[[ "$confirmation" == s || "$confirmation" == S ]] || exit 0

# A entrada de cada segredo vem do stdin, nunca de argumentos do processo.
# A chave vai por último: o release não pode assinar com configuração parcial.
gh variable set MIAUYOMI_SIGNING_SHA256 --repo "$repo" --body "$fingerprint"
printf '%s' "$alias_name" | gh secret set ALIAS --repo "$repo"
printf '%s' "$MIAUYOMI_LOCAL_PASSWORD" | gh secret set KEY_STORE_PASSWORD --repo "$repo"
printf '%s' "$MIAUYOMI_LOCAL_PASSWORD" | gh secret set KEY_PASSWORD --repo "$repo"
base64 < "$key_file" | tr -d '\r\n' | gh secret set SIGNING_KEY --repo "$repo"
echo 'Assinatura cadastrada. Nenhuma release foi disparada.'
