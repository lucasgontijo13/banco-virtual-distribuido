# Banco Virtual distribuído

Trabalho de Sistemas Distribuídos I do Grupo B — Lucas Gontijo Rodrigues, Kauan Eduardo da Silveira e Rafael André de Sousa.

O banco permite abrir contas, consultar saldo e extrato e transferir dinheiro entre clientes. Cada conta começa com 1.000,00. Três servidores Java mantêm réplicas do banco usando JGroups. O cliente é um quarto processo, com um menu de terminal, e chama o banco por Java RMI. Com dois dos três servidores sincronizados, o banco pode continuar atendendo após a queda de um deles.

## Preparar o projeto

É preciso **Java 17 ou superior** em todos os computadores, inclusive no cliente. A versão compilada (`banco.jar`) e o JGroups (`lib/jgroups.jar`) acompanham o projeto. Se estiver usando o ZIP da entrega, extraia-o e abra um terminal na pasta que contém `banco.jar`. Para obter o projeto pelo Git:

```sh
git clone https://github.com/lucasgontijo13/banco-virtual-distribuido.git
cd banco-virtual-distribuido
java -version
```

## Rodar nas quatro máquinas da faculdade

Em cada um dos três PCs servidores, execute `ipconfig` no PowerShell e anote o **Endereço IPv4** do adaptador conectado à rede da faculdade. Mantenha a mesma ordem de endereços nos quatro PCs.

| Computador | Programa | Como entra na lista |
| --- | --- | --- |
| PC 1 | Servidor 1 | Primeiro IPv4 |
| PC 2 | Servidor 2 | Segundo IPv4 |
| PC 3 | Servidor 3 | Terceiro IPv4 |
| PC 4 | Cliente | Usa a lista dos três servidores |

**Em cada PC**, abra o PowerShell na pasta do projeto e defina a variável abaixo. Troque os três IPs de exemplo pelos endereços reais. O IP do PC 4 fica fora dessa lista.

```powershell
$servidores = "192.168.1.11,192.168.1.12,192.168.1.13"
```

Execute **apenas o comando correspondente** em cada computador. Inicie primeiro o PC 1 e aguarde aparecer `Controle composição` antes de ligar os outros dois servidores. Deixe os terminais abertos.

```powershell
# PC 1
java -cp "banco.jar;lib/jgroups.jar" banco.Servidor 1 $servidores

# PC 2
java -cp "banco.jar;lib/jgroups.jar" banco.Servidor 2 $servidores

# PC 3
java -cp "banco.jar;lib/jgroups.jar" banco.Servidor 3 $servidores

# PC 4
java -cp "banco.jar;lib/jgroups.jar" banco.Cliente $servidores
```

**Como conferir:** nos servidores, procure a lista de três membros tanto em `Dados composição` quanto em `Controle composição`. O primeiro nome da lista final é o coordenador daquele canal. No PC 4 aparece o menu do banco.

## Rodar tudo no próprio PC

**Windows PowerShell.** Abra quatro terminais na pasta do projeto. Em **cada** um, defina a lista local:

```powershell
$servidores = "127.0.0.1,127.0.0.1,127.0.0.1"
```

Use os mesmos quatro comandos Java da seção anterior, um por terminal. Aqui os endereços são iguais porque os três servidores rodam no seu computador, cada um em portas diferentes.

**Linux ou Git Bash.** O script já usa os endereços locais por padrão. Abra quatro terminais e execute uma linha em cada:

```sh
sh banco.sh servidor 1
sh banco.sh servidor 2
sh banco.sh servidor 3
sh banco.sh cliente
```

## Linux nas quatro máquinas da faculdade

Nos PCs 1, 2 e 3, rode `ip -br -4 addr` e anote o endereço `172.22.70.X` da interface da faculdade, sem o sufixo de rede (por exemplo, `/24`). Nos comandos abaixo, **11, 12 e 13 são exemplos**. Substitua-os pelos últimos números dos IPs reais dos PCs 1, 2 e 3, nessa ordem. Repita a mesma lista nas quatro máquinas. O PC 4 usa esses endereços para encontrar os servidores.

Na pasta que contém `banco.sh`, execute **somente a linha do seu PC**. A atribuição `HOSTS="..."` já passa a lista ao script na mesma linha.

```bash
# PC 1 — servidor 1
HOSTS="172.22.70.11,172.22.70.12,172.22.70.13" sh banco.sh servidor 1

# PC 2 — servidor 2
HOSTS="172.22.70.11,172.22.70.12,172.22.70.13" sh banco.sh servidor 2

# PC 3 — servidor 3
HOSTS="172.22.70.11,172.22.70.12,172.22.70.13" sh banco.sh servidor 3

# PC 4 — cliente
HOSTS="172.22.70.11,172.22.70.12,172.22.70.13" sh banco.sh cliente
```

## Experimentar uma transferência e a queda de um servidor

1. Comece com um banco vazio. No cliente, escolha `1` duas vezes para abrir as contas Ana e Bia. Guarde os IDs exibidos e as senhas escolhidas.
2. Escolha `2` e entre com o **ID da conta** de Ana e a senha. Escolha `4`, informe o **nome** Bia e o valor `125,50`.
3. Consulte o saldo com `3` e o extrato com `5`. Ana deve ter `874.50`. Em outro cliente, entre como Bia e confira `1125.50`. Os extratos devem mostrar o mesmo ID de transferência e a auditoria deve indicar `2 conta(s) | total 2000.00`.
4. Encerre o coordenador com `Ctrl+C` no terminal do servidor. Mantenha o cliente aberto. Após os dois servidores restantes formarem a nova composição, transfira mais `10,00` de Ana para Bia. O saldo de Ana passa a `864.50`.
5. Religue o servidor encerrado com o mesmo número e diretório de estado. Observe no terminal a sincronização das operações perdidas.

Cada servidor grava seu estado em `estado/no1/`, `estado/no2/` ou `estado/no3/`, por padrão. Para testar a persistência, anote o saldo, encerre os processos e reinicie-os a partir da mesma pasta. O banco aguarda pelo menos dois servidores para comparar os históricos antes de liberar as consultas. Entre novamente na conta existente para conferir o saldo e o extrato.

## Como o projeto está organizado

Na transferência, o caminho é **cliente → gateway → Controle → Dados**. O gateway recebe a chamada remota. Controle usa a sessão para identificar a conta de origem. Dados valida o saldo e registra débito e crédito como uma única operação. Cada servidor hospeda um gateway e uma réplica de cada camada. As réplicas de Controle conversam em um canal JGroups e as de Dados em outro.

| Arquivo | Responsabilidade |
| --- | --- |
| [Cliente.java](src/banco/Cliente.java) | Exibe o menu, guarda a sessão e transforma as entradas do usuário em pedidos. |
| [Api.java](src/banco/Api.java) | Define a interface remota e os campos de um pedido e de sua resposta. |
| [Rede.java](src/banco/Rede.java) | Usa os três endereços configurados para localizar os serviços pelos nomes nos registros RMI. |
| [Servidor.java](src/banco/Servidor.java) | Inicia o nó, publica os serviços e encaminha os pedidos entre gateway, Controle e Dados. |
| [Estado.java](src/banco/Estado.java) | Implementa as regras de cadastro, autenticação, saldo e transferência. Mantém valores em centavos e gera os lançamentos dos extratos. |
| [Replica.java](src/banco/Replica.java) | Coordena escritas, reserva as contas envolvidas, coleta confirmações, grava o diário em disco e sincroniza membros que retornam. |
| [config/banco.xml](config/banco.xml) | Configura a descoberta dos membros, a detecção de falhas e a entrega ordenada das mensagens pelo JGroups. |
| [banco.sh](banco.sh) e [compilar.sh](compilar.sh) | Iniciam cliente ou servidor e recompilam o projeto, respectivamente. |
| [testes/integracao.py](testes/integracao.py) e [testes/Verifica.java](testes/Verifica.java) | O Python inicia e encerra os processos. O Java executa operações e compara os resultados com o esperado. |
| [Relatorio.pdf](Relatorio.pdf) | Apresenta a arquitetura, as escolhas de protocolos e os resultados do teste de integração. |

## Recompilar e executar os testes

Para recompilar após editar um arquivo Java, encerre os processos do banco. Com **JDK 17+** e um terminal Linux ou Git Bash, execute:

```sh
sh compilar.sh
```

O script compila os fontes em `build/classes/` e recria `banco.jar`. Para o teste automático também é necessário Python 3.8 ou superior. Deixe livres as portas dos servidores manuais. O teste cria seu próprio banco temporário e verifica, entre outros cenários, transferências concorrentes, queda do coordenador e reinício com uma réplica desatualizada.

```powershell
# Windows com o iniciador Python
py -3 testes/integracao.py
```

```sh
# Linux
python3 testes/integracao.py
```

## Se os PCs não se encontrarem

Confira se os quatro terminais usam a mesma lista de IPv4 e se o número de cada servidor corresponde à posição do próprio IP. Se abriu outro PowerShell, defina `$servidores` novamente. Com o PC 1 ligado, teste de outro computador a porta do canal de Dados, substituindo o IP abaixo pelo real:

```powershell
Test-NetConnection 192.168.1.11 -Port 7801
```

`TcpTestSucceeded : True` confirma o acesso a essa porta. O projeto usa TCP **1191–1193** para os registros RMI, **1291–1293** para chamadas remotas, **7801–7803** para Dados e **7901–7903** para Controle. Se os IPs estiverem corretos e a conexão falhar, verifique com o responsável pelo laboratório se a rede permite comunicação nessas portas.
