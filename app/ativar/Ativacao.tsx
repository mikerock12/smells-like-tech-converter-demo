"use client";

import {useState} from "react";
import {Texto} from "../IdiomaDoSite";

export default function Ativacao(){
  const [chave,setChave]=useState("");
  const [erro,setErro]=useState("");
  const [ocupado,setOcupado]=useState(false);
  async function enviar(ev:React.FormEvent<HTMLFormElement>){
    ev.preventDefault();
    const machineCode=String(new FormData(ev.currentTarget).get("codigo")).trim().toLowerCase();
    const params=new URLSearchParams(window.location.search);
    setOcupado(true);
    setErro("");
    try{
      const res=await fetch("/api/ativar-maquina",{method:"POST",referrerPolicy:"no-referrer",
        headers:{"Content-Type":"application/json"},body:JSON.stringify({token:params.get("token"),pedido:params.get("pedido"),machineCode})});
      const dados=await res.json();
      if(res.ok && dados.chave){
        history.replaceState(null,"","/ativar");
        setChave(dados.chave);
      }else setErro(dados.erro);
    }catch{setErro("Sem conexão. Tente novamente.");}
    finally{setOcupado(false);}
  }
  return <section className="plugin-page__secao">
    {chave?<a download="Converter.lic" className="button button--primary" href={"data:text/plain;charset=utf-8,"+encodeURIComponent(chave)}><Texto mensagem="Baixar licença" /></a>:
    <form onSubmit={enviar} className="compra">
      <label className="field"><Texto mensagem="Código deste computador" />
        <input name="codigo" required pattern="[0-9a-fA-F]{32}" maxLength={32} autoComplete="off" />
      </label>
      <button className="button button--primary" disabled={ocupado}><Texto mensagem="Ativar a licença" /></button>
    </form>}
    {erro && <p role="alert">{erro}</p>}
    <a className="converter__link" href="/conta"><Texto mensagem="Minha conta" /></a>
  </section>;
}
