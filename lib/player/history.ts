/**
 * Histórico de desfazer/refazer do editor de texto do Player. Digitação
 * contínua forma um passo só; substituições e formatações formam passos
 * próprios. O orçamento limita a memória em textos grandes.
 */
export const HISTORY_STEPS = 200;
export const HISTORY_BUDGET = 32 * 1024 * 1024;
const GROUP_MS = 1000;

export class TextHistory {
  private past: string[] = [];
  private future: string[] = [];
  private last = -Infinity;
  private present: string;
  private readonly budget: number;
  private readonly steps: number;

  constructor(present: string, budget = HISTORY_BUDGET, steps = HISTORY_STEPS) {
    this.present = present;
    this.budget = budget;
    this.steps = steps;
  }

  get current() { return this.present; }
  get canUndo() { return this.past.length > 0; }
  get canRedo() { return this.future.length > 0; }

  /** Registra o novo texto. `group` junta edições seguidas, como a digitação. */
  record(next: string, now = Date.now(), group = true) {
    if (next === this.present) return;
    if (!group || now - this.last > GROUP_MS || !this.past.length) this.past.push(this.present);
    this.last = group ? now : -Infinity;
    this.present = next;
    this.future = [];
    let size = this.past.reduce((total, text) => total + text.length, next.length);
    // O passo mais recente sempre fica, para o último desfazer funcionar mesmo em textos grandes.
    while (this.past.length > this.steps || (this.past.length > 1 && size > this.budget)) size -= this.past.shift()!.length;
  }

  undo() {
    const previous = this.past.pop();
    if (previous === undefined) return undefined;
    this.future.push(this.present);
    this.present = previous;
    this.last = -Infinity;
    return previous;
  }

  redo() {
    const next = this.future.pop();
    if (next === undefined) return undefined;
    this.past.push(this.present);
    this.present = next;
    this.last = -Infinity;
    return next;
  }
}

/** Linha e coluna (1-based, coluna em caracteres) da posição UTF-16 `offset`. */
export function caretPosition(text: string, offset: number) {
  const before = text.slice(0, offset);
  const start = before.lastIndexOf("\n") + 1;
  let line = 1;
  for (let index = before.indexOf("\n"); index >= 0; index = before.indexOf("\n", index + 1)) ++line;
  return { line, column: [...before.slice(start)].length + 1 };
}
