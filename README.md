# Banco Virtual distribuído

Trabalho de Sistemas Distribuídos I do Grupo B — Lucas Gontijo Rodrigues, Kauan Eduardo da Silveira e Rafael André de Sousa.

O banco permite abrir contas, consultar saldo e extrato, buscar clientes pelo nome e transferir dinheiro entre contas. Cada conta começa com 1.000,00. O sistema tem duas camadas, **Controle** (sessões e gateway) e **Dados** (contas e extratos), cada uma com seu próprio canal JGroups e seus próprios processos. Não há número máximo de servidores: cada camada exige apenas a **maioria** das réplicas que já conhece (no mínimo duas online). O cliente acessa o gateway via Java RMI. Nenhum IP é digitado: os servidores e o cliente se encontram sozinhos por multicast na LAN.

## Preparar o projeto

É preciso **Java 17 ou superior** em todos os computadores, inclusive no cliente. A versão compilada (`banco.jar`) e o JGroups (`lib/jgroups.jar`) acompanham o projeto. Se estiver usando o ZIP da entrega, extraia-o e abra um terminal na pasta que contém `banco.jar`. Para obter o projeto pelo Git:

```sh
git clone --branch lucas/continuacao-banco-virtual https://github.com/lucasgontijo13/banco-virtual-distribuido.git
cd banco-virtual-distribuido
java -version
```

## Linux nas quatro máquinas da faculdade

Use a mesma versão nos quatro PCs, conectados à mesma LAN. Em cada PC servidor, abra **dois terminais** na pasta do projeto:

| Máquina | Terminal 1 | Terminal 2 |
| --- | --- | --- |
| PC 1 | `sh controle.sh 1` | `sh dados.sh 1` |
| PC 2 | `sh controle.sh 2` | `sh dados.sh 2` |
| PC 3 | `sh controle.sh 3` | `sh dados.sh 3` |
| PC 4 | `sh cliente.sh` | |

O número (1, 2, 3...) identifica a réplica e sua pasta de estado (`estado/noN`). As portas não dependem dele: cada processo pega a próxima porta livre. Cada número deve ser usado por um único processo de cada camada. Controle e Dados são processos independentes: dá para iniciar só um deles, e o banco espera a outra camada ficar pronta. Um banco novo só é criado com a réplica 1 presente; réplicas sem histórico e sem a réplica 1 ficam aguardando, para não abrir um banco vazio no lugar do existente.

Para a demonstração com o nó 1 como primeiro coordenador, aguarde as primeiras linhas de composição no PC 1 antes de iniciar os PCs 2 e 3. Quando os terminais mostrarem `Dados pronta` e `Controle pronta`, abra o cliente no PC 4 e faça uma operação.

### Adicionar mais servidores

Basta iniciar um novo número, em qualquer PC: `sh controle.sh 4` e `sh dados.sh 4`. A réplica nova recebe todo o histórico da camada e depois entra na lista de réplicas conhecidas. O coordenador mostra a situação, por exemplo `Dados pronta: 4 online de 4 conhecidas [1, 2, 3, 4], maioria 3`. A partir daí a camada só opera com 3 das 4 réplicas online. Não há número máximo: qualquer número a partir de 1 serve, por exemplo `sh dados.sh 150`.

### Como os servidores e o cliente se encontram

- Os membros de cada canal JGroups (`BancoVirtual-B-Controle` e `BancoVirtual-B-Dados`) se descobrem pelo protocolo **MPING** (multicast).
- O cliente não entra nos canais. Ele envia uma pergunta por **multicast UDP** na LAN, e cada servidor responde com seu nome, seu IP e a porta do seu registro RMI. Com isso, o cliente procura o serviço **Banco** nos registros RMI dos servidores de Controle. Da mesma forma, o gateway encontra o coordenador de **Controle**, e o Controle encontra o coordenador de **Dados**.
- Só o coordenador de cada canal mantém o nome da camada publicado no seu registro RMI. Quando o coordenador cai, o próximo membro da visão assume e publica o nome.

### Windows ou ensaio em um único computador

Com Git Bash, use os mesmos scripts da tabela. No PowerShell, execute diretamente o Java, por exemplo:

```powershell
java "-Djava.net.preferIPv4Stack=true" -cp "banco.jar;lib/jgroups.jar" banco.Servidor controle 1
java "-Djava.net.preferIPv4Stack=true" -cp "banco.jar;lib/jgroups.jar" banco.Servidor dados 1
java "-Djava.net.preferIPv4Stack=true" -cp "banco.jar;lib/jgroups.jar" banco.Cliente
```

Nos demais terminais use os números 2, 3 e assim por diante. Para um ensaio local, abra sete terminais no mesmo computador: Controle 1–3, Dados 1–3 e o cliente.

## Experimentar uma transferência e a queda de um servidor

1. Comece com um banco vazio (pasta `estado/` vazia). No cliente, escolha `1` duas vezes para abrir as contas Ana e Bia. Guarde as senhas escolhidas.
2. Escolha `2` e entre com o **nome** Ana e a senha. Escolha `4`, informe o **nome** Bia e o valor `125,50`.
3. Consulte o saldo com `3` e o extrato com `5`. Ana deve ter `874.50`. Em outro cliente, entre como Bia e confira `1125.50`. Os extratos devem mostrar o mesmo ID de transferência e a auditoria deve indicar `2 conta(s) | total 2000.00`.
4. Com o nó 1 como coordenador, pressione `Ctrl+C` somente no terminal de Dados-1. Confira nos terminais restantes que Dados passa a `[Dados-2, Dados-3]` e Controle continua com os três membros. Mantenha a sessão aberta e transfira mais `10,00` de Ana para Bia. O saldo de Ana passa a `864.50`.
5. Religue o servidor encerrado com o mesmo número. Observe no terminal a sincronização das operações perdidas (`Dados sincronizou 1 operação(ões) desde ...`).
6. Encerre duas das três réplicas de Dados: as operações passam a responder que o serviço está indisponível, porque não há maioria. Religue uma delas e o banco volta a operar.

Cada servidor grava seu estado em `estado/noN/`. Para testar a persistência, anote o saldo, encerre todos os processos e reinicie-os a partir da mesma pasta. O banco aguarda a maioria das réplicas conhecidas, compara os históricos e copia o mais atualizado antes de liberar as operações.

## Como o projeto está organizado

Na transferência, o caminho é **cliente → gateway → Controle → Dados**. Cada processo de Controle hospeda um gateway e uma réplica das sessões. Cada processo de Dados guarda e replica contas e extratos. Em cada canal, o coordenador da visão JGroups é o **primário**: cada escrita tem duas fases. Primeiro todas as réplicas da visão **gravam** a operação no diário em disco, sem mexer no saldo; só depois que todas confirmaram o primário manda **aplicar**, e então responde ao cliente. Em transferências, o primário trava as duas contas em todas as réplicas, sempre em ordem de ID, antes de conferir o saldo. O modo `sh banco.sh servidor N` também existe e inicia as duas camadas em uma JVM; use um único modo por número.

| Arquivo | Responsabilidade |
| --- | --- |
| [Cliente.java](src/banco/Cliente.java) | Exibe o menu, guarda a sessão e transforma as entradas do usuário em pedidos. |
| [Api.java](src/banco/Api.java) | Define a interface remota e os campos de um pedido e de sua resposta. |
| [Rede.java](src/banco/Rede.java) | Cria os canais JGroups, responde e faz as perguntas de descoberta por multicast e localiza os serviços nos registros RMI. |
| [Servidor.java](src/banco/Servidor.java) | Inicia o nó, publica os serviços e encaminha os pedidos entre gateway, Controle e Dados. |
| [Estado.java](src/banco/Estado.java) | Implementa as regras de cadastro, autenticação, saldo e transferência. Mantém valores em centavos e gera os lançamentos dos extratos. |
| [Replica.java](src/banco/Replica.java) | Replicação primário-backup: ordena e replica as escritas, trava as contas, grava o diário em disco, exige maioria e sincroniza réplicas novas ou que retornam. |
| [config/banco.xml](config/banco.xml) | Pilha JGroups: transporte, descoberta, detecção de falhas e entrega confiável e ordenada. |
| [banco.sh](banco.sh) e [compilar.sh](compilar.sh) | Iniciam cliente ou servidor e recompilam o projeto, respectivamente. |
| [testes/integracao.py](testes/integracao.py) e [testes/Verifica.java](testes/Verifica.java) | O Python inicia e encerra os processos. O Java executa operações e compara os resultados com o esperado. |
| [Relatorio.pdf](Relatorio.pdf) | Apresenta a arquitetura, as escolhas de protocolos e os resultados dos testes. |

## Recompilar e executar os testes

Para recompilar após editar um arquivo Java, encerre os processos do banco. Com **JDK 17+** e um terminal Linux ou Git Bash, execute:

```sh
sh compilar.sh
```

O script compila os fontes em `build/classes/` e recria `banco.jar`. Para o teste automático também é necessário Python 3.8 ou superior. Pare os servidores da demonstração antes. O teste cria seu próprio banco temporário, sobe seis servidores locais e verifica, entre outros cenários, transferências concorrentes, queda do coordenador, bloqueio sem maioria e reinício com uma réplica desatualizada.

```powershell
# Windows com o iniciador Python
py -3 testes/integracao.py
```

```sh
# Linux
python3 testes/integracao.py
```

### Transferências simultâneas para o mesmo destinatário

Execute `python3 testes/integracao.py --concorrencia` no Linux ou `py -3 testes/integracao.py --concorrencia` no Windows. Esse cenário abre um banco temporário com três contas de 1.000,00. Em cada uma de 100 rodadas, dois clientes partem juntos: B envia 1,00 para A e C envia 1,00 para A. O teste compara cada ID confirmado com o débito na origem e o crédito no destino. Para passar, A deve terminar com 1.200,00, B e C com 900,00 cada e a auditoria com 3.000,00.

## Se os PCs não se encontrarem

A descoberta depende de **multicast IPv4** na LAN: os PCs precisam estar na mesma rede e o switch e o firewall precisam deixar passar o grupo **239.192.71.43**. Libere entre os PCs as portas abaixo. Cada processo pega a primeira porta livre de cada faixa, então o primeiro processo de um PC usa o início da faixa, o segundo a porta seguinte, e assim por diante:

| Uso | Protocolo | Portas |
| --- | --- | --- |
| Descoberta dos membros dos canais (MPING) | UDP | 45732 (Dados) e 45733 (Controle) |
| Descoberta de servidores pelo cliente | UDP | 45734 |
| Canal JGroups | TCP | 7800 a 8800 |
| Detector de falhas (FD_SOCK2) | TCP | 12800 a 13800 (porta do canal + 5000) |
| Registro e objetos RMI | TCP | 1100 a 2099 |

Se um PC tiver mais de uma placa de rede (VPN, máquina virtual) e o terminal mostrar um endereço físico diferente do IP da LAN, escolha a placa ao iniciar o servidor: `BANCO_INTERFACE=192.168.0.10 sh dados.sh 1`, usando o IP daquele PC.
