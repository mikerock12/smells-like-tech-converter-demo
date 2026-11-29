# Ficha da Google Play · 1.0.31

Código 56. Texto para o campo de novidades em português do Brasil (limite de 500 caracteres).

```text
<pt-BR>
Estúdio de imagem novo: camadas de foto, texto e forma, curvas, cor por faixa, máscaras e modos de mistura. Remova objetos e o fundo, faça retoques e use maquiagens prontas. JPEG XL com perfis, 16 bits, JPEG reversível e animação. Restaurador de áudio mais preciso. Figurinha avulsa e aba Som nas figurinhas. Correções de estabilidade.
</pt-BR>
```

## O que mudou desde a 1.0.30

- Editor de imagem (documento .sltimage v2, igual ao do site e do Windows):
  - camadas de foto, texto e forma;
  - ajustes de luz e cor, curvas, HSL por faixa, vinheta, granulação, nitidez e desfoque;
  - máscaras linear, radial e de pincel, 16 modos de mistura, recorte e perspectiva.
- Remover objeto pelo núcleo nativo (Telea), remover fundo (ML Kit), retoques de rosto e maquiagem paramétricos.
- JPEG XL:
  - perfis sem perdas, fidelidade, alta e compacto, e 16 bits;
  - JPEG reversível;
  - GIF → JXL animado; o sem perdas usa o leitor de GIF próprio, porque o atalho da biblioteca fechava o app.
- Restaurador v4: medição BS.1770, cadeia antes e depois do Apollo, volume em −14 LUFS e teto de −1 dBTP.
- Figurinhas:
  - pacote com 1 ou 2 figurinhas, completado com cópias;
  - envio de figurinha avulsa;
  - aba Som preparada (o WhatsApp ainda não aceita som de terceiros).
- Correções:
  - a aba Som fechava o editor;
  - o serviço em segundo plano derrubava o app quando um trabalho curto terminava antes de subir;
  - um retriever exigia o Android 10.
- Segurança: ativação de licença no servidor e revogação de compras reembolsadas.

Verificação local (29/11/2026):
- JVM 225 testes sem falha, lint sem erro.
- Instrumentados no Converter_Offline_033: figurinhas 57/57; imagem, núcleo nativo e JXL 15/15.
- Sem celular físico.
