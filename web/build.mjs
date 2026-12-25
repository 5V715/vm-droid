// Bundles the page into the Android app's assets, which the phone serves as / and /assets/<name>.
import { build } from "esbuild";
import { copyFile, mkdir, rm } from "node:fs/promises";
import { fileURLToPath } from "node:url";

const path = (relative) => fileURLToPath(new URL(relative, import.meta.url));
const out = "../app/src/main/assets/web/";

await rm(path(out), { recursive: true, force: true });
await mkdir(path(out), { recursive: true });
await build({
  entryPoints: [path("src/main.ts")],
  outfile: path(out + "app.js"),
  bundle: true,
  minify: true,
  format: "iife",
  target: "es2020",
  logLevel: "warning",
});
for (const file of ["index.html", "style.css", "favicon.svg"]) await copyFile(path("src/" + file), path(out + file));
