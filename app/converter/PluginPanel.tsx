"use client";

import { Texto } from "@/app/IdiomaDoSite";
import { useCallback, useState } from "react";

import type { PluginClient } from "@/lib/plugin/cliente";
import { resumirMaquina, type EstadoDoPlugin } from "@/lib/plugin/protocolo";

/**
 * O plugin, visto de dentro da oficina.
 *
 * Quem tem o plugin ligado vê a própria máquina reconhecida e ganha um botão a mais:
 * escolher o arquivo pelo seletor do Windows, que devolve o caminho no disco sem copiar
 * nada — o único jeito viável para um vídeo de vários gigabytes. Quem não tem vê uma
 * linha discreta contando que ele existe. Nunca um alerta.
 */
export default function PluginPanel({
  cliente,
  estado,
  onArquivoDoDisco,
}: {
  cliente: PluginClient;
  estado: EstadoDoPlugin;
  onArquivoDoDisco: (escolhido: { caminho: string; escolha?: string; nome: string; bytes: number }) => void;
}) {
  const [aviso, setAviso] = useState<string | null>(null);
  const [abrindo, setAbrindo] = useState(false);

  const escolher = useCallback(async () => {
    setAviso(null);
    setAbrindo(true);
    try {
      const escolhido = await cliente.escolherArquivo();
      if (escolhido) onArquivoDoDisco(escolhido);
    } catch (erro) {
      setAviso(erro instanceof Error ? erro.message : "Não foi possível abrir o seletor.");
    } finally {
      setAbrindo(false);
    }
  }, [cliente, onArquivoDoDisco]);

  if (estado.situacao === "procurando") return null;

  if (estado.situacao === "parear") {
    return <p className="converter__limites"><a className="converter__link" href="/plugin"><Texto mensagem={"Vincule este navegador ao plugin"} /></a><Texto mensagem={" para converter arquivos do Windows."} /></p>;
  }

  if (estado.situacao === "ausente") {
    return (
      <section className="plugin plugin--convite" aria-labelledby="plugin-titulo">
        <h2 id="plugin-titulo" className="panel__title"><Texto mensagem={"Arquivo pesado? Transcrição? PDF para Word?"} /></h2>
        <p><Texto mensagem={"O plugin é um programinha opcional que liga esta página ao seu computador. Com ele, vídeo de gigabytes, transcrição com o Whisper, narração e PDF para Word rodam aqui mesmo — no seu processador e na sua placa de vídeo, sem enviar nada para servidor nenhum."} /></p>
        <p className="plugin__acoes">
          <a className="button button--primary" href="/plugin"><Texto mensagem={"Baixar o plugin"} /></a>
        </p>
      </section>
    );
  }

  if (estado.situacao === "desatualizado") {
    return (
      <section className="plugin plugin--convite">
        <h2 className="panel__title"><Texto mensagem={"Plugin desatualizado"} /></h2>
        <p><Texto mensagem={"O plugin instalado fala a versão "} />{estado.protocolo}<Texto mensagem={" deste contrato, e o site espera outra."} />{" "}
          <a className="converter__link" href="/plugin"><Texto mensagem={"Baixe de novo"} /></a>{" "}<Texto mensagem={"para voltar a usar as funções pesadas."} /></p>
      </section>
    );
  }

  const { maquina, versao } = estado.apresentacao;

  return (
    <section className="plugin plugin--ligado" aria-labelledby="plugin-titulo">
      <div className="panel__head">
        <h2 id="plugin-titulo" className="panel__title"><Texto mensagem={"Plugin ligado · v"} />{versao}
        </h2>
        <span className="plugin__selo"><Texto mensagem={"usando o seu computador"} /></span>
      </div>

      <p className="plugin__maquina">{resumirMaquina(maquina)}</p>
      <p className="plugin__detalhe">
        {(maquina.aceleradoresDeVideo.length > 0 ? <Texto mensagem={"Aceleração por hardware: {0}. "} partes={[String(maquina.aceleradoresDeVideo.join(", "))]} /> : <Texto mensagem={"Sem aceleração de vídeo por hardware nesta máquina. "} />)}
        {(maquina.ffmpegPresente ? "" : <Texto mensagem={"FFmpeg não encontrado: vídeo, áudio e transcrição ficam indisponíveis. "} />)}
        {(maquina.modelosDeTranscricao.length > 0 ? <Texto mensagem={"Transcrição com {0}."} partes={[String(maquina.modelosDeTranscricao.join(", "))]} /> : <Texto mensagem={"Nenhum modelo de transcrição instalado (baixe pelo aplicativo ou pela primeira transcrição)."} />)}
      </p>

      <div className="plugin__acoes">
        <button type="button" className="button button--primary" onClick={escolher} disabled={abrindo}>
          {(abrindo ? <Texto mensagem={"Abrindo o seletor…"} /> : <Texto mensagem={"Escolher arquivo grande do computador"} />)}
        </button>
        <button type="button" className="button" onClick={() => void cliente.abrirPasta()}><Texto mensagem={"Abrir a pasta dos resultados"} /></button>
      </div>
      <p className="plugin__detalhe"><Texto mensagem={"Pelo seletor, o arquivo não passa pelo navegador: um vídeo de dez gigabytes entra na fila na hora."} /></p>

      {aviso && <p className="notice notice--warning"><Texto mensagem={aviso} /></p>}
    </section>
  );
}
