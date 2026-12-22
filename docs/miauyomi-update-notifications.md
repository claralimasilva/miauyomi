# Notificação oficial

Reutiliza AppUpdateJob, canal/ID Atualizações, período 24h com rede e cache do feed também no startup. Verifica metadata pública da release após conferir versionCode superior à versão instalada/último aviso. Respeita a permissão e canal Android; toque abre diálogo nativo sem iniciar download. Teste físico ainda obrigatório (Android fechado/aberto, permissão/canal, falha offline, dedup após reiniciar, instalação com assinatura permanente).
