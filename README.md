# DunkBot Treino — protótipo Android

Bot de estudo do Dunk City Dynasty para o **treino contra bot** (LeBron base do Fixa).
Ele lê a tela no próprio aparelho, mostra a decisão num overlay com botão **PARAR**
sempre visível e toca nos botões do HUD. Nada escondido, sem ranked.

## O que tem no código

- `MainActivity.kt` — tela de preparo: permissões de sobreposição, acessibilidade e captura.
- `BotService.kt` — captura de tela com permissão (MediaProjection), laço de leitura
  rápido sem sleep fixo em partida (fps/ms por quadro no overlay e no relatório de
  sessão), overlay com decisão + PARAR, execução dos toques.
- `LeitorTela.kt` — templates de HUD + anéis/ícone por cor numa passada só nos pixels,
  ROI ao redor do alvo rastreado (passo 4 fora, quadro-chave completo a cada 6) e
  previsão de posição compensando a latência pro movimento (toco/roubada só com alvo
  visto neste quadro, perto e confirmado).
- `Decisao.kt` — regras do playbook: infiltrar com Carga do Tanque → enterrar,
  passar pro livre, Passada do Rei/Fadeaway quando o defensor recua, espaçar sem
  bola pro Concentrado 3, Negação Absoluta na animação do atacante.
- `Botoes.kt` — coordenadas dos slots do HUD em 2400x1080, calibradas dos vídeos do Fixa.
- `ToqueService.kt` — toques e joystick via `dispatchGesture` (acessibilidade).

## Como compilar e instalar no Redmi Note 13 Pro 4G

Pré-requisito: Android Studio (ou JDK 17 + Android SDK 34 + Gradle 8.7+) num PC.
Nesta máquina de trabalho não há Java/SDK, então o APK ainda não foi gerado aqui.

1. Abrir a pasta `bot-android/` no Android Studio e deixar sincronizar
   (ele gera o wrapper do Gradle automaticamente).
2. No Redmi: Configurações → Sobre o telefone → tocar 7x em "Versão do MIUI/HyperOS"
   para liberar opções de desenvolvedor; ativar **Depuração USB**.
3. Conectar o Redmi no PC, aceitar a depuração e rodar o app pelo Android Studio
   (botão ▶), ou gerar o APK (`Build → Build APK`) e instalar o arquivo no celular.
4. No HyperOS, liberar também: **Exibir sobre outros apps**, **Acessibilidade →
   DunkBot Treino - toques** e, nas configurações do app, **início automático**
   + bateria **sem restrições** (senão o sistema mata o serviço).
5. Abrir o DunkBot Treino, seguir os passos 1-3 da tela, aceitar a captura,
   abrir o jogo no **treino contra bot** e observar o overlay. PARAR encerra tudo.

## Calibração pendente (primeiro teste ao vivo)

- Conferir os slots 1-4 do arco direito: qual habilidade cai em cada slot no
  ataque e na defesa (os rótulos mudam por contexto).
- Trocar a heurística de cor do `LeitorTela` por templates dos rótulos
  ("Arremessar" x "Negação Absoluta", "Passada do Rei"), reaproveitando a leitura
  que mediu 98% de acerto nos vídeos.
- Ajustar tempos do combo Carga do Tanque → enterrada.
