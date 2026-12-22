import type { Metadata } from "next";

import { SiteFooter, SiteHeader } from "../SiteChrome";
import { CentralCloudSync } from "./CentralCloudSync";

export const metadata: Metadata = {
  alternates: { canonical: "/cloud-sync" },
  title: "SLT Cloud — Sincronização, Backup e Lixeira | Smells Like Tech Converter",
  description:
    "Sincronize projetos e configurações entre navegador, Windows e Android usando o seu próprio Google Drive, ou exporte e importe backups portáveis .sltbackup sem conta.",
};

export default function PaginaCloudSync() {
  return (
    <>
      <SiteHeader page="cloud" />
      <main className="plugin-page">
        <CentralCloudSync />
      </main>
      <SiteFooter />
    </>
  );
}
