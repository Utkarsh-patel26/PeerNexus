/** A tiny way to build elements: the page has no framework, so that it stays small and the relay serves only text. */
export function el(tag: string, attrs: Record<string, string> = {}, ...children: (Node | string)[]): HTMLElement {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) node.setAttribute(k, v);
  for (const c of children) node.append(c);
  return node;
}
export function clear(node: HTMLElement) { while (node.firstChild) node.removeChild(node.firstChild); }
