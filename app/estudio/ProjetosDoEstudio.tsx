"use client";
import { Texto } from "@/app/IdiomaDoSite";
import { useState } from 'react';
import { MODELOS_DO_ESTUDIO, aplicarModelo, adicionarContagem } from '@/packages/converter-core/estudio-criacao.mjs';
import type { Projeto } from '@/packages/converter-core/estudio.mjs';
import { abrirProjeto, salvarProjeto } from '@/lib/estudio/projetos';

export default function ProjetosDoEstudio({projeto,arquivos,instante,mudar,abrir,ocupado=false}: {
  projeto:Projeto|null; arquivos:ReadonlyMap<string,File>; instante:number;
  mudar:(mudanca:(p:Projeto)=>Projeto)=>void; abrir:(p:Projeto,arquivos:ReadonlyMap<string,File>)=>Promise<void>; ocupado?:boolean;
}) {
 const [erro,setErro]=useState(''),[salvando,setSalvando]=useState(false),[contagem,setContagem]=useState(3);
 const falha=(e:unknown)=>setErro(e instanceof Error?e.message:'Não foi possível abrir ou salvar o projeto.');
 return <details className="estudio__detalhe"><summary><Texto mensagem={"Projetos e modelos"} /></summary>
  <label className="button"><Texto mensagem={"Abrir projeto salvo"} /><input hidden disabled={ocupado||salvando} type="file" accept=".sltstudio,.zip" onChange={async e=>{
   const f=e.target.files?.[0];e.target.value='';if(!f)return;setSalvando(true);setErro('');
   try {const novo=await abrirProjeto(f);await abrir(novo.projeto,novo.arquivos);}catch(e){falha(e);}finally{setSalvando(false);}
  }}/></label>
  {projeto&&<>
   <button type="button" className="button" disabled={ocupado||salvando||!projeto.clipes.length} onClick={async()=>{
    setSalvando(true);setErro('');try {const blob=await salvarProjeto(projeto,arquivos),url=URL.createObjectURL(blob),a=document.createElement('a');
     a.href=url;a.download=`projeto-${new Date().toISOString().replace(/[:.]/g,'-')}.sltstudio`;a.click();setTimeout(()=>URL.revokeObjectURL(url),60000);
    }catch(e){falha(e);}finally{setSalvando(false);}
   }}>{(salvando ? <Texto mensagem={"Preparando projeto…"} /> : <Texto mensagem={"Salvar projeto com mídias"} />)}</button>
   <p><Texto mensagem={"O arquivo inclui as mídias e pode ser reaberto no site, Windows e Android. Salve antes de iniciar outro projeto."} /></p>
   <p><small><Texto mensagem={"Fotos em movimento aplica uma aproximação suave (Ken Burns) às fotos da faixa principal. Não transforma fotos em vídeos gerados por IA."} /></small></p>
   <label className="estudio__campo"><Texto mensagem={"Aplicar modelo editável"} /><select disabled={ocupado||!projeto.clipes.length} value="" onChange={e=>{const id=e.target.value;try{mudar(p=>aplicarModelo(p,id));}catch(e){falha(e);}}}>
    <option value="" disabled><Texto mensagem={"Escolher modelo"} /></option>{MODELOS_DO_ESTUDIO.map(m=><option key={m.id} value={m.id}><Texto mensagem={m.titulo} /></option>)}
   </select></label>
   <p><small><Texto mensagem={"Contagem regressiva adiciona números editáveis, um por segundo, sobre a composição a partir do cursor. Posicione o cursor antes de adicionar."} /></small></p>
   <label className="estudio__campo"><Texto mensagem={"Contagem regressiva (1–10 s)"} /><input type="number" min={1} max={10} value={contagem} onChange={e=>setContagem(Number(e.target.value))}/></label>
   <button type="button" className="button" disabled={ocupado||!projeto.clipes.length} onClick={()=>{try{const novo=adicionarContagem(projeto,instante,contagem);mudar(()=>novo);setErro('');}catch(e){falha(e);}}}><Texto mensagem={"Adicionar contagem no cursor"} /></button>
  </>}
  {salvando&&<p role="status"><Texto mensagem={"Preparando projeto com mídias…"} /></p>}
  {erro&&<p role="alert"><Texto mensagem={erro} /></p>}
 </details>;
}
