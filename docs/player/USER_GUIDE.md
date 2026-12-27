# SLT Player no Converter 0.9.42 e no Android 1.0.52

Abra **SLT Player** no menu do Windows, na tela inicial do Android ou no menu do
site. Selecione um arquivo. No Windows e na web, também é possível arrastar
arquivos e trocar entre eles na fila. O programa identifica o conteúdo antes
de escolher a visualização. Arquivos locais dispensam login.

## Reproduzir, repetir e ajustar o som

Para estudar uma passagem, marque **A** no início e **B** no fim. Use os controles de
velocidade para ouvir mais devagar. Para praticar em outro tom, selecione o modo de
tonalidade independente e ajuste os semitons. O modo que acompanha a velocidade
também altera o tom. Os ajustes de reprodução e o equalizador de dez bandas deixam o
arquivo intacto. Confira se o dispositivo aceita a taxa de saída desejada.

Na web, **Usar decodificação avançada** usa WebCodecs quando há suporte para as trilhas
do arquivo. Permite trocar a trilha e ajustar a velocidade de 0,25× a 4×.
**Voltar à reprodução padrão** conserva a posição. Se o navegador não oferecer o
decodificador, tente o modo padrão ou converta uma cópia. A reprodução offline exige
que os recursos tenham sido carregados antes de desconectar.

## Barra de reprodução

Os botões **Faixa de áudio**, **Legendas**, **Velocidade** e **Tela cheia** ficam ao lado da barra de busca,
também em tela cheia. Em **Legendas** você liga a legenda do arquivo, acrescenta uma segunda, abre um arquivo
ou vai a **Mais opções de legenda**. Ao tocar música, o espectro aparece sozinho.

## Legendas

Abra uma legenda externa ou selecione uma trilha de texto disponível no arquivo.
É possível comparar duas trilhas, ajustar tamanho, fundo, posição, atraso e escala
do tempo. Em **Editar legenda**, busque e corrija uma fala. Para dividir, pare
a reprodução no ponto desejado e coloque o cursor entre as duas partes do texto.
Exporte uma cópia SRT ou VTT. Estilos específicos de ASS podem mudar na conversão.

Para criar legendas a partir do áudio, escolha o modelo Whisper e o idioma. Na web,
**Gerar legenda no Converter** usa o plugin pareado. Ao concluir, escolha
**Revisar legenda com a mídia original**. Revise nomes e tempos antes de exportar.

Para traduzir uma legenda existente, indique o idioma da legenda e escolha português
do Brasil. O primeiro uso baixa os modelos OPUS-MT. Alguns idiomas passam pelo inglês.
A tradução usa os tempos da trilha original. Revise o resultado na segunda trilha.
Se o download falhar, confira o espaço disponível e repita com uma conexão estável.
Na web, use a opção de remover o tradutor para liberar o espaço dos modelos.

## Texto e imagens

O ponto junto à aba indica alterações por salvar. **Salvar como** grava uma cópia.
Quando há permissão de escrita, **Salvar** permite atualizar o original após a revisão
das diferenças. Se outra aplicação modificou o arquivo, reabra-o ou grave a edição
em outro destino. Confira a codificação antes de editar. Arquivos com quebras de
linha misturadas ou sem conversão exata podem ficar em leitura. Após interrupção,
confira o rascunho oferecido antes de restaurar ou descartar.

Para inspecionar uma imagem, use o zoom, a grade e o histograma. Confira resolução,
perfil de cor e metadados antes de exportar uma cópia. A prévia SDR de um JPEG XL
de alta precisão pode diferir do original. A decodificação de formatos especiais
na web pode exigir autorização para usar o plugin local.

## Estúdios e conversão

Use **Converter original** para reutilizar as opções da oficina. No Windows,
áudio local pode abrir na Criação Musical.

Para usar um trecho no estúdio web, marque **A** e **B** na linha do tempo e
abra o destino. **Adicionar arquivo do SLT Player** insere o trecho na linha do
tempo do Estúdio de Vídeo ou da Criação Musical. O arquivo original fica disponível
para estender o corte depois. O Estúdio de Vídeo oferece **Abrir no SLT Player**
nas exportações locais de mídia. No Android, os botões do Player encaminham o
original aos estúdios nativos. Voltar no estúdio retorna ao Player.

## Documentos

No Windows, Android e na web, **Buscar no PDF** procura texto da camada
selecionável do documento. A primeira página encontrada abre automaticamente.
Escolha outra página nos resultados ou use as setas junto ao botão de busca
no Android. PDFs digitalizados podem ser encaminhados à ferramenta de OCR do Converter.

Abra DOCX, XLSX, PPTX, ODT, ODS, ODP e EPUB de até 16 MiB para ler e copiar o texto.
O leitor segue a ordem dos capítulos, folhas e slides do pacote. A prévia mostra os
valores gravados em planilhas e pode ter uma apresentação diferente do original.

## Integração com o sistema

A seleção do aplicativo padrão continua nas configurações do próprio sistema.
No Android, o gerenciador de arquivos pode oferecer **Abrir com** para os tipos
registrados. Inicie a reprodução no próprio Player. Ao usar outro aplicativo,
controle o áudio pela área de mídia do Android. Para continuar vendo um vídeo,
toque em **Janela flutuante** enquanto ele toca. A PWA instalada depende do
suporte do navegador a `file_handlers`.

Quando um provedor Android entrega mídia por fluxo, o Player mostra o avanço
da preparação de uma cópia temporária. Esse caminho tem limite de 512 MiB.
Arquivos que o provedor entrega com acesso direto podem ser maiores.

No Windows, escolha o Converter em **Configurações → Aplicativos → Aplicativos padrão**
para cada extensão desejada. Para experimentar sem alterar o padrão, use **Abrir com**.
Na web, a instalação da PWA e o registro de tipos são opções do navegador.

Use o painel de aparência do Player para escolher e restaurar o tema. A sincronização
da sessão pelo SLT Cloud é opcional. Os nomes dos itens da fila podem compor o backup.
A sessão não transfere arquivos de mídia, modelos nem permissões para outro aparelho.
Ao restaurar em outro dispositivo, abra os arquivos locais correspondentes.
