import { defineConfig } from "vite";
import { readFileSync, writeFileSync } from "node:fs";
const server = process.env.SIGNOWN_API_BASE_URL;
const origin = server ? new URL(server).origin : "";
if (origin && !origin.startsWith("https://"))
  throw Error("Use an HTTPS verification server");
export default defineConfig({
  define: {
    "import.meta.env.VITE_SIGNOWN_API_BASE_URL": JSON.stringify(
      origin ? origin + "/v1" : "",
    ),
  },
  plugins: [
    {
      name: "lock-network-origin",
      writeBundle() {
        const page = "dist/index.html";
        writeFileSync(
          page,
          readFileSync(page, "utf8").replace(
            "https://verify.signown.app",
            origin,
          ),
        );
      },
    },
  ],
  build: {
    target: "es2022",
    lib: {
      entry: "main.js",
      name: "SignOwn",
      formats: ["iife"],
      fileName: () => "studio.js",
    },
    rollupOptions: { output: { inlineDynamicImports: true } },
  },
});
