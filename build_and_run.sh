#!/bin/sh
# Banco Virtual SD - compilacao, implantacao e testes (UC12).
# Uso: ./build_and_run.sh [build|registry|dados|controle|gateway|cliente|infra|teste|status|parar]
# Detalhes no LEIAME.txt.

# -e: para no primeiro erro; -u: erro ao usar variavel nao definida.
set -eu
# Roda sempre a partir da pasta do script (caminhos src/, bin/, config/ relativos).
cd "$(dirname "$0")"

# ---------------------------------------------------------------- configuracao
HOST="${HOST_REGISTRO:-localhost}"     # maquina do RMI Registry
PORTA="${PORTA_REGISTRO:-1099}"
TAMANHO="${TAMANHO_CLUSTER:-3}"        # nos por cluster (Controle e Dados)
LOGS="logs"

if [ -n "${JAVA_HOME:-}" ]; then
    JAVA="$JAVA_HOME/bin/java"; JAVAC="$JAVA_HOME/bin/javac"; JAR="$JAVA_HOME/bin/jar"
else
    JAVA="java"; JAVAC="javac"; JAR="jar"
fi

# Tudo na mesma maquina: JGroups usa a interface local (loopback).
if [ -z "${JAVA_OPTS:-}" ]; then
    JAVA_OPTS="-Djava.net.preferIPv4Stack=true"
    case "$HOST" in
        localhost|127.0.0.1) JAVA_OPTS="$JAVA_OPTS -Djgroups.bind_addr=127.0.0.1" ;;
    esac
fi

# ---------------------------------------------------------------- funcoes
uso() {
    cat <<EOF
Uso: ./build_and_run.sh <comando> [nome]

  build              compila src/ em bin/ e gera bin/*.jar
  registry           sobe o RMI Registry (ServidorNomes) neste terminal
  dados [nome]       sobe um no de Dados      (ex.: Dados-1)
  controle [nome]    sobe um no de Controle   (ex.: Controle-1)
  gateway            sobe o Gateway "Banco"
  cliente            abre o cliente CLI
  infra              sobe tudo em segundo plano: registry, $TAMANHO Dados,
                     $TAMANHO Controle e o Gateway (logs em $LOGS/)
  teste              teste ponta a ponta automatico (sobe a infra se preciso)
  status             mostra os processos em segundo plano
  parar              encerra os processos em segundo plano

Variaveis: HOST_REGISTRO=$HOST PORTA_REGISTRO=$PORTA TAMANHO_CLUSTER=$TAMANHO
EOF
}

compilar() {
    echo "[build] compilando fontes..."
    mkdir -p bin "$LOGS"
    # Lista de fontes num arquivo (@arquivo): evita linha de comando gigante.
    # --release 11: bytecode roda em qualquer JDK 11+ do laboratorio.
    find src -name '*.java' > "$LOGS/fontes.txt"
    "$JAVAC" -encoding UTF-8 --release 11 -cp "lib/*" -d bin @"$LOGS/fontes.txt"

    # Class-Path do manifesto e relativo a pasta do .jar (bin/).
    jgroups="$(cd lib && ls jgroups-*.jar | head -n 1)"
    echo "[build] gerando .jar..."
    "$JAR" cf bin/common.jar -C bin common
    gerar_jar controle controle.ControleNode "common.jar ../lib/$jgroups" controle
    gerar_jar dados    dados.DadosNode       "common.jar ../lib/$jgroups" dados
    gerar_jar gateway  borda.GatewayNode     "common.jar" borda
    gerar_jar cliente  borda.ClienteCLI      "common.jar" borda
    rm -f "$LOGS/fontes.txt" "$LOGS/manifesto.txt"
    echo "[build] ok: bin/common.jar controle.jar dados.jar gateway.jar cliente.jar"
}

# gerar_jar <nome> <classe principal> <class-path> <pacote>
# O manifesto diz qual main rodar e onde achar as dependencias, entao basta "java -jar".
gerar_jar() {
    printf 'Main-Class: %s\nClass-Path: %s\n' "$2" "$3" > "$LOGS/manifesto.txt"
    "$JAR" cfm "bin/$1.jar" "$LOGS/manifesto.txt" -C bin "$4"
}

garantir_build() {
    if [ ! -f bin/cliente.jar ]; then
        compilar
    fi
}

# registro_ok [nome...]: o Registry responde e tem os servicos pedidos?
# Feito em Java porque sh POSIX nao tem um jeito portavel de testar uma porta TCP.
registro_ok() {
    "$JAVA" -cp bin borda.VerificarRegistro "$HOST" "$PORTA" "$@" >/dev/null 2>&1
}

# UC12-FE01: sem Registry previo, sobe um em segundo plano.
garantir_registro() {
    if registro_ok; then
        return 0
    fi
    echo "[registry] nenhum RMI Registry em $HOST:$PORTA; subindo em segundo plano..."
    em_fundo registry -cp bin/common.jar common.rmi.ServidorNomes "$PORTA"
    aguardar 15 || { echo "[registry] falhou; veja $LOGS/registry.log"; exit 1; }
}

# aguardar <segundos> [nome...]
aguardar() {
    limite="$1"; shift
    i=0
    while [ "$i" -lt "$limite" ]; do
        if registro_ok "$@"; then
            return 0
        fi
        sleep 1
        i=$((i + 1))
    done
    return 1
}

# em_fundo <nome> <argumentos do java...>: log em logs/<nome>.log, pid em logs/<nome>.pid
em_fundo() {
    nome="$1"; shift
    mkdir -p "$LOGS"
    # nohup: o processo sobrevive ao fechar o terminal; &: roda em segundo plano.
    # $JAVA_OPTS sem aspas de proposito: tem varias opcoes separadas por espaco.
    # shellcheck disable=SC2086
    nohup "$JAVA" $JAVA_OPTS "$@" > "$LOGS/$nome.log" 2>&1 &
    echo $! > "$LOGS/$nome.pid"   # $! = PID do ultimo processo em fundo (usado no kill -9)
    echo "[infra] $nome iniciado (pid $!, log $LOGS/$nome.log)"
}

infra() {
    garantir_build
    garantir_registro
    i=1
    while [ "$i" -le "$TAMANHO" ]; do
        em_fundo "Dados-$i" -jar bin/dados.jar "Dados-$i" "$TAMANHO" "$HOST" "$PORTA" config/jgroups-dados.xml
        i=$((i + 1))
    done
    i=1
    while [ "$i" -le "$TAMANHO" ]; do
        em_fundo "Controle-$i" -jar bin/controle.jar "Controle-$i" "$TAMANHO" "$HOST" "$PORTA" config/jgroups-controle.xml
        i=$((i + 1))
    done
    em_fundo Gateway -jar bin/gateway.jar "$HOST" "$PORTA"
    echo "[infra] aguardando Dados, Controle e Banco no Registry..."
    if aguardar 90 Dados Controle Banco; then
        echo "[infra] pronto. Abra clientes com: ./build_and_run.sh cliente"
    else
        echo "[infra] servicos nao publicados em 90 s; veja os logs em $LOGS/"
        exit 1
    fi
}

status() {
    for arquivo in "$LOGS"/*.pid; do
        [ -f "$arquivo" ] || continue
        pid="$(cat "$arquivo")"
        if kill -0 "$pid" 2>/dev/null; then estado="rodando"; else estado="parado"; fi
        echo "$(basename "$arquivo" .pid): pid $pid ($estado)"
    done
}

parar() {
    for arquivo in "$LOGS"/*.pid; do
        [ -f "$arquivo" ] || continue
        kill "$(cat "$arquivo")" 2>/dev/null || true
        rm -f "$arquivo"
    done
    echo "[parar] processos em segundo plano encerrados"
}

# ---------------------------------------------------------------- teste ponta a ponta (UC12-c)
FALHAS=0
conferir() { # conferir <descricao> <padrao> <arquivo>
    if grep -q -- "$2" "$3"; then
        echo "  [PASSOU] $1"
    else
        echo "  [FALHOU] $1 (esperado: $2)"
        FALHAS=$((FALHAS + 1))
    fi
}

cliente_roteiro() { # cliente_roteiro <arquivo de saida>: entrada vem do stdin
    "$JAVA" -jar bin/cliente.jar "$HOST" "$PORTA" > "$1" 2>&1
}

teste() {
    garantir_build
    if ! registro_ok Dados Controle Banco; then
        infra
    fi
    mkdir -p "$LOGS"
    marca="$(date +%s)"
    nome_a="Teste Origem $marca"
    nome_b="Teste Destino $marca"

    echo "[teste] 1. abertura de duas contas (deposito inicial automatico de \$1000.00)"
    # O printf simula o usuario digitando: cada \n e um Enter no menu do cliente.
    # Aqui: 1 (criar) / nome / senha, 1 / nome / senha, 0 (sair).
    printf '1\n%s\nsenhaA\n1\n%s\nsenhaB\n0\n' "$nome_a" "$nome_b" | cliente_roteiro "$LOGS/teste1.txt"
    # UID gerado: linha "Guarde seu UID para fazer login: 1001" -> pega o que vem depois do ":".
    uid_a="$(grep 'Guarde seu UID' "$LOGS/teste1.txt" | sed -n '1s/.*: *//p' | tr -d '\r')"
    uid_b="$(grep 'Guarde seu UID' "$LOGS/teste1.txt" | sed -n '2s/.*: *//p' | tr -d '\r')"
    if [ -z "$uid_a" ] || [ -z "$uid_b" ]; then
        echo "  [FALHOU] contas nao criadas; veja $LOGS/teste1.txt"
        exit 1
    fi
    echo "  [PASSOU] contas $uid_a e $uid_b criadas"

    echo "[teste] 2. login, transferencia de \$150.50, saldo, extrato e auditoria"
    printf '2\n%s\nsenhaA\n4\n%s\n150,50\ns\n1\n2\n5\n0\n0\n' "$uid_a" "$uid_b" | cliente_roteiro "$LOGS/teste2.txt"
    conferir "saldo da origem = \$849.50" 'Saldo atual: \$849.50' "$LOGS/teste2.txt"
    conferir "extrato da origem mostra a transferencia" "para $uid_b" "$LOGS/teste2.txt"
    conferir "rodape de auditoria presente" 'Montante Total Circulante no Banco: \$[0-9]*000\.00' "$LOGS/teste2.txt"
    if grep -q 'ALERTA\|DIVERG' "$LOGS/teste2.txt"; then
        echo "  [FALHOU] auditoria apontou divergencia"; FALHAS=$((FALHAS + 1))
    else
        echo "  [PASSOU] montante = contas x \$1000.00 (sem divergencia)"
    fi

    echo "[teste] 3. saldo do destino"
    printf '2\n%s\nsenhaB\n1\n2\n0\n0\n' "$uid_b" | cliente_roteiro "$LOGS/teste3.txt"
    conferir "saldo do destino = \$1150.50" 'Saldo atual: \$1150.50' "$LOGS/teste3.txt"
    conferir "extrato do destino mostra o recebimento" "de $uid_a" "$LOGS/teste3.txt"

    echo "[teste] 4. senha errada e saldo insuficiente sao recusados"
    printf '2\n%s\nerrada\n2\n%s\nsenhaA\n4\n%s\n99999\ns\n0\n0\n' "$uid_a" "$uid_a" "$uid_b" | cliente_roteiro "$LOGS/teste4.txt"
    conferir "login com senha errada recusado" 'FALHA' "$LOGS/teste4.txt"
    if grep -q 'Saldo atual\|\[OK\] Transfer' "$LOGS/teste4.txt"; then
        echo "  [FALHOU] transferencia sem saldo foi aceita"; FALHAS=$((FALHAS + 1))
    else
        echo "  [PASSOU] transferencia sem saldo recusada"
    fi

    echo "[teste] saidas completas em $LOGS/teste1.txt ... teste4.txt"
    if [ "$FALHAS" -eq 0 ]; then
        echo "[teste] RESULTADO: todos os testes passaram"
    else
        echo "[teste] RESULTADO: $FALHAS falha(s)"
        exit 1
    fi
}

# ---------------------------------------------------------------- comandos
# exec: o java substitui o shell, entao Ctrl+C e kill atingem o java direto.
comando="${1:-}"
nome="${2:-}"
case "$comando" in
    build)    compilar ;;
    registry) garantir_build
              exec "$JAVA" $JAVA_OPTS -cp bin/common.jar common.rmi.ServidorNomes "$PORTA" ;;
    dados)    garantir_build; garantir_registro
              exec "$JAVA" $JAVA_OPTS -jar bin/dados.jar "${nome:-Dados-$$}" "$TAMANHO" "$HOST" "$PORTA" config/jgroups-dados.xml ;;
    controle) garantir_build; garantir_registro
              exec "$JAVA" $JAVA_OPTS -jar bin/controle.jar "${nome:-Controle-$$}" "$TAMANHO" "$HOST" "$PORTA" config/jgroups-controle.xml ;;
    gateway)  garantir_build; garantir_registro
              exec "$JAVA" $JAVA_OPTS -jar bin/gateway.jar "$HOST" "$PORTA" ;;
    cliente)  garantir_build
              exec "$JAVA" -jar bin/cliente.jar "$HOST" "$PORTA" ;;
    infra)    infra ;;
    teste)    teste ;;
    status)   status ;;
    parar)    parar ;;
    *)        uso ;;
esac
