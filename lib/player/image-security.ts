const FORBIDDEN = new Set(["script", "foreignObject", "iframe", "object", "embed", "audio", "video", "style", "set", "animate", "animateMotion", "animateTransform"]);

/** SVG vira desenho inerte: sem scripts, CSS externo, links, eventos ou referências. */
export function sanitizeSvg(source: string): string {
  if (source.length > 2 * 1024 * 1024 || /<!ENTITY/i.test(source)) throw new Error("SVG inválido ou acima de 2 MiB.");
  const document = new DOMParser().parseFromString(source, "image/svg+xml");
  if (document.querySelector("parsererror") || document.documentElement.localName.toLowerCase() !== "svg") throw new Error("SVG inválido.");
  const walk = (element: Element) => {
    if (FORBIDDEN.has(element.localName)) { element.remove(); return; }
    for (const attribute of [...element.attributes]) {
      const name = attribute.localName.toLowerCase();
      const value = attribute.value.trim();
      if (name.startsWith("on") || name === "style" || name === "srcdoc" || name === "formaction") element.removeAttribute(attribute.name);
      else if (["href", "xlink:href", "src", "poster", "data"].includes(name) && !value.startsWith("#")) element.removeAttribute(attribute.name);
      else if (/(?:url\s*\(|javascript:|data:text\/html|https?:|file:)/i.test(value) && !value.startsWith("#")) element.removeAttribute(attribute.name);
    }
    for (const child of [...element.children]) walk(child);
  };
  walk(document.documentElement);
  return new XMLSerializer().serializeToString(document.documentElement);
}
