# Segurança e privacidade

- O Player abre uma referência que a pessoa selecionou. Na web, a mídia fica em
  um `File` e em uma URL `blob:` revogada ao trocar de arquivo. O encaminhamento
  usa memória da aba, destino fixo, consumo único e expiração de 60 segundos.
  O Player não aceita URL de origem via parâmetros nem transmite mídia a um
  servidor. A conversão pelo plugin tem a autorização já exigida pela oficina.
- No Android, o seletor usa SAF com `content://`. O intent externo encaminha
  conteúdo ao Player e continua usando o fluxo legado para **Compartilhar**.
  As duas autoridades internas de arquivos são excluídas do intent externo.
- No Windows, os argumentos são separados pela linha de comando do SO. O pipe
  privado ao usuário tem tamanho máximo de 64 KiB, prazo por solicitação e
  somente uma operação, abrir caminhos validados. O instalador registra uma
  associação opcional mediante escolha do usuário no Windows.
- O probe confere no máximo 64 KiB. O editor web tem limite de 2 MiB, PDFs de
  64 MiB e legendas de 1 MiB/12 mil cues por trilha. Texto, inclusive HTML
  selecionado, e legendas são renderizados como texto. A prévia PDF web usa
  apenas o raster do PDF.js, sem camada de formulários, ações ou links.
- A busca Android e Windows lê somente PDFs aceitos pela prévia de 64 MiB.
  Usa a camada de texto e verifica cancelamento entre páginas. O PDFBox
  no Android usa armazenamento temporário limitado a 128 MiB para a leitura.
- A prévia de documentos lê ZIPs de até 16 MiB com no máximo 2.048 entradas.
  Confere os cabeçalhos, limita cada parte a 2 MiB e o total lido a 8 MiB.
  O analisador XML limita nós e profundidade e recusa DTD com entidades.
  O leitor resolve apenas partes internas do pacote e devolve texto simples.
  No navegador, o worker pode ser encerrado quando a pessoa troca de arquivo.
- Eventos de transporte usam a geração da mídia em Rust. Os adaptadores
  descartam callbacks de decoders substituídos. Um seek expirado é isolado
  até que o decoder entregue a confirmação pendente ou a fonte seja fechada.
- A prévia de resultado do plugin usa o token do trabalho já emitido pela
  ponte, leitura limitada a 64 MiB e 15 segundos, após o clique da pessoa.
- A ponte local pareada também oferece protocolo, capacidades, prévia e cópia
  de imagens, leitura por ficha de autorização e download explícito de URL.
  O limite para uma leitura direta por ficha é 64 MiB. O navegador não pode
  escolher um caminho arbitrário no disco pelo endpoint de leitura.
- O acesso remoto parte de uma ação no painel técnico. O cliente web depende
  da ponte para validar nomes de domínio. A prévia pode falhar quando o
  navegador não permite a leitura da resposta ou do redirecionamento.
- O backup de sessão é opcional. A fila local contém referências a arquivos.
  Os descritores de nuvem podem incluir nomes de itens e posições, sem enviar
  o conteúdo das mídias e dos modelos.
- O núcleo tem testes determinísticos de entradas inválidas e FFI. A bateria
  local não mede a resistência de todos os decodificadores de terceiros
  a fuzzing contínuo. Consulte o relatório.
