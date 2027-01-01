# Dominó Estudo — APK assistido

App Android de **estudo** do dominó do Fixa, feito a pedido dele em
2027-01-01 ("Tem que fazer o APK"), mesmo com a régua de visão ainda não
fechada (ver `../PLANO.md`). Por isso o escopo é o seguro:

- **Assiste, não joga**: lê a tela com permissão (MediaProjection) e mostra
  mão lida, mesa, pontas, contagens, vez e pedra + ponta recomendadas numa
  janelinha flutuante móvel/minimizável. Quem toca é o Fixa.
- **Sem acessibilidade, sem toque automático, sem internet, sem injeção**
  nem leitura interna do jogo, sem evasão. Automático só depois do
  assistido provado no Redmi dele, em treino/partida combinada.
- **Não chuta**: leitura incerta, pedra suspeita/repetida, vez ambígua,
  quadro parado ou mesa cheia sem cadeia reconstruída = overlay diz o
  motivo e não recomenda. Recomendação só com a mesma leitura confirmada
  em 2 quadros consecutivos e na vez dele.

## Modos

- **2x2**: 7 pedras cada, sem compra, passa sem encaixe (confirmado no app
  Dominó MegaJogos: Clássico).
- **1x1**: 7 pedras + compra até encaixar (regra descrita pelo Fixa; o nome
  do modo/sala dele ainda falta confirmar — ver `../PLANO.md`).

## O que entrou do estudo offline

- Leitor portado de `../visao/ler_print.py` (mesmos limiares/zonas; provado
  sem erro nos 2 prints 1080x2400 dele). Pontas só nos casos simples
  provados: mesa vazia, 1 pedra, dupla + 1 ramo.
- Cérebro enxuto (`Cerebro.java`): contagem das 28, jogadas legais,
  heurística adaptada de `../motor/busca.py`, simulação leve com mãos
  amostradas entre as não vistas + inferência de passe. **Não** é o motor
  Python inteiro: sem determinizações exatamente consistentes com todo o
  histórico, sem solver exato de fim de mão, sem sinalização do parceiro.
  A força medida (62,0% 1x1 / 60,7% 2x2 vs guloso) é do motor Python;
  este cérebro ainda não foi medido.

## Relatório de sessão

Botão na tela principal gera `relatorio-domino-estudo.md` (modo, leituras,
recomendações, incertezas e tempos) e abre o compartilhamento para mandar
no chat depois de uma mão.

## Compilação

GitHub Actions (`.github/workflows/build-apk.yml`): `gradle assembleDebug`
e artefato **`domino-estudo-apk`** (zip normal do Actions, formato que
instala no Redmi). Java puro, sem dependências externas, minSdk 26,
targetSdk 34, versionCode 1.
