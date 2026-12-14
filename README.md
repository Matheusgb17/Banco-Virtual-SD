# Banco Virtual SD

Sistema distribuído de Banco Virtual (e-banking) em Java com arquitetura em 3 camadas, comunicação via RPC (RMI) e middleware JGroups — incluindo replicação de estado, ordenação total (SEQUENCER), quorum, travas distribuídas sem deadlock e tolerância a falhas.

Trabalho da disciplina Sistemas Distribuídos I — IFMG Campus Formiga.

## Arquitetura

| Camada | Pacote | Responsabilidade | Nome no RMI Registry |
|---|---|---|---|
| Borda | `borda` | Cliente (CLI/GUI) e Gateway | `Banco` |
| Controle | `controle` | Regras de negócio, sessões, UIDs, travas e eleição de coordenador | `Controle` |
| Dados | `dados` | Contas e extratos replicados, quorum, ordenação total e persistência | `Dados` |

O cliente fala com o Gateway, o Gateway com o coordenador do Controle e o Controle com o coordenador dos Dados, sempre por RMI. Dentro de cada camada os nós se replicam por um canal JGroups próprio.

## Estrutura

```
src/common/      DTOs e interfaces RPC compartilhados entre as camadas
src/common/mock/ Camada de Dados simulada em memória, para testes isolados
src/common/rmi/  Servidor de nomes (RMI Registry) e utilitários de publicação
src/borda/       Gateway (serviço "Banco") e cliente CLI
src/controle/    Camada de Controle
config/          Pilhas de protocolos JGroups (XML)
lib/             Dependências (JGroups 5.3.24)
bin/             Classes compiladas e .jar executáveis
build_and_run.sh Compilação, implantação e teste ponta a ponta (UC12)
LEIAME.txt       Instruções POSIX para compilar, rodar e reproduzir os testes
```

## Situação

| Camada | Estado |
|---|---|
| Contratos (`common`) | Pronto |
| Controle | Pronto, com persistência em disco; validado com a camada de Dados real |
| Dados | Pronto: replicação com quórum, SEQUENCER, persistência com CRC32, transferência de estado e conciliação no religamento |
| Borda (cliente e Gateway) | UC01, UC06 e UC12 prontos; teste ponta a ponta e queda dos coordenadores validados com Controle e Dados reais (3 nós cada) |

## Relatório

O relatório técnico é escrito em conjunto no Google Docs:

https://docs.google.com/document/d/1x5z5l3oAunEEb-cLAgW6srTCjy6NYjogezKjJ_pRmVA/edit

Cada integrante preenche a seção da sua camada. Introdução, decisões de projeto e conclusão são fechadas em conjunto, depois que as três partes estiverem prontas.

## Requisitos

- JDK 11 ou superior
- Rede com multicast UDP habilitado entre os nós

## Script de automação (UC12)

```sh
./build_and_run.sh build      # compila e gera bin/*.jar
./build_and_run.sh infra      # registry + 3 Dados + 3 Controle + Gateway em segundo plano
./build_and_run.sh cliente    # abre um cliente
./build_and_run.sh teste      # teste ponta a ponta automático
./build_and_run.sh parar      # encerra os processos em segundo plano
```

Também aceita `registry`, `dados <nome>`, `controle <nome>`, `gateway` e `status`. Sem RMI Registry na porta, o script sobe um em segundo plano. Detalhes e testes de falha no `LEIAME.txt`.

## Compilação manual

```sh
mkdir -p bin
javac --release 11 -cp "lib/*" -d bin $(find src -name '*.java')
```

## Execução da camada de Controle

Primeiro o servidor de nomes, que hospeda o RMI Registry:

```sh
java -cp "bin:lib/*" common.rmi.ServidorNomes 1099
```

Enquanto a camada de Dados não está integrada, suba a versão simulada:

```sh
java -cp "bin:lib/*" common.mock.DadosMockServer localhost 1099
```

Em seguida, um terminal para cada nó de Controle:

```sh
java -cp "bin:lib/*" controle.ControleNode Controle-1 3 localhost 1099
java -cp "bin:lib/*" controle.ControleNode Controle-2 3 localhost 1099
java -cp "bin:lib/*" controle.ControleNode Controle-3 3 localhost 1099
```

Argumentos de `ControleNode`, todos opcionais:

| Posição | Significado | Padrão |
|---|---|---|
| 1 | Nome do nó | `Controle-<pid>` |
| 2 | Tamanho do cluster, usado no cálculo da maioria | `3` |
| 3 | Host do RMI Registry | `localhost` |
| 4 | Porta do RMI Registry | `1099` |
| 5 | Arquivo XML do JGroups | `config/jgroups-controle.xml` |

Um nó só atende requisições quando é o coordenador do grupo e enxerga a maioria do cluster. Com tamanho 3, o primeiro nó passa a atender quando o segundo entra.

Para testar em uma única máquina, acrescente `-Djava.net.preferIPv4Stack=true -Djgroups.bind_addr=127.0.0.1` ao comando `java`.

### Nós em máquinas diferentes

O RMI Registry padrão recusa registros vindos de outro host. Por isso o `ServidorNomes` roda na máquina do registro e faz o registro em nome dos nós remotos; `common.rmi.Publicador.publicar(...)` escolhe o caminho automaticamente. Nos demais nós basta informar o IP dessa máquina no lugar de `localhost`. Cada processo anuncia nos stubs o endereço da interface de rede que alcança o registro; para forçar outro, use `-Djava.rmi.server.hostname=<ip>`.

## Execução da Borda (Gateway e cliente)

Com o servidor de nomes, os Dados e o Controle no ar, suba o Gateway e quantos clientes quiser:

```sh
java -cp "bin:lib/*" borda.GatewayNode localhost 1099
java -cp "bin:lib/*" borda.ClienteCLI localhost 1099
```

Os dois aceitam `[hostRegistro] [portaRegistro]`, com padrão `localhost 1099`.

## Camada de Borda

- **Gateway (`Banco`):** calcula o SHA-256 da senha e encaminha abertura de conta, login, logout e transferência ao coordenador do Controle. Saldo e extrato são lidos dos Dados depois de `validarSessaoAtiva` no Controle; a pesquisa por nome devolve só UID e nome.
- **Lookup refeito:** em uma `RemoteException` o Gateway descarta o stub, refaz o lookup e repete (até 8 vezes, 1 s entre elas). A abertura de conta só é repetida quando a chamada com certeza não executou.
- **Transferência:** um UUID por pedido do cliente, reaproveitado em todas as repetições.
- **Cliente CLI:** menu inicial (criar conta, login, sair) e menu da conta (saldo, extrato, pesquisa, transferência, auditoria, logout), com o rodapé `[AUDITORIA] Montante Total Circulante no Banco`.
- **Reconexão:** se o Gateway cair, o cliente tenta 5 vezes, a cada 3 s, e confirma o novo stub com uma chamada antes de usá-lo. Consultas são repetidas sozinhas; abertura de conta e transferência não, para não executarem duas vezes.
- **Auditoria (UC06):** o rodapé é atualizado a cada resposta e por uma thread do cliente a cada 5 s. Em `obterMontanteTotal` o Gateway confere se o montante é igual a nº de contas × $1.000 (contando os UIDs sequenciais nos Dados); se a diferença persistir em 3 conferências, responde com `[DIVERGÊNCIA]` e o cliente mostra o alerta em vermelho.
- **Republicação:** o Gateway confere o Registry a cada 2 s e publica `Banco` de novo se ele tiver reiniciado.

## Camada de Controle

- **Abertura de conta:** UID sequencial replicado entre os nós, saldo inicial de $1.000,00 e bloqueio de nome duplicado.
- **Login e sessão:** tabela de sessões replicada; um novo login substitui a sessão anterior do mesmo UID.
- **Transferência:** as duas contas são travadas em ordem crescente de UID e liberadas na ordem inversa, o que elimina deadlock em transferências cruzadas. As travas valem para todo o cluster (`CENTRAL_LOCK2`).
- **Transferência exatamente uma vez:** cada transferência tem um identificador. O Controle replica a intenção antes de chamar os Dados e, se a resposta se perder ou o coordenador cair, confere o extrato da conta de origem antes de repetir.
- **Eleição:** o primeiro membro da visão do JGroups é o coordenador e publica o serviço `Controle` no RMI Registry. Quando ele cai, o próximo assume e refaz o registro.
- **Sincronização:** um nó que entra no grupo recebe sessões, contador de UIDs e transferências em andamento do coordenador.
- **Partição de rede:** só a partição com a maioria dos nós atende. Quando as partições se unem, os nós da minoria copiam o estado da maioria antes de voltar a concorrer à coordenação.
- **Persistência:** a cada 5 s, e ao encerrar, cada nó grava sessões, contador de UIDs e transferências em andamento em `dados_persistidos/controle_<nome>.dat` (escreve em `.tmp` e renomeia). Ao iniciar, carrega esse arquivo; se já houver grupo no ar, o estado recebido do coordenador prevalece.

## Camada de Dados

- **Religamento após queda total:** cada nó carrega o próprio disco e fica "aguardando conciliação". Quando a maioria está online, os nós trocam a versão do estado (`infoEstado`, via RPC do JGroups) e copiam o da maior versão; como toda escrita é confirmada por maioria, a maior versão de qualquer maioria contém tudo o que foi confirmado. Só depois disso o coordenador publica `Dados` e atende.
- **Nó que volta com o grupo em operação:** adota o estado do coordenador, mesmo que o seu tenha versão maior (escritas sem quórum não valem).

## Convenções entre as camadas

- A senha chega ao Controle já em SHA-256 (`common.util.Hash`); o cálculo é feito pelo Gateway.
- Um nó de Controle que não é coordenador responde com `RemoteException`. O Gateway deve refazer o lookup de `Controle` e repetir a chamada.
- O Gateway deve usar `processarTransferencia(idRequisicao, origem, destino, valor)`, gerando um id (UUID) por pedido do cliente e repetindo a chamada com o mesmo id após uma `RemoteException` ou uma resposta "Não foi possível confirmar a transferência".
- `persistirConta` registra a transação de abertura no extrato da conta nova.
- `obterExtrato` devolve as transações na ordem em que foram aplicadas, e cada `TRANSFERENCIA_ENVIADA` traz `uidDestino` e `valor`. O Controle depende disso para saber se uma transferência interrompida chegou a ser executada.
- `montanteTotalBanco` vale `-1` quando a camada de Dados está indisponível.
- Serviços são registrados com `common.rmi.Publicador.publicar(registro, nome, stub)`.
