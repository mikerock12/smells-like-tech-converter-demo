# Declaração de reprodução de mídia em segundo plano

Em **Conteúdo do app**, declare **Reprodução de mídia** para o serviço
`mediaPlayback`. O formulário pede o uso do serviço, o impacto da interrupção
ou do adiamento e um link para um vídeo que demonstre o fluxo. Consulte os
[requisitos do Play Console](https://support.google.com/googleplay/android-developer/answer/13392821).

**Uso.** A pessoa abre um arquivo local no SLT Player e toca em **Reproduzir**.
O áudio pode continuar com outro aplicativo aberto ou com a tela bloqueada.
O Android oferece os controles de mídia. A reprodução pode ser pausada ou
encerrada pelo usuário. Vídeos compatíveis podem continuar em janela flutuante.

**Impacto.** Adiar o serviço impede o início da reprodução quando a pessoa
toca em **Reproduzir**. Interrompê-lo durante o uso corta a reprodução e os
controles de mídia do sistema.

**Demonstração.** Grave um dispositivo de teste abrindo o SLT Player, escolhendo
uma faixa que possa ser redistribuída e tocando em **Reproduzir**. Mostre o
áudio em segundo plano, os controles do Android e a ação **Parar**. Use o
link do vídeo no formulário do Play Console.
