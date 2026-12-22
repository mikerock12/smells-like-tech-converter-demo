/** Estilo do editor de documentos: o mesmo no site e dentro dos apps (WebView). */
export const CSS_DO_EDITOR = `
.slt-doc{--doc-fundo:var(--surface,#16181d);--doc-linha:var(--line,rgba(255,255,255,.14));--doc-texto:var(--text,#f3f4f6);--doc-destaque:var(--amber,#f5a524);
  display:flex;flex-direction:column;gap:8px;color:var(--doc-texto);font:14px/1.4 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;min-height:0}
.slt-doc-barra{position:sticky;top:0;z-index:5;display:flex;flex-wrap:wrap;gap:6px;padding:8px;background:var(--doc-fundo);border:1px solid var(--doc-linha);border-radius:10px}
.slt-doc-grupo{display:flex;flex-wrap:wrap;align-items:center;gap:4px;padding-right:6px;border-right:1px solid var(--doc-linha)}
.slt-doc-grupo:last-child{border-right:0}
.slt-doc button,.slt-doc select,.slt-doc input{font:inherit;color:inherit;background:transparent;border:1px solid var(--doc-linha);border-radius:7px;min-height:36px}
.slt-doc button{min-width:36px;padding:4px 9px;cursor:pointer}
.slt-doc button:hover,.slt-doc button:focus-visible{border-color:var(--doc-destaque)}
.slt-doc button.slt-doc-ativo{background:var(--doc-destaque);color:#111;border-color:var(--doc-destaque)}
.slt-doc button.slt-doc-perigo{color:#ff8a80}
.slt-doc select{padding:4px 6px;max-width:190px}
.slt-doc select option{color:#111;background:#fff}
.slt-doc input[type=text],.slt-doc input[type=number]{padding:4px 8px}
.slt-doc input[type=number]{width:72px}
.slt-doc input[type=color]{width:40px;padding:2px}
.slt-doc-titulo{min-width:220px;font-weight:600}
.slt-doc-painel{display:flex;flex-direction:column;gap:6px}
.slt-doc-painel:empty{display:none}
.slt-doc-painel .slt-doc-grupo{border:0;padding:0}
.slt-doc-detalhes{border:1px solid var(--doc-linha);border-radius:10px;padding:6px 10px}
.slt-doc-detalhes summary{cursor:pointer;font-weight:600;min-height:32px;display:flex;align-items:center}
.slt-doc-detalhes .slt-doc-grupo{margin-top:6px}
.slt-doc-campo{display:inline-flex;align-items:center;gap:6px;font-size:13px}
.slt-doc-largo input{min-width:220px}
.slt-doc-ajuste{display:inline-flex;gap:2px}
.slt-doc-aviso{margin:0;min-height:1.2em;font-size:13px;opacity:.85}
.slt-doc-mesa{overflow:auto;padding:16px 8px 48px;background:rgba(127,127,127,.18);border-radius:10px;flex:1}
.slt-doc-pagina{box-sizing:border-box;margin:0 auto;max-width:100%;background:#fff;color:#000;box-shadow:0 2px 14px rgba(0,0,0,.35);position:relative}
.slt-doc-pagina p,.slt-doc-pagina h1,.slt-doc-pagina h2,.slt-doc-pagina h3,.slt-doc-pagina blockquote{margin:0 0 6pt;outline:none;min-height:1.2em;white-space:pre-wrap;overflow-wrap:anywhere}
.slt-doc-pagina h1{font-size:20pt}.slt-doc-pagina h2{font-size:16pt}.slt-doc-pagina h3{font-size:13pt}
.slt-doc-pagina blockquote{margin-left:10mm;font-style:italic;color:#374151}
.slt-doc-texto:focus{box-shadow:inset 3px 0 0 var(--doc-destaque)}
.slt-doc-item{display:flex;gap:2mm}.slt-doc-item>.slt-doc-texto{flex:1}.slt-doc-marca{flex:none;min-width:5mm}
.slt-doc-todos .slt-doc-texto{background:rgba(61,139,255,.18)}
.slt-doc-objeto{cursor:pointer;border-radius:4px;outline-offset:2px}
.slt-doc-objeto:focus-visible,.slt-doc-escolhido{outline:2px solid var(--doc-destaque)}
.slt-doc-pagina table{border-collapse:collapse;width:100%;margin:0 0 6pt}
.slt-doc-pagina td,.slt-doc-pagina th{border:.5pt solid #6B7280;padding:1.5pt 4pt;vertical-align:top;text-align:left;min-width:12mm;outline:none;white-space:pre-wrap}
.slt-doc-pagina th{background:#F3F4F6}
.slt-doc-pagina td:focus,.slt-doc-pagina th:focus{box-shadow:inset 0 0 0 2px var(--doc-destaque)}
.slt-doc-pagina figure{margin:0 0 6pt}.slt-doc-pagina figure img{max-width:100%;object-fit:contain}
.slt-doc-pagina figcaption{font-size:9pt;font-style:italic;color:#4B5563}
.slt-doc-pagina hr{border:0;border-top:.75pt solid #6B7280;margin:6pt 0}
.slt-doc-quebra{border-top:1px dashed #9CA3AF;color:#6B7280;font-size:9pt;text-align:center;margin:8pt 0;padding-top:2pt}
.slt-doc-cabecalho,.slt-doc-rodape{font-size:9pt;color:#4B5563}
.slt-doc-cabecalho{margin-bottom:8pt}.slt-doc-rodape{margin-top:16pt}
.slt-doc-dados input{width:90px;min-height:30px}
.slt-doc-dados td,.slt-doc-dados th{padding:2px}
.slt-doc-impressao{position:fixed;width:1px;height:1px;border:0;opacity:0;pointer-events:none;left:-10px;top:-10px}
@media (max-width:640px){.slt-doc-barra{flex-wrap:nowrap;overflow-x:auto;scrollbar-width:thin;padding:6px}.slt-doc-grupo{flex-wrap:nowrap}.slt-doc-titulo{min-width:150px}.slt-doc-mesa{padding:8px 0 32px}.slt-doc-pagina{padding:5mm 4mm 8mm!important}}
`;
