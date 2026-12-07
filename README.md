# Banco Virtual distribuído

Trabalho de Sistemas Distribuídos I do Grupo B — Lucas Gontijo Rodrigues, Kauan Eduardo da Silveira e Rafael André de Sousa.

O banco permite abrir contas, consultar saldo e extrato e transferir dinheiro entre clientes. Cada conta começa com 1.000,00. A implantação do laboratório usa três máquinas com duas JVMs independentes por máquina: uma réplica de Controle e uma de Dados. O cliente roda na quarta máquina e acessa o gateway via Java RMI. Cada camada precisa de pelo menos duas das suas três réplicas sincronizadas.

## Preparar o projeto

É preciso **Java 17 ou superior** em todos os computadores, inclusive no cliente. A versão compilada (`banco.jar`) e o JGroups (`lib/jgroups.jar`) acompanham o projeto. Se estiver usando o ZIP da entrega, extraia-o e abra um terminal na pasta que contém `banco.jar`. Para obter o projeto pelo Git:

```sh
git clone --branch lucas/continuacao-banco-virtual https://github.com/lucasgontijo13/banco-virtual-distribuido.git
cd banco-virtual-distribuido
java -version
```

## Linux nas quatro máquinas da faculdade

Use a mesma versão da branch nos quatro PCs conectados à LAN. O multicast IPv4 permite descobrir as réplicas e os gateways. Em cada PC servidor, abra **dois terminais** na pasta do projeto. Se um terminal guardou a lista de um ensaio antigo, execute `unset HOSTS` nele antes de começar.

| Máquina | Terminal 1 | Terminal 2 |
| --- | --- | --- |
| PC 1 | `sh controle.sh 1` | `sh dados.sh 1` |
| PC 2 | `sh controle.sh 2` | `sh dados.sh 2` |
| PC 3 | `sh controle.sh 3` | `sh dados.sh 3` |
| PC 4 | `sh cliente.sh` | |

Os números identificam réplicas e seus diretórios de estado. Para a demonstração com o nó 1 como primeiro coordenador, aguarde as primeiras linhas de composição no PC 1 antes de iniciar os PCs 2 e 3. Com os três membros nos canais Dados e Controle, abra o cliente no PC 4 e faça uma operação. Esse teste confirma tanto a descoberta quanto o acesso via RMI.

### Como o cliente encontra o banco

O JGroups usa MPING para descobrir por multicast os membros de cada grupo e TCP para a comunicação. Há um grupo auxiliar de diretório. Nele, Controle e Dados se identificam por camada e número. O cliente entra nesse diretório para obter os endereços dos gateways e procurar o serviço Banco no registro RMI. Clientes ficam fora das votações de Controle e Dados. O mesmo diretório permite ao Controle localizar Dados após uma troca de coordenador.

### Windows ou ensaio em um único computador

Com Git Bash, use os mesmos scripts da tabela. No PowerShell, execute diretamente o Java, por exemplo no PC 1 e no cliente:

```powershell
java "-Djava.net.preferIPv4Stack=true" -cp "banco.jar;lib/jgroups.jar" banco.Servidor controle 1
java "-Djava.net.preferIPv4Stack=true" -cp "banco.jar;lib/jgroups.jar" banco.Servidor dados 1
java "-Djava.net.preferIPv4Stack=true" -cp "banco.jar;lib/jgroups.jar" banco.Cliente
```

Nos demais PCs use os números 2 e 3. Para um ensaio local, abra sete terminais no mesmo computador, um por processo da tabela.

## Experimentar uma transferência e a queda de um servidor

1. Comece com um banco vazio. No cliente, escolha `1` duas vezes para abrir as contas Ana e Bia. Guarde os IDs exibidos e as senhas escolhidas.
2. Escolha `2` e entre com o **nome** Ana e a senha. Escolha `4`, informe o **nome** Bia e o valor `125,50`.
3. Consulte o saldo com `3` e o extrato com `5`. Ana deve ter `874.50`. Em outro cliente, entre como Bia e confira `1125.50`. Os extratos devem mostrar o mesmo ID de transferência e a auditoria deve indicar `2 conta(s) | total 2000.00`.
4. Com o nó 1 como coordenador, pressione `Ctrl+C` somente no terminal de Dados-1. Confira nos terminais restantes que Dados passa a `[Dados-2, Dados-3]` e Controle continua com os três membros. Mantenha a sessão aberta e transfira mais `10,00` de Ana para Bia. O saldo de Ana passa a `864.50`.
5. Religue o servidor encerrado com o mesmo número e diretório de estado. Observe no terminal a sincronização das operações perdidas.

Cada servidor grava seu estado em `estado/no1/`, `estado/no2/` ou `estado/no3/`, por padrão. Para testar a persistência, anote o saldo, encerre os processos e reinicie-os a partir da mesma pasta. O banco aguarda pelo menos dois servidores para comparar os históricos antes de liberar as consultas. Entre novamente na conta existente para conferir o saldo e o extrato.

## Como o projeto está organizado

Na transferência, o caminho é **cliente → gateway → Controle → Dados**. Cada processo de Controle hospeda um gateway e uma réplica das sessões. Cada processo de Dados valida e replica as operações financeiras da sua camada. Cada camada tem registro RMI e canal JGroups próprios. O modo antigo `sh banco.sh servidor N` ainda inicia ambas as camadas em uma JVM. Escolha um único modo por nó para evitar disputa de portas. No laboratório use os scripts separados.

| Arquivo | Responsabilidade |
| --- | --- |
| [Cliente.java](src/banco/Cliente.java) | Exibe o menu, guarda a sessão e transforma as entradas do usuário em pedidos. |
| [Api.java](src/banco/Api.java) | Define a interface remota e os campos de um pedido e de sua resposta. |
| [Rede.java](src/banco/Rede.java) | Descobre os membros pelo diretório do grupo e localiza os serviços em seus registros RMI. |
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

### Transferências simultâneas para o mesmo destinatário

Com as portas livres, execute `python3 testes/integracao.py --concorrencia` no Linux ou `py -3 testes/integracao.py --concorrencia` no Windows. Esse cenário abre um banco temporário com três contas de 1.000,00. Em cada uma de 100 rodadas, dois clientes partem juntos: B envia 1,00 para A e C envia 1,00 para A. O teste compara cada ID confirmado com o débito na origem e o crédito no destino. Para passar, A deve terminar com 1.200,00, B e C com 900,00 cada e a auditoria com 3.000,00.

## Se os PCs não se encontrarem

Confira se os processos anunciam um endereço físico da placa da LAN e se estão todos no mesmo modo. Estar no mesmo Wi-Fi ou switch só basta quando a rede permite comunicação entre os PCs e multicast no grupo **239.192.71.43**, portas UDP **45731–45733**. O diretório usa TCP **8300–8399**. Os canais de Dados e Controle usam TCP **7801–7803** e **7901–7903**; Controle/gateway usa TCP **1191–1193** e **1291–1293** para RMI, e Dados usa **2191–2193** e **2291–2293**.

Se houver bloqueio de multicast no laboratório, ainda é possível usar a lista manual em todos os terminais. Exemplo: `HOSTS="172.22.70.7,172.22.70.6,172.22.70.5" sh controle.sh 1`. Repita a mesma atribuição para os scripts de Dados e do cliente. Esse modo usa TCPPING e consulta os registros nos IPs informados.

Para reproduzir o teste de descoberta com seis JVMs de servidor e um cliente local, use `python3 testes/integracao.py --automatico` com os processos da demonstração parados.
