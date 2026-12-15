# Minha Corrida

Mostra, em cima do Uber Driver e do inDrive, **quanto você ganha por km rodado**:

    R$/km = valor da corrida ÷ (km até o passageiro + km da viagem)

## Arquitetura
- **core** (Kotlin puro): parsers por plataforma → cálculo do R$/km → classificação contra o mínimo. Testado na JVM.
- **app** (Android): `RideReaderService` (Acessibilidade) lê os textos da tela, `RideOverlayController` mostra o resultado.
- Lê a árvore de acessibilidade em vez de print + OCR, por isso responde em ~0,1 s.

## Como rodar
1. Abra a pasta no **Android Studio** (Ladybug ou mais novo) e aguarde o *Gradle Sync*.
2. Rode os testes do núcleo: `gradle :core:test`.
3. Instale no celular (*Run ▶ app*).
4. No app, toque em **Ativar leitura de tela** → *Apps instalados* → **Minha Corrida** → ativar.
   - Android 13+: se aparecer "configuração restrita", vá em *Configurações → Apps → Minha Corrida → ⋮ → Permitir configurações restritas* e tente de novo.
5. Defina o **mínimo R$/km**. Overlay verde = atinge o mínimo; vermelho = abaixo.

## Exemplos (das telas reais)
| App | Valor | Busca | Viagem | Total | R$/km |
|---|---|---|---|---|---|
| Uber | R$ 8,91 | 6,6 km | 2,3 km | 8,9 km | **R$ 1,00** |
| inDrive (detalhe) | R$ 10 | 3,3 km | 7,3 km | 10,6 km | **R$ 0,94** |
| inDrive (lista) | R$ 10 | — | 7,0 km | 7,0 km | R$ 1,43 (só trajeto) |

## Prioridade de leitura (vários apps abertos)
1. **Cartão da Uber em sobreposição** — lido mesmo com o inDrive na frente; o OCR cobre só a área do cartão (partes de cima e de baixo).
2. **App em primeiro plano** — ex.: oferta do inDrive aberta em tela inteira (com leitura do mapa).
3. Nada a ler (tela inicial do inDrive, só a bolha da Uber).

O cartão da Uber só é mostrado **completo** (valor + distância até o passageiro + distância da viagem). Se vier só a parte de cima, o leitor insiste a cada 0,5 s e, depois de 2 leituras, amplia o OCR até o fim da tela para pegar a parte de baixo — sem devolver a vez ao inDrive nesse meio-tempo. Os textos de todas as janelas da Uber (partes de cima e de baixo) são juntados numa leitura só.

Quando o cartão da Uber fecha, o inDrive recomeça a leitura do mapa do zero. Uma sobreposição grande da Uber que não seja oferta é ignorada após algumas leituras sem resultado.

## Lucro, nota, apps e voz
- **Lucro real líquido**: informe preço do combustível (R$/l), consumo (km/l) e, se quiser, outros
  custos por km. O card mostra `valor − km total × custo por km` ("Lucro" ou "Prejuízo"). A tela de
  configurações mostra o custo por km e quanto o mínimo de R$/km deixa de lucro por km.
- **Nota mínima do passageiro**: abaixo dela a corrida fica vermelha, mesmo com bom R$/km.
  Passageiro sem nota (novo) não é recusado. O app não toca em "Recusar": só avisa.
- **Apps lidos**: Uber e inDrive podem ser ligados/desligados; app desligado nem é lido.
- **Voz**: "Aceitar corrida. 8 reais e 50 centavos. inDrive" só nas corridas verdes, uma vez por
  oferta, depois de o card aparecer. Pode ser desligada.

## Card da corrida
De um lado ao outro da tela. **Faixa do topo na cor do app** (Uber preta com letras brancas,
inDrive verde-limão com letras pretas) e a nota do passageiro. Três quadrados:
**R$/km** (com km total e a soma), **Lucro** (com valor da corrida e gasto; "Prejuízo" se negativo)
e **Mín. verde** (menor valor da corrida que deixa o card verde: atinge o mínimo de R$/km **e** o lucro líquido mínimo — vale o maior dos dois; embaixo aparecem os dois mínimos). Fundo verde = boa, amarelo = lucro baixo, vermelho = abaixo.
Voz em velocidade 1,4×. Depois de cada corrida concluída, a voz fala quanto falta para a meta do dia (ou "Meta do dia batida! Passou …"), com o mesmo "Fica com você" da aba Corridas; liga/desliga em Configurações → Voz (0.2.58).
Card fechado (toque ou tempo) não reaparece enquanto a oferta continua na tela; se a oferta sair da tela
(2,5 s ou mais, ou outra oferta aparecer) e for reaberta, o card aparece de novo (0.2.57).

## Tela do app (tema preto e amarelo)
- Abas **Configurações** e **Simulador**. O simulador mostra o mesmo card da leitura real, recalculado a cada número digitado
  (corrida de exemplo, mínimo R$/km, nota mínima e custos), antes mesmo de salvar.
  Usa a mesma regra do leitor (`EvaluateRideUseCase`). Botão **Testar voz** fala a corrida simulada.
- **Checklist** de apps lidos e de "Falar corridas": verde marcado, vermelho desmarcado.

## Aba Corridas (histórico)
- Guardadas **só as corridas que ficaram com você**, seguindo as telas de cada app (calibrado com
  os relatórios de diagnóstico de 09/11) — nada é gravado pela cor do card nem pelo toque:

  | Etapa | Uber | inDrive |
  |---|---|---|
  | Pedido | cartão lido (guardado como "último pedido") | "Pedido de viagem" lido |
  | Aguardando | — | "Oferecendo sua tarifa R$ 13. Aguarde a resposta" |
  | **Confirmada → grava** | "Encontro com Fernanda" / "Destino de …" | "R$ 13 · Dinheiro" + "Estou aqui" / "Começar a corrida" / … |
  | **Concluída → ✅ realizada** | "Como foi a viagem?" / "Avaliar usuário" (tela ou toque) / "Quanto você recebeu em dinheiro?" / "Concluir pagamento" | "Avalie seu passageiro" |

  - A corrida gravada é o último pedido lido daquele app (Uber: até 1 min antes; inDrive: até 10 min), de **qualquer cor**.
    No inDrive o valor é o da tela da corrida — inclui contraproposta pelo valor pronto **ou pelo lápis** —
    e a taxa é descontada.
  - Ofertas que chegam durante uma corrida não são gravadas; telas repetidas da mesma corrida também não.
  - Os toques no cartão da Uber ("Tenho interesse", X) **não chegam ao app** (o cartão bloqueia a leitura):
    por isso a Uber é confirmada pela tela "Encontro com…".
  - inDrive: o toque num valor só refaz o card; **Pular/Fechar** recusa.
- **Registrar Corrida**: corrida que o leitor não gravou, ou particular. Escolha o app
  (**Particular, Uber ou inDrive**), valor, km até o passageiro (opcional), km da viagem e hora.
  No inDrive a taxa configurada é descontada (como no leitor); Uber e Particular sem desconto.
  Mostra o cálculo do card enquanto digita e entra já realizada.
- **Toque longo** na corrida abre o menu: **Corrigir valor** (km e gastos não mudam), **Corrigir km**
  (busca e viagem; gastos com os custos de agora) ou **Excluir corrida** (com confirmação). O botão
  "Corridas Selecionadas" saiu: só entram corridas confirmadas, já marcadas no fim.
- Na aba **Corridas**: filtro **Dia / Semana / Mês** com ◀ ▶. Cada corrida aparece no **mesmo card
  da oferta** (faixa do app com valor, "era R$" e hora; quadrados R$/km | Lucro | Mín. verde, na cor
  da corrida), com os valores e gastos guardados; o Mín. verde usa as regras de agora.
  **Toque no card** marca/desmarca "✅ Realizada" (não marcada fica mais apagada).
- Layout da aba: filtros Dia/Semana/Mês e a data ◀ ▶ ficam fixos; resumo, botão Registrar
  Corrida, "ⓘ Como as corridas entram" (toque abre/fecha a
  explicação) e os cards rolam juntos.
- **Check "Descontar a gasolina do deslocamento deste dia (34,6 km · R$ 20,76)"** (filtro Dia, só em dia com corrida
  realizada e controle de km ligado; padrão desmarcado). Desmarcado: Separar e Fica com você só com a gasolina das
  corridas e as deduções; a linha do deslocamento aparece "(não descontada)". Marcado: o deslocamento entra em linha
  separada e sai do lucro antes das deduções. Semana/Mês e relatório somam só os dias marcados.
- **Minutos no histórico** (desde a 0.2.45): cada corrida gravada guarda os minutos do card (≈ se estimados); o card
  do histórico mostra "R$ 0,77/min · 11 min" e o relatório traz as colunas Min e Lucro/min e o lucro por minuto do período.
- **Gasolina separada**: no Separar, "⛽ Gasolina das corridas (17,7 km)" e "🚗 Gasolina do deslocamento".
  Abaixo, **as corridas se pagaram?** — "✅ Corridas pagaram os próprios custos (R$ 16,18) e sobraram
  R$ 43,52" (ou "⚠️ … faltaram R$ x") e, com o controle de km ligado, "⛽ Gasolina do dia (52,3 km)
  R$ 31,63: ✅ coberta pelo recebido" (ou "⚠️ faltam R$ x de corrida para cobrir"); na Semana/Mês, "da
  semana"/"do mês". Serve para os dias de poucas corridas, mesmo sem bater a meta.
- Resumo das realizadas: corridas e km; número grande **"Fica com você"** (lucro já sem
  combustível, manutenção, deslocamento e deduções) e **"Separar"** (a soma desses descontos, item a item).
- Corridas com mais de **60 dias** são apagadas automaticamente.

## Meta diária e deduções do lucro
- **Configurações → Meta diária e deduções**: meta diária (R$) = quanto você quer que **fique com
  você** no dia, já sem combustível, manutenção e deduções (vazio = sem meta).
- **Deduções do lucro líquido (%)**: descrição + porcentagem (ex.: "Dízimo" 10%); **+ Adicionar
  dedução** cria outra linha, **✕** remove. Calculadas sobre o lucro líquido positivo
  (corridas − combustível − manutenção); a soma deve ficar abaixo de 100%.
- **Aba Corridas → Separar**: total a separar do recebido = combustível + manutenção + deduções,
  detalhado linha a linha (⛽ Combustível, 🔧 Manutenção, 📌 Dízimo (10%)…) e "Recebido R$ x · fica
  com você R$ y" (antes era "Separar p/ abastecer", que somava combustível e manutenção sem dizer).
- **Meta**: no filtro **Dia**,
  "Meta do dia R$ 150,00 · 55%", barra de progresso e "Falta R$ 67,07 no bolso = R$ 74,53 de lucro
  líquido" (o que falta ÷ (1 − soma das %), porque as deduções levam a parte delas). Batida:
  "🎉 Meta batida! Passou R$ x".

## Km rodados (sensor de veículo + GPS) e abastecimentos (tanque cheio)
- **Configurações → Km rodados e abastecimentos → "Contar km rodados automaticamente"** (liga/desliga).
  Pede localização, atividade física, notificações e, em seguida, localização **"Permitir o tempo todo"**.
- O **sensor "em veículo"** do Android (Activity Recognition, quase sem bateria) percebe quando você entra
  num carro e liga o GPS só durante o **trajeto** (notificação "trajeto em andamento" com "Encerrar trajeto").
  O trajeto fecha ao sair do veículo, no botão, ou após 10 min parado.
- Fim do trajeto: < 0,5 km é ignorado; **com corrida confirmada no trajeto → registrado sozinho**; senão,
  notificação **"🚗 Trajeto de 12,4 km · 07:42–08:05 — Registrar | Descartar"** (ex.: carro do trabalho).
  Sem resposta, fica em **"⏳ trajetos pendentes"** na aba Corridas (toque para decidir). Só os registrados
  somam nos km do dia (data do início do trajeto).
- GPS: descarta posição imprecisa (> 35 m), GPS parado (< 25 m), a pé (< 9 km/h) e saltos (> 200 km/h).
- **Começo estimado do trajeto**: o sensor leva 1–2 min para perceber o carro e o GPS mais alguns segundos
  para o 1º ponto confiável (~1 km perdido por saída). O app guarda onde o carro ficou estacionado (fim do
  trajeto anterior) e soma a distância até o 1º ponto do GPS × 1,3 (ruas não são linha reta); acima de 3 km
  não estima. Aparece na notificação: "Trajeto de 12,4 km (inclui 1,1 km do início estimado)". Descartar
  um trajeto (outro carro) devolve o estacionamento anterior.
- **Ajuste pelo painel**: entre os tanques cheios, painel ÷ km do GPS registrados (ex.: 412 ÷ 398 = +3,5%)
  corrige os km do GPS na aba Corridas ("rodou 51,8 km, painel +3,5%"). Só com GPS cobrindo ao menos
  metade do painel; limitado entre −20% e +30%.
- **Aba Corridas → Separar**: "🚗 Deslocamento 34,6 km (rodou 52,3 km) R$ 20,76" = (km registrados − km das
  corridas realizadas) × preço do litro ÷ km/L. **Sem km de GPS no período**, usa a **média do painel**:
  (km do painel entre os 2 últimos tanques cheios − km das corridas realizadas nesse intervalo) ÷ dias,
  "🚗 Deslocamento (média do painel 38 km/dia) R$ 22,80". Também sai do lucro antes das deduções.
- **+ Registrar abastecimento**: data (editável), km do painel, litros, valor e "Encheu o tanque"; toque
  edita/exclui. Do 2º tanque cheio: consumo real, preço médio do litro e painel × GPS no intervalo;
  **"Usar consumo e preço nos custos"** preenche os custos do carro.

## Pausar a leitura pelo app
- Faixa no topo do app: **"📖 Leitura de ofertas ligada · toque para pausar"** /
  **"⏸ Leitura pausada · toque para religar"** (ex.: conferir o histórico da Uber sem o leitor achar
  que são ofertas). Abrir o app não desfaz a pausa; só o mesmo toque religa.

## Relatório de corridas (.md) para análise
- Aba Corridas → **📄 Relatório** (ao lado de Registrar Corrida): **Esta semana**, **Este mês**, **Mês passado**
  ou **Escolher período…** (data inicial e final no calendário).
- Gera um Markdown e abre o Compartilhar do Android (ex.: anexar no app do Claude). Conteúdo:
  configurações usadas (regras, custos do carro, meta, deduções, controle de km), resumo do período
  (corridas, km, recebido, taxas, gasolina, manutenção, lucro, deslocamento, cada dedução, Separar, Fica
  com você, médias, R$/km médio, meta batida em x de y dias, cores), **por app**, **por dia**, **cada corrida**
  (valor, era, taxa, líquido, km de busca/viagem/total, R$/km, gasolina, manutenção, lucro, cor), corridas
  não realizadas, **abastecimentos** do período com consumo real, e como cada conta é feita.

## Diagnóstico para calibrar a leitura
- **Configurações → Diagnóstico da leitura** guarda as **200 leituras** mais recentes (telas e
  **toques** na Uber e no inDrive, inclusive toques sem texto, com classe, id e posição do botão).
- A navegação que só muda números ("50 m", "2,5 km") entra no máximo a cada 30 s, para que as 200
  leituras cubram uma corrida inteira.
- **Exportar relatório (.md)** gera um arquivo Markdown (versão, aparelho, regras e leituras em
  ordem) e abre o compartilhar do Android para anexar no chat.

## Cores do card
- 🟢 **Verde**: R$/km ≥ mínimo **e** lucro líquido ≥ lucro mínimo **e** lucro por minuto ≥ mínimo por minuto
  (voz "Aceitar corrida").
- 🟡 **Amarelo**: R$/km ≥ mínimo, mas lucro líquido **ou** lucro por minuto abaixo do mínimo (sem voz).
- 🔴 **Vermelho**: R$/km abaixo do mínimo ou nota do passageiro abaixo da mínima.
- Filtro vazio (ou sem custos do carro) não conta; sem nenhum, vale só o R$/km.
- Abas na ordem: **Corridas** (abre primeiro), **Configurações**, **Simulador**.

## Campos de número
- Todos os campos de valor têm **vírgula automática**: digite só os números (teclado numérico) e o campo
  formata — 2 casas para R$ e nota ("060" → "0,60", "640" → "6,40", "470" → "4,70"); 1 casa para km, km/L e
  porcentagem ("104" → "10,4", "100" → "10,0"). Tempo, minutos e km do painel ficam inteiros.
- Card: os quadrados crescem quando o texto precisa de mais linhas (antes cortavam a 3ª linha, ex. "R$ 0,60/min"
  do Mín. verde); os três ficam sempre da mesma altura.

## Lucro por minuto (R$/min)
- **Configurações → "Lucro mínimo por minuto (R$/min)"** (vazio = sem filtro). Sugestão: R$ 0,60/min
  (meta de R$ 70 no bolso com dízimo de 10% = R$ 77,78 de lucro; 3–4 h à noite com ~60% do tempo com
  passageiro → R$ 0,54 a R$ 0,72 por minuto de corrida).
- Minutos = busca + viagem lidos da tela (Uber: "5 min (1.8 km)" e "6 minutos (2.3 km)"; inDrive: bolha
  "8 min 3,1 km" quando o OCR junta). Trecho sem minutos na tela é estimado a 25 km/h (2,4 min/km) e o
  card mostra "≈".
- Card, quadrado **Lucro**, 1ª linha: "R$ 0,77/min · 11 min".
- **Mín. verde** (desde 0.2.57) usa só o R$/km e o lucro mínimos. A linha "R$/min" embaixo dele (quando o
  mínimo por minuto está configurado) mostra quanto a corrida daria por minuto se paga no Mín. verde —
  mesmo abaixo do mínimo configurado. A cor do card continua considerando o R$/min (amarelo se abaixo).
- Simulador: campo "Minutos totais (busca + viagem)" (vazio = estimado pelos km).

## Taxas das plataformas
- **Uber**: o valor do card **já é o ganho do motorista** (taxa da Uber descontada). Conferido em
  05/11: a soma dos cards do dia (R$ 86,18) bate com os ganhos da Uber na quinta (R$ 86,19).
- **inDrive**: o card mostra o valor que o passageiro paga; a taxa (padrão **10%**, ajustável em
  Configurações) sai depois. O app desconta essa taxa no R$/km, no lucro ("Líquido R$ x") e no
  histórico, e o **Mín. verde** do card passa a ser o valor que o passageiro precisa pagar já com a taxa.

## Trajetos do dia e conferência dos km (0.2.48–0.2.49)

- Filtro **Dia** → "🚗 Trajetos do dia: N · X km registrados · toque para ver": ✅ registrado / com corrida, ❌ descartado, ⏳ pendente. Tocar troca a decisão (os km do dia acompanham).
- Cada trajeto com corrida mostra os km das corridas no app; no fim, "📏 Corridas: x km no app × y km no GPS" (✅ bate até 5%).
- GPS: parado (semáforo, embarque) atualiza a hora da referência, para o trecho seguinte não parecer "a pé" e ser perdido.

## Destino da corrida e volta vazia (0.2.54)

- O card ganha uma linha com o destino lido da oferta (Uber: endereço depois da 2ª distância; inDrive: 2º endereço com parênteses): 📍 bairro, ⚠️ fora de Lages, ⚠️ destino longe, ⛔ bairro a evitar.
- Com o endereço localizado (Geocoder do Android, em segundo plano), "Volta vazia ≈ X km · R$ Y → lucro c/ volta R$ Z" (linha reta × 1,3 até a base). A cor do card não muda.
- Configurações → Destino da corrida: liga/desliga, base (localização atual; padrão centro de Lages), "longe" acima de X km e bairros a evitar.

## Análises (0.2.52–0.2.53)

- Botão "📊 Melhores horários, dias e Uber × inDrive" (últimos 7, 30 ou 60 dias): R$/km, lucro médio e lucro/hora em corrida por faixa de 3 h, por dia da semana e por app (com a taxa paga); ⭐ = melhor R$/km com pelo menos 3 corridas. O relatório .md tem as mesmas tabelas.
- **Seus mínimos × ofertas**: cada oferta lida é guardada só com números (hora, app, valor, km, R$/km, lucro, minutos) em `ofertas.jsonl`, separado do histórico e fora do backup, apagada após 60 dias (~30 KB/dia). Mostra a mediana do R$/km das ofertas, quantas atingem seus mínimos e se eles estão altos, equilibrados ou folgados para o município.

## Mín. verde: qual mínimo decidiu (0.2.59)

Embaixo do Mín. verde: "Pelo R$ 2,00/km" + o lucro que a corrida dá nesse valor (corridas longas) ou
"Pelo lucro R$ 6,00" + o R$/km que dá nesse valor (corridas curtas), e o R$/min (com o mínimo por minuto
configurado). No inDrive os valores são calculados sobre o Mín. verde arredondado mostrado.

## inDrive: busca e viagem (0.2.60)

O "~X km" do cartão é a distância ATÉ o passageiro (bolha azul, ponto A); a outra bolha (verde, ponto B)
é a viagem. Antes saíam trocadas no card (o total, o R$/km, o lucro e a cor não mudavam).

## Rota 77 com busca em metros e diagnóstico sem senha (0.2.81)

- 15/12 18:08:56: a chamada do Rota 77 por cima do inDrive foi lida, mas não virou card: a busca veio em
  metros ("- (513m)") e a corrida tinha parada ("1º destino", "Último destino - (6,35 km)"). O leitor só
  aceitava "(x km)". Agora aceita metros; a viagem é a distância até o último destino (21,66 ÷ 6,86 km =
  R$ 3,16/km, igual ao app).
- Campos de digitação (login, senha, busca) não são mais lidos pela acessibilidade, nem no toque.
- O diagnóstico troca e-mail por "[e-mail]" e a linha depois de "Senha" por "[oculto]", também no OCR e nos
  relatórios já gravados (limpos ao abrir).

## Corridas da Uber que não gravavam (0.2.80)

- 13/12: de 5 corridas da Uber só 1 gravou. Uma corrida ficou "em andamento" sem o fim ser visto; todas as
  ofertas seguintes contaram como "lidas durante a corrida" e cada "Encontro com…" virou empate (9 candidatas).
- Agora: a oferta lida no último minuto SEM corrida em andamento é a aceita, direto (caso normal); a fila só
  entra quando a oferta foi lida durante outra corrida.
- Tela "Procurando viagens" (Uber livre) libera a corrida presa, com aviso no diagnóstico.
- Cada empate é um grupo próprio em `corridas_a_escolher.json` (antes o novo apagava o anterior); a aba
  Corridas mostra o mais antigo e quantos faltam; as candidatas gravadas antes (sem grupo) continuam juntas.
  0.2.78 falhou num teste e não foi lançada.

## Rota 77 na sobreposição sem nome (0.2.77)

- Relatório de 06/12 20:04: a chamada do Rota 77 aparece na MESMA janela sem nome (y=101–2205) do cartão da Uber
  e a bolha do Rota 77 some da lista de janelas durante a chamada. Antes a janela era tratada só como cartão da
  Uber, ignorada depois de 4 leituras e a chamada nunca era lida.
- Agora: a sobreposição sem nome tenta o leitor da Uber e, se não for Uber, o do Rota 77; o leitor da Uber recusa
  telas com "Ver rota", "Embarque", "PromoX" ou número de OS; a decisão de ignorar vale só 12 s; o OCR da
  sobreposição em tela cheia começa em 25% da altura (o valor do Rota 77 fica a ~30%); a regra da janela sem nome
  do Rota 77 não exige mais a bolha. 0.2.76 falhou num teste e não foi lançada.

## Corrida aceita durante outra, Rota 77 sem nome e diagnóstico (0.2.75)

- Uber: ofertas lidas durante uma corrida em andamento ficam guardadas (até 8, por 30 min). No "Encontro com…"
  seguinte, as candidatas são essas e a lida no último minuto: uma só → grava; várias → a de busca igual à da
  tela ("1,5 km", até 0,5 km); se empatar, aba Corridas mostra "⏳ Qual destas você aceitou?" (lista com cor,
  valor, km, R$/km e hora; "Nenhuma delas" descarta). Terminou antes da escolha → a escolhida entra realizada.
  As candidatas ficam em `corridas_a_escolher.json`, fora do histórico.
- Rota 77: janela grande SEM nome de app enquanto a bolha do Rota 77 está na tela = chamada; lida por OCR na
  metade de baixo (ignorada após 4 leituras sem chamada). Janela do Rota 77 sem texto na acessibilidade também
  cai no OCR.
- Uber: telas de Histórico de ganhos / Detalhes da viagem não abrem card.
- Diagnóstico: "Você está online" ↔ "Procurando viagens" e o OCR do mapa não contam como tela nova; quando nada é
  lido e aparece janela grande sem nome ou de app de corrida, entra "janela na tela, nada lido" com as janelas.

## Rota 77 (0.2.74)

- Pacote `br.com.rota77.taxi.drivermachine`; liga/desliga em Configurações → Apps lidos (vem ligado). Card com faixa laranja.
- Chamada lida pela acessibilidade nas três telas (prints de 06/12): por cima de outro app (ex.: Waze), com o
  Rota 77 aberto e na aba Pendentes / Detalhes da corrida. Valor, "(2,58 km)" busca, "(2,86 km)" viagem, "6 min",
  nota, destino ("… - Coral, Lages") e o número da OS. O valor da chamada já é o ganho do motorista (o app mostra
  R$ 13,00 = R$ 2,39/km; o passageiro paga R$ 16,20): nada é descontado.
- Corrida gravada em "Vá até <passageiro>" / "Aguarde o passageiro" / "Vá até o destino" com a mesma OS da chamada
  (até 15 min, para aceitar pelos Pendentes); realizada em "Valor a ser cobrado" ou "Avalie o passageiro".
- Registrar Corrida e o simulador têm o Rota 77.

## Lucro mínimo por faixa de km (0.2.73)

- Configurações → "Lucro mínimo por faixa de km (busca + viagem)" (ligado por padrão): uma linha por faixa,
  "até [km] km · lucro R$ [valor] · ✕", "+ Adicionar faixa"; km vazio = acima da última. Desligado, vale o
  lucro mínimo único.
- Valores iniciais (relatório de 05/11 a 02/12, 82 corridas, custo R$ 0,91/km): até 4 km R$ 5,00; 4 a 7 km
  R$ 6,00; acima de 7 km R$ 7,50.
- A cor do card, o Mín. verde ("Pelo lucro R$ 5,00 (até 4 km)"), o simulador, o histórico, as correções de
  valor/km, "Seus mínimos × ofertas" e o relatório .md usam o lucro da faixa da corrida.

## inDrive: corrida seguinte não fica bloqueada (0.2.72)

- Se a avaliação de uma corrida do inDrive não for vista, ela ficava "em andamento" e a próxima não era gravada
  (22/11: R$ 34 · PIX; a avaliação dela marcou a anterior como realizada). Agora outra linha de valor na tela da
  corrida ("R$ 34 · PIX") ou uma contraproposta nova libera a anterior, que fica sem marcar (toque para marcar).

## Corrida certa e concluída na Uber (0.2.71)

- Uber: só vale a oferta lida no último minuto antes de "Encontro com…". Em 19/11 (20:23) a oferta aceita
  não foi lida e o app gravou uma recusada minutos antes (R$ 18,08, 13,1 km); agora não grava nada nesse caso.
- Corrida em dinheiro: a Uber termina em "Quanto você recebeu em dinheiro?" / "Concluir pagamento" e a avaliação
  chega só como toque ("Avaliar usuário"); os dois marcam a corrida como realizada (e a voz da meta fala).
- inDrive: a mesma contraproposta na tela só entra uma vez no relatório de diagnóstico.

## OCR sem o próprio card e remover bairro (0.2.68)

- O OCR ignora a área do card do Minha Corrida na captura (linhas com o centro dentro dele saem) e ainda
  filtra os textos do card ("toque para fechar", "Prejuízo/Lucro com a volta", "VOLTA", "Lucro R$" …).
- Uber: R$/km abaixo de R$ 0,40 ou, sem vírgula, acima de R$ 8 com valor curto ("R$ 79") descarta a leitura.
- Tela de bairros: "✕" em cada bairro remove na hora, sem perguntar.

## Destino lido certo e valor sem vírgula (0.2.66)

- "Outra cidade" só quando o texto é mesmo outro município: parecido com a cidade escolhida (até 2 letras,
  ex.: OCR "Laqes") conta como a mesma; com a lista do IBGE no celular, só um município dela; sem a lista,
  só texto limpo. Linhas que não são endereço (previsão do tempo "22° 16°", "sex.") são ignoradas.
- Endereço da Uber cortado ("Rua …, Triângulo,"): o último pedaço é o bairro e a cidade fica desconhecida.
  Nome de rua, número e lixo não viram bairro (nem entram como "bairro novo").
- Uber: valor sem vírgula conferido pelo R$/km — acima de R$ 8/km, o último dígito é lixo do OCR
  ("R$ 7059" → R$ 7,05); se ainda não fizer sentido, a leitura é ignorada.

## Bairros marcados e painel do card (0.2.64)

- Configurações → Destino e busca: estado (lista fixa) e município (API de localidades do IBGE, digita as
  primeiras letras; lista guardada no celular). Bairros da cidade pelo OpenStreetMap (Overpass, com o ponto
  central) + os lidos nas ofertas + adicionados à mão.
- Tela "Bairros de <cidade>": busca, filtros (Todos, Bom, Longe, Não vou, Sem marcação, Novos) e Bom | Longe |
  Não vou em cada bairro (tocar de novo desmarca). Sem marcação = neutro.
- Card: painel embaixo dos quadrados — DESTINO [BOM/LONGE/NÃO VOU/OUTRA CIDADE] bairro · BUSCA (destaque se
  longa) · VOLTA (só longe: km, custo e lucro com a volta).
- "Não vou": card vermelho. "Longe": o Mín. verde soma a volta vazia (destino → bairro Bom mais perto, linha
  reta × 1,3; sem nenhum Bom, até a base) e o quadrado mostra "+ volta R$ x". Outra cidade conta como longe.
- Bairro novo lido numa oferta entra como "novo": aviso nas Configurações e um ponto na aba até ser marcado.
- Saíram: "destino longe acima de X km", bairros a evitar digitados e o botão da base. Os bairros entram no backup.

## Voz da meta na Uber e conferência do abastecimento (0.2.63)

- Fim da corrida na Uber reconhecido também com lixo do OCR e frases completas ("Como foi a viagem com …?",
  "Avaliar passageiro", "Avalie o usuário"); antes só a linha exata, e a voz da meta não falava.
- A frase da meta entra na fila 2 s depois do fim (sem cortar outra fala); se um anúncio de oferta verde
  interromper, ela é repetida logo depois (até 60 s).
- Abastecimento: valor que parece o preço do litro (ex.: 12,8 L por R$ 6,38) pede confirmação e oferece o
  total (litros × valor).

## Busca longa (0.2.61)

Configurações → Destino e busca → "Avisar busca longa acima de (km)" (padrão 4,0; vazio desliga).
Acima do limite, o card mostra "⚠️ Busca longa: 6,9 km (viagem 2,6 km)" — só avisa, a cor não muda.

## Mín. verde no inDrive (0.2.50)

No inDrive o Mín. verde aparece arredondado para cima em reais (R$ 13,42 → R$ 14,00), base da contraproposta. A cor do card usa o valor exato.

## Backup (0.2.50)

- Configurações → Backup: "Salvar backup" (o Android pergunta onde: Google Drive → pasta Minha Corrida, ou o celular), "Enviar backup" (Gmail, WhatsApp…) e "Restaurar backup" (mostra o conteúdo, confirma, troca os dados e reinicia).
- Entram: configurações, metas, histórico, km, abastecimentos, manutenções, trajetos, checks do deslocamento, estacionamento e as fotos de comprovante. Não entram: leitura pausada, trajeto em andamento, diagnóstico e ofertas lidas.
- Também ligado o backup automático do Android (conta Google), com as mesmas regras.

## Comprovantes e manutenções (0.2.55)

- Abastecimento: botão "📷 Adicionar foto do comprovante" (câmera ou galeria; ver, trocar, remover). Foto reduzida (lado maior 1600 px, JPEG 75) em `comprovantes/<id>.jpg`.
- "🔧 Manutenções": data, o que foi feito, valor e foto da nota. Não muda o custo por km do card.
- O relatório .md mostra se cada abastecimento/manutenção tem comprovante.

## Encerrar
O botão **Encerrar** pausa a leitura (serviço ocioso, sem OCR nem leitor na tela) e fecha o app.
A acessibilidade continua ativada, porque o Android não deixa o app religá-la sozinho;
abrir o app retoma a leitura automaticamente.

## Limitações conhecidas (MVP)
- Na **lista** do inDrive não aparece a distância até o passageiro; o cálculo usa só o trajeto até você abrir a oferta.
- Se a Uber renderizar o cartão sem texto acessível em alguma versão, será preciso um modo OCR de reserva.
- Na lista do inDrive com várias ofertas, é lida a primeira.

## Adicionar outro app (ex.: 99)
1. Nova entrada em `Platform` com o pacote do app.
2. Nova classe `XxxOfferParser : RideOfferParser` + teste com os textos da tela.
3. Registrar em `AppContainer`.

## Atualização pelo próprio app
Ao abrir o Minha Corrida, ele consulta a release `ultima-versao` no GitHub. Havendo versão nova,
aparece **"Nova versão disponível"** com o botão **Atualizar**: o app baixa o APK e abre o
instalador do Android (o Android sempre pede um toque de confirmação em "Instalar").

Requisitos:
- Repositório **público** (o app consulta o GitHub sem login).
- Segredos **SIGNING_KEYSTORE_BASE64** (a chave de assinatura em base64) e
  **SIGNING_STORE_PASSWORD** em *Settings → Secrets and variables → Actions*. A chave nunca
  vai para o repositório; sem ela, cada APK sai com assinatura diferente e o Android recusa
  instalar por cima.

## Gerar o APK sem computador
A cada envio para `main`, o GitHub Actions roda os testes e publica o APK em
**Releases → ultima-versao → MinhaCorrida.apk**.
