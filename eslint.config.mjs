import js from "@eslint/js";
import parser from "@typescript-eslint/parser";
import globals from "globals";

export default [
  { ignores: ["apps/web/src/demo/**", "**/contract.generated.*"] },
  {
    files: ["**/*.{js,mjs,ts,tsx}"],
    rules: js.configs.recommended.rules,
  },
  {
    files: ["**/*.mjs"],
    languageOptions: { globals: globals.node },
  },
  {
    files: ["apps/web/src/pwa/sw.js"],
    languageOptions: { globals: { ...globals.serviceworker, __PRECACHE__: "readonly" } },
  },
  {
    files: ["**/*.{ts,tsx}"],
    languageOptions: { parser },
    // TypeScript checks symbol resolution and declarations.
    rules: { "no-undef": "off", "no-unused-vars": "off", "no-redeclare": "off", "no-dupe-class-members": "off" },
  },
];
