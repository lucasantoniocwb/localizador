# Localizador

Aplicativo Android que diz onde você está: a rua, o número, a esquina mais próxima e
o que há em volta, até 150 metros. Foi feito para quem não enxerga, para ser usado
com o leitor de tela.

Um exemplo do que ele fala:

    Rua Emiliano Perneta, 297, Rua Visconde de Nacar a 15 metros, Canaleta
    Exclusiva BRT a 3 metros, Travessa Jesuíno Marcondes a 42 metros, Estação
    Tubo Praça Rui Barbosa a 82 metros, Rua do Comércio 24 Horas a 106 metros,
    Rua Senador Alencar Guimarães a 128 metros, às 14:32.

## Instalar

Baixe o instalador na seção Releases
(<https://github.com/lucasantoniocwb/localizador/releases>). Requer Android 13 ou
mais novo.

## Como usar

- **Localização:** mede a posição naquele momento e fala a frase. O leitor de tela
  anuncia o resultado sozinho.
- **Mapas offline:** escolha o seu estado para baixar o mapa. O arquivo tem de
  dezenas a centenas de megabytes, e a preparação leva alguns minutos; o melhor é
  fazer no Wi-Fi, com o celular carregando. Com o mapa baixado, o aplicativo diz a
  esquina e o que há em volta, e funciona sem internet. Sem o mapa, ele diz só a rua
  e o número.
- **Encerrar aplicativo:** desliga a localização.

Enquanto está aberto, o aplicativo mantém a localização ligada, para responder em
cerca de um segundo a cada toque. Por isso ele mostra uma notificação permanente e
pede para ficar fora da economia de bateria. Se você recusar, ele funciona do mesmo
jeito, mas pode demorar mais para responder.

## Permissões

- Localização precisa: a aproximada não basta para dizer a rua certa.
- Notificações: para a notificação permanente que o Android exige.
- Internet: para baixar os mapas e para o número da casa.

## Dados

Ruas e cruzamentos: OpenStreetMap e seus colaboradores, sob a licença Open Database
License (ODbL). Os mapas por estado vêm do servidor de extratos da OpenStreetMap
France. O número da casa vem do serviço de endereços do próprio Android, que precisa
de internet.

## Compilar

Precisa do JDK 17 e do SDK do Android com a plataforma 35. Informe onde está o SDK
pela variável `ANDROID_HOME` ou num arquivo `local.properties` com a linha
`sdk.dir=/caminho/do/sdk`. Depois rode:

    ./gradlew assembleRelease

O instalador sai em `app/build/outputs/apk/release/`.

## Licença

Copyright (C) 2026 Lucas Antonio Ferreira de Oliveira.

O Localizador é software livre: você pode redistribuí-lo e modificá-lo nos termos
da GNU General Public License, publicada pela Free Software Foundation, na versão 3
da licença ou, a seu critério, em qualquer versão posterior. O texto completo está
no arquivo `COPYING`.

Este programa é distribuído na esperança de que seja útil, mas SEM NENHUMA
GARANTIA, nem mesmo a garantia implícita de COMERCIABILIDADE ou de ADEQUAÇÃO A UM
PROPÓSITO ESPECÍFICO.

O instalador inclui a biblioteca padrão do Kotlin e as anotações da JetBrains, sob
a Apache License, versão 2.0 (texto em
`app/src/main/assets/LICENCAS-TERCEIROS.txt`). Os arquivos `gradlew`,
`gradlew.bat` e `gradle/wrapper/` são do Gradle, também sob a Apache License,
versão 2.0.
