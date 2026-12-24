# Resumo do bot — protótipo Android (2026-12-22)

## O que foi construído

Projeto Android completo em código-fonte (Kotlin, sem dependências externas),
em `workspace/dunk-city-dynasty/bot-android/`:

1. **Captura de tela com permissão** — MediaProjection, com a tela de aceite do Android.
2. **Overlay flutuante** — mostra a decisão atual e tem botão **PARAR** vermelho bem visível.
3. **Toques** — AccessibilityService com `dispatchGesture`, nas coordenadas do HUD
   2400x1080 calibradas dos vídeos do Fixa (Passada do Rei, Arremessar/Negação
   Absoluta, slots 1-4, joystick).
4. **Decisão** — regras do playbook do LeBron base: Carga do Tanque → enterrar com
   ângulo livre; passe pro companheiro livre; Passada do Rei (com Moral) ou
   Fadeaway quando o defensor recua; espaçar sem bola pro Concentrado 3;
   Negação Absoluta quando o atacante anima o arremesso.
5. **Somente treino contra bot** — sem ocultar automação, sem anti-cheat, sem ranked.

## O que já funciona em código x o que falta provar

- Pronto em código: estrutura do app, permissões, captura, overlay, laço
  leitura→decisão→toque, sequências de combo e botão de parar.
- **Não compilado ainda**: esta máquina não tem Java, Gradle nem Android SDK.
  Falta compilar (Android Studio num PC) e instalar no Redmi — passo a passo no README.
- Leitura de tela v1 é por cor nas regiões fixas; os templates de rótulo que
  mediram 98% nos vídeos entram na calibração ao vivo.
- Slots 1-4 estimados dos quadros; conferir qual habilidade cai em cada slot
  no primeiro teste.

## Próximo passo prático pro Fixa

1. Dizer se tem um PC com Android Studio (ou se quer que a gente instale o
   caminho de compilação de outro jeito) para gerar o APK.
2. Instalar no Redmi, liberar as 3 permissões + bateria sem restrições.
3. Primeiro teste: abrir o treino contra bot com o overlay ligado e conferir
   se os toques caem nos botões certos — aí a gente calibra slot por slot.
