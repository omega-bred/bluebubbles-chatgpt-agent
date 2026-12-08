import { transformSync, types as t, type PluginObject } from "@babel/core";
import { SourceMapConsumer } from "source-map-js";
import type { Plugin } from "vite";

import { threeJsComponents } from "./threejs-components.ts";

function elementName(element: t.JSXElement): string {
  const { name } = element.openingElement;
  if (t.isJSXIdentifier(name)) return name.name;
  if (t.isJSXMemberExpression(name)) return name.property.name;
  return "Unknown";
}

function locators(filename: string, sourceMap: SourceMapConsumer): PluginObject {
  const src = filename.lastIndexOf("/src/");
  const file = src >= 0 ? filename.slice(src + 1) : filename.split("/").pop();

  return {
    name: "inject-data-locator-original-source",
    visitor: {
      JSXElement(path) {
        const { node } = path;
        const name = elementName(node);
        if (!node.loc || name === "Fragment" || threeJsComponents.has(name)) return;

        const { attributes } = node.openingElement;
        if (attributes.some((attr) => t.isJSXAttribute(attr) && attr.name.name === "data-locator")) {
          return;
        }
        // React Three Fiber forwards unknown props to scene objects. Leave the subtree untouched.
        if (path.findParent((p) => p.isJSXElement() && threeJsComponents.has(elementName(p.node)))) {
          return;
        }

        const start = node.loc.start;
        const original = sourceMap.originalPositionFor(start);
        const { line, column } = original.line != null && original.column != null ? original : start;
        const value = `${file}:${name}:${line}:${column}`;
        attributes.push(t.jsxAttribute(t.jsxIdentifier("data-locator"), t.stringLiteral(value)));
      },
    },
  };
}

export default function vitePluginInjectDataLocator(): Plugin {
  return {
    enforce: "pre",
    name: "vite-plugin-inject-data-locator",
    transform(code, id) {
      if (!/\.(jsx|tsx)$/.test(id)) return null;

      const map = this.getCombinedSourcemap();
      const inputSourceMap = { ...map, sources: map.sources.map((source) => source ?? id) };
      try {
        const sourceMap = new SourceMapConsumer({
          ...inputSourceMap,
          version: String(inputSourceMap.version),
        });
        const result = transformSync(code, {
          babelrc: false,
          configFile: false,
          filename: id,
          inputSourceMap,
          plugins: [() => locators(id, sourceMap)],
          presets: [["@babel/preset-react", { runtime: "automatic" }], "@babel/preset-typescript"],
          sourceMaps: true,
        });
        return result?.code ? { code: result.code, map: JSON.stringify(result.map) } : null;
      } catch (error) {
        this.warn(`Could not add source locations to ${id}: ${error}`);
        return null;
      }
    },
  };
}
