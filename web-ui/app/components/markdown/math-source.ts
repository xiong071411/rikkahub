// All offsets belong to the unmodified source, including incomplete streaming fences.
export function preProcess(source: string): string {
  const token = /^(?:[ \t]*>[ \t]*)*[ \t]*(`{3,}|~{3,})[^\n]*|`+|\\[\\$()[\]]|\$\$?/gm;
  let fence = "", inline = "", end = "", open = "", pos = 0, start = 0;
  let result = "", prefix = "";
  for (const match of source.matchAll(token)) {
    const at = match.index!;
    const marker = match[0];
    if (fence) {
      if (match[1]?.startsWith(fence) && !marker.slice(marker.indexOf(match[1])+match[1].length).trim()) fence = "";
      continue;
    }
    if (match[1]) {
      inline = end = "";
      fence = match[1];
      continue;
    }
    if (inline && source.slice(start, at).includes("\n")) inline = "";
    if (inline) {
      if (marker === inline) inline = "";
      continue;
    }
    if (marker.startsWith("`")) {
      inline = marker;
      start = at;
      end = "";
      continue;
    }
    if ((end === "$" || end === "\\)") && source.slice(start,at).includes("\n")) end = "";
    if (end) {
      if (marker !== end) continue;
      const body = source.slice(start + open.length, at);
      if (body.trim() && (open === "\\(" || open === "\\[" || open === "$$" || (open === "$" && body.includes("|")))) {
        result += source.slice(pos,start);
        if (open === "\\(" || open === "$") {
          // GFM splits table cells before KaTeX sees absolute-value bars.
          const math = body.replace(/\\\||\|/g, bar => bar.length === 2 ? "\\Vert " : "\\vert ");
          result += "$" + math + "$";
        }
        else {
          // Display delimiters must be on separate lines for remark-math.
          const before = source.slice(source.lastIndexOf("\n",start-1)+1, start);
          prefix = before.match(/^(?:[ \t]*>[ \t]*)*[ \t]*/)?.[0] ?? "";
          const after = source[at+marker.length];
          result += (before.trim() && before !== prefix ? "\n" + prefix : "") + "$$";
          result += (/^\r?\n/.test(body) ? "" : "\n" + prefix) + body;
          result += (body.endsWith("\n"+prefix) ? "" : "\n"+prefix) + "$$";
          if (after && !/[\r\n]/.test(after)) result += "\n"+prefix;
        }
        pos = at + marker.length;
      }
      end = "";
      continue;
    }
    if (marker === "\\(" || marker === "\\[" || marker === "$$" || (marker === "$" && !/\s/.test(source[at+1] ?? " "))) {
      start = at;
      open = marker;
      end = marker === "\\(" ? "\\)" : marker === "\\[" ? "\\]" : marker;
    }
  }
  return result + source.slice(pos);
}
