"use client";

import { SpectrumOption } from "./MediaActions";
import { useState } from "react";
import {
  applyPreset,
  deserializeTheme,
  resetTheme,
  saveTheme,
  serializeTheme,
  THEME_PRESET_LIST,
  type BorderStyleKind,
  type ControlSizeKind,
  type DensityKind,
  type PlayerThemeConfig,
  type ThemePresetId,
} from "@/lib/player/themes";
import {
  displayBinding,
  formatShortcutEvent,
  resetShortcuts,
  saveShortcuts,
  SHORTCUT_LABELS,
  type PlayerShortcutMap,
  type ShortcutAction,
} from "@/lib/player/shortcuts";
import { Texto, useTexto } from "../IdiomaDoSite";

interface PlayerThemesProps {
  theme: PlayerThemeConfig;
  onThemeChange: (next: PlayerThemeConfig) => void;
  shortcuts: PlayerShortcutMap;
  onShortcutsChange: (next: PlayerShortcutMap) => void;
}

/**
 * Painel de personalização isolado do SLT Player: temas (§15) e atalhos configuráveis (P10.2).
 * Não altera o tema global do Converter.
 */
export default function PlayerThemes({
  theme,
  onThemeChange,
  shortcuts,
  onShortcutsChange,
}: PlayerThemesProps) {
  const t = useTexto();
  const [capturing, setCapturing] = useState<ShortcutAction | null>(null);
  const [jsonText, setJsonText] = useState("");
  const [jsonMessage, setJsonMessage] = useState("");

  const updateTheme = (patch: Partial<PlayerThemeConfig>) => {
    const next = saveTheme({ ...theme, ...patch, preset: patch.preset ?? "custom" });
    onThemeChange(next);
  };

  const selectPreset = (preset: ThemePresetId) => {
    const next = saveTheme(applyPreset(preset, theme));
    onThemeChange(next);
  };

  const handleResetTheme = () => {
    onThemeChange(resetTheme());
    setJsonMessage(t("Tema padrão restaurado."));
  };

  const handleExportJson = () => {
    setJsonText(serializeTheme(theme));
    setJsonMessage(t("Tema serializado em JSON."));
  };

  const handleImportJson = () => {
    const restored = saveTheme(deserializeTheme(jsonText));
    onThemeChange(restored);
    setJsonMessage(t("Tema restaurado a partir do JSON."));
  };

  return (
    <details className="slt-customize" aria-label={t("Aparência e atalhos do Player")}>
      <summary><Texto mensagem="Aparência e atalhos" /></summary>
      <div className="slt-customize-grid">
        <fieldset className="slt-customize-group">
          <legend><Texto mensagem="Tema do Player" /></legend>
          <SpectrumOption />
          <div className="slt-player-toolbar">
            <label>
              <Texto mensagem="Predefinição" />
              <select
                aria-label={t("Predefinição de tema")}
                value={theme.preset}
                onChange={(e) => selectPreset(e.target.value as ThemePresetId)}
              >
                {THEME_PRESET_LIST.map((preset) => (
                  <option key={preset.id} value={preset.id}>{preset.label}</option>
                ))}
              </select>
            </label>
            <label>
              <Texto mensagem="Cor de acento" />
              <input
                type="color"
                aria-label={t("Cor de acento")}
                value={theme.accent}
                onChange={(e) => updateTheme({ accent: e.target.value })}
              />
            </label>
            <label>
              <Texto mensagem="Cor de fundo" />
              <input
                type="color"
                aria-label={t("Cor de fundo")}
                value={theme.background}
                onChange={(e) => updateTheme({ background: e.target.value })}
              />
            </label>
            <label>
              <Texto mensagem="Borda" />
              <select
                aria-label={t("Estilo de borda")}
                value={theme.borderStyle}
                onChange={(e) => updateTheme({ borderStyle: e.target.value as BorderStyleKind })}
              >
                <option value="straight">{t("Reta")}</option>
                <option value="rounded">{t("Arredondada")}</option>
                <option value="soft">{t("Suave")}</option>
              </select>
            </label>
            <label>
              <Texto mensagem="Raio da borda" />
              <input
                type="range"
                aria-label={t("Raio da borda")}
                min={0}
                max={24}
                step={1}
                value={theme.radius}
                onChange={(e) => updateTheme({ radius: e.target.valueAsNumber })}
              />
              <output>{theme.radius} px</output>
            </label>
            <label>
              <Texto mensagem="Densidade" />
              <select
                aria-label={t("Densidade da interface")}
                value={theme.density}
                onChange={(e) => updateTheme({ density: e.target.value as DensityKind })}
              >
                <option value="compact">{t("Compacta")}</option>
                <option value="normal">{t("Padrão")}</option>
                <option value="comfortable">{t("Espaçosa")}</option>
              </select>
            </label>
            <label>
              <Texto mensagem="Opacidade" />
              <input
                type="range"
                aria-label={t("Opacidade dos controles")}
                min={0.5}
                max={1}
                step={0.05}
                value={theme.opacity}
                onChange={(e) => updateTheme({ opacity: e.target.valueAsNumber })}
              />
              <output>{Math.round(theme.opacity * 100)}%</output>
            </label>
            <label>
              <Texto mensagem="Tamanho dos controles" />
              <select
                aria-label={t("Tamanho dos controles")}
                value={theme.controlSize}
                onChange={(e) => updateTheme({ controlSize: e.target.value as ControlSizeKind })}
              >
                <option value="small">{t("Pequeno")}</option>
                <option value="medium">{t("Médio")}</option>
                <option value="large">{t("Grande")}</option>
              </select>
            </label>
          </div>
          <div className="slt-player-toolbar">
            <button type="button" onClick={handleResetTheme}><Texto mensagem="Restaurar tema padrão" /></button>
            <button type="button" onClick={handleExportJson}><Texto mensagem="Exportar tema" /></button>
            <button type="button" onClick={handleImportJson} disabled={!jsonText.trim()}><Texto mensagem="Importar tema" /></button>
          </div>
          <label className="slt-customize-json">
            <span><Texto mensagem="Tema em JSON" /></span>
            <input
              type="text"
              aria-label={t("Tema em JSON")}
              value={jsonText}
              onChange={(e) => setJsonText(e.target.value)}
              placeholder='{"version":1,"preset":"cinema",...}'
            />
          </label>
          {jsonMessage && <p role="status">{jsonMessage}</p>}
        </fieldset>

        <fieldset className="slt-customize-group">
          <legend><Texto mensagem="Atalhos de teclado" /></legend>
          <ul className="slt-shortcut-list">
            {SHORTCUT_LABELS.map(({ action, label }) => {
              const active = capturing === action;
              return (
                <li key={action}>
                  <span><Texto mensagem={label} /></span>
                  <kbd>{displayBinding(shortcuts[action])}</kbd>
                  <button
                    type="button"
                    aria-pressed={active}
                    onClick={() => setCapturing(active ? null : action)}
                    onKeyDown={(e) => {
                      if (!active) return;
                      e.preventDefault();
                      e.stopPropagation();
                      const binding = formatShortcutEvent(e);
                      if (!binding) return;
                      const updated = saveShortcuts({ ...shortcuts, [action]: binding });
                      onShortcutsChange(updated);
                      setCapturing(null);
                    }}
                  >
                    <Texto mensagem={active ? "Pressione uma tecla…" : "Alterar"} />
                  </button>
                </li>
              );
            })}
          </ul>
          <div className="slt-player-toolbar">
            <button type="button" onClick={() => { setCapturing(null); onShortcutsChange(resetShortcuts()); }}>
              <Texto mensagem="Restaurar atalhos padrão" />
            </button>
          </div>
        </fieldset>
      </div>
    </details>
  );
}
