# Pesos do editor de imagem

| Modelo | Situação em 28/11/2026 | Evidências |
| --- | --- | --- |
| SLT ampliador 2× v1 | Criação da SLTI, autorizada para instalação licenciada. O site entrega os pesos no primeiro uso com chave paga válida. Avaliação interna com duas fotografias CC0. | [Dados](DATASET_REGISTER.md) · [Decisão do titular](LEGAL_REVIEW.md) |

Os candidatos externos e a distinção entre licença do código, pesos e dados estão registrados na [auditoria de modelos](../auditoria-modelos.md). Em `packages/image-editor-models/models.manifest.json`, `null` significa decisão pendente. O diretório `weights` desse pacote recebe somente artefatos com revisão concluída.

O Windows e o Android ativado com chave SLT solicitam o modelo ao serviço com a licença da própria plataforma e conferem o SHA-256 antes da instalação. Para a edição da Play, o bundle privado leva o pack sob demanda `ampliador_slti`. O app consulta a compra ou a assinatura antes de solicitar o pack e antes de cada uso. O APK do site usa o download autenticado. Os instaladores Windows e o snapshot dos clientes excluem os pesos.

## Recursos do P1 e os modelos que usam (29/11/2026)

| Recurso | Modelo | Situação |
| --- | --- | --- |
| Remover objeto (site, Windows e Android) | Nenhum. Preenchimento de Telea (marcha rápida) escrito do zero no núcleo nativo, `slt_image_inpaint` (ABI 1.6). | Código próprio, sem pesos nem dados de treino. |
| Retoques de retrato e maquiagem | Nenhum. Receitas paramétricas em `packages/converter-core/imagem-retoques.mjs`. | Código próprio. Não classifica rosto, gênero nem tom de pele. |
| Remover fundo, site e Windows | U²-Net-p, o mesmo arquivo do recorte do Estúdio (`/motores/recorte/u2netp.onnx` e `recorte/u2netp.onnx`). | **Condicional**, como no plano: reaproveita o modelo que o Estúdio já distribui e não abre uma redistribuição nova. A auditoria da origem desse arquivo continua pendente. |
| Remover fundo, Android | ML Kit Subject Segmentation (Google), no aparelho, com o modelo entregue pelo Google Play Services. | Mesmo uso das figurinhas, nos termos do ML Kit. O APK não leva pesos. |
| Detecção de rosto e pontos do rosto | Não implementada. | Exige escolher um modelo com licença comprovada, por exemplo o MediaPipe Face Landmarker pela ficha do modelo, e a decisão do titular. Enquanto isso, os retoques ficam no pincel, que o plano prevê como recurso manual. |
